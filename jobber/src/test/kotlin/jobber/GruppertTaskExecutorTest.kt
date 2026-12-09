package no.nav.tiltakspenger.libs.jobber

import arrow.core.left
import arrow.core.nonEmptyListOf
import arrow.core.right
import io.github.oshai.kotlinlogging.KLogger
import io.github.oshai.kotlinlogging.KLoggingEventBuilder
import io.github.oshai.kotlinlogging.Level
import io.github.oshai.kotlinlogging.Marker
import io.kotest.assertions.nondeterministic.continually
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveAtLeastSize
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import no.nav.tiltakspenger.libs.common.CorrelationId
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Merk: testene kjører mot **reell tid**, ikke virtuell tid.
 * [GruppertTaskExecutor] skedulerer på en intern coroutine-scope ([Skeduleringsscope] med [kotlinx.coroutines.Dispatchers.IO]) som ikke deler dispatcher med testtråden, så `runTest`/virtuell tid kan ikke drive den fremover.
 * Derfor venter vi i sanntid med kotest sin `eventually` (poll til assertion passerer) og bruker `continually` der testen bekrefter at ingen ny kjøring starter etter `stop()`, i stedet for faste `Thread.sleep`, slik at testene verken bruker mer tid enn nødvendig eller blir flaky.
 */
internal class GruppertTaskExecutorTest {

    private val clock = Clock.systemUTC()
    private fun nyttMeterRegistry() = SimpleMeterRegistry()

    private fun alltidLeder(): RunCheckFactory = RunCheckFactory(
        leaderPodLookup = object : LeaderPodLookup {
            override fun amITheLeader(localHostName: String) = true.right()
        },
        isReady = { true },
    )

    private val ferdig: suspend (CorrelationId) -> TaskResultat = { TaskResultat.Ferdig }

    private val ingenArbeid: suspend (CorrelationId) -> TaskResultat = { TaskResultat.IngenArbeid }

    /**
     * Trådsikker in-memory logger som samler opp loggmeldinger per instans uten delt global Logback-tilstand.
     */
    private class Loggfanger(
        override val name: String,
    ) : KLogger {
        val meldinger = ConcurrentLinkedQueue<String>()
        val feilmeldinger = ConcurrentLinkedQueue<String>()

        override fun isLoggingEnabledFor(level: Level, marker: Marker?): Boolean = true

        override fun at(level: Level, marker: Marker?, block: KLoggingEventBuilder.() -> Unit) {
            val hendelse = KLoggingEventBuilder().apply(block)
            val melding = hendelse.message ?: return
            meldinger.add(melding)
            if (level == Level.ERROR) feilmeldinger.add(melding)
        }
    }

    @Test
    fun `to serielle grupper med ulike intervaller kjører aldri samtidig`() {
        val running = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val kjøringerA = AtomicInteger(0)
        val kjøringerB = AtomicInteger(0)

        fun task(teller: AtomicInteger): suspend (CorrelationId) -> TaskResultat = { _ ->
            val current = running.incrementAndGet()
            maxConcurrent.updateAndGet { it.coerceAtLeast(current) }
            teller.incrementAndGet()
            delay(15.milliseconds)
            running.decrementAndGet()
            TaskResultat.Ferdig
        }

        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            grupper = nonEmptyListOf(
                TaskGruppe(navn = "A", intervall = 20.milliseconds, tasks = nonEmptyListOf(task(kjøringerA)), initialDelay = 5.milliseconds),
                TaskGruppe(navn = "B", intervall = 35.milliseconds, tasks = nonEmptyListOf(task(kjøringerB)), initialDelay = 5.milliseconds),
            ),
        )
        try {
            runBlocking {
                eventually(10.seconds) {
                    kjøringerA.get() shouldBeGreaterThanOrEqualTo 3
                    kjøringerB.get() shouldBeGreaterThanOrEqualTo 3
                }
            }
        } finally {
            executor.stop()
        }

        // Begge de serielle gruppene kjørte flere sykluser uten å overlappe hverandre.
        maxConcurrent.get() shouldBe 1
    }

    @Test
    fun `parallell gruppe kjører uavhengig av en treg seriell gruppe`() {
        val running = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val parallellKjørt = AtomicInteger(0)

        val tregSeriell: suspend (CorrelationId) -> TaskResultat = { _ ->
            val current = running.incrementAndGet()
            maxConcurrent.updateAndGet { it.coerceAtLeast(current) }
            delay(200.milliseconds)
            running.decrementAndGet()
            TaskResultat.Ferdig
        }
        val parallell: suspend (CorrelationId) -> TaskResultat = { _ ->
            val current = running.incrementAndGet()
            maxConcurrent.updateAndGet { it.coerceAtLeast(current) }
            parallellKjørt.incrementAndGet()
            delay(10.milliseconds)
            running.decrementAndGet()
            TaskResultat.Ferdig
        }

        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            grupper = nonEmptyListOf(
                TaskGruppe(navn = "treg", intervall = 20.milliseconds, tasks = nonEmptyListOf(tregSeriell), initialDelay = 5.milliseconds),
                TaskGruppe(navn = "rask", intervall = 20.milliseconds, tasks = nonEmptyListOf(parallell), initialDelay = 5.milliseconds, kjøremodus = Kjøremodus.PARALLELT),
            ),
        )
        // Vent i sanntid til den parallelle gruppen har overlappet den trege serielle.
        try {
            runBlocking {
                eventually(10.seconds) {
                    // Den parallelle gruppen skal ha kjørt flere ganger mens den serielle henger i sin lange task, og ha overlappet den (maxConcurrent >= 2 beviser at de kjørte samtidig).
                    parallellKjørt.get() shouldBeGreaterThanOrEqualTo 3
                    maxConcurrent.get() shouldBeGreaterThanOrEqualTo 2
                }
            }
        } finally {
            executor.stop()
        }
    }

    @Test
    fun `kjørKontinuerligTilTom kjører på nytt umiddelbart til det ikke er mer arbeid`() {
        val kjøringer = AtomicInteger(0)
        // Meld MerArbeid de 4 første gangene, deretter Ferdig.
        val task: suspend (CorrelationId) -> TaskResultat = { _ ->
            val n = kjøringer.incrementAndGet()
            if (n <= 4) TaskResultat.MerArbeid else TaskResultat.Ferdig
        }

        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            grupper = nonEmptyListOf(
                // Stort intervall: uten kontinuerlig kjøring til den er tom ville vi bare fått 1 kjøring i vinduet under.
                TaskGruppe(
                    navn = "kjør-til-tom",
                    intervall = 10_000.milliseconds,
                    tasks = nonEmptyListOf(task),
                    kjøremodus = Kjøremodus.PARALLELT,
                    initialDelay = 5.milliseconds,
                    kjørKontinuerligTilTom = true,
                ),
            ),
        )
        // Vent i sanntid til gruppen har kjørt gjennom alle MerArbeid-rundene.
        try {
            runBlocking {
                eventually(10.seconds) {
                    // Skal ha kjørt 4 MerArbeid-runder + minst 1 Ferdig-runde raskt etter hverandre, uten å vente intervallet.
                    kjøringer.get() shouldBeGreaterThanOrEqualTo 5
                }
            }
        } finally {
            executor.stop()
        }
    }

    @Test
    fun `pauseMellomRunder venter mellom hver kjøring under kontinuerlig kjøring til tom`() {
        val tidspunkter = ConcurrentLinkedQueue<Long>()
        val task: suspend (CorrelationId) -> TaskResultat = { _ ->
            tidspunkter.add(System.nanoTime())
            if (tidspunkter.size < 4) TaskResultat.MerArbeid else TaskResultat.Ferdig
        }

        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            grupper = nonEmptyListOf(
                TaskGruppe(
                    navn = "kjør-til-tom-med-pause",
                    intervall = 10_000.milliseconds,
                    tasks = nonEmptyListOf(task),
                    kjøremodus = Kjøremodus.PARALLELT,
                    initialDelay = 5.milliseconds,
                    kjørKontinuerligTilTom = true,
                    pauseMellomRunder = 100.milliseconds,
                ),
            ),
        )
        try {
            runBlocking {
                eventually(10.seconds) {
                    tidspunkter.size shouldBe 4
                }
            }
        } finally {
            executor.stop()
        }
        tidspunkter.toList().zipWithNext { forrige, neste -> (neste - forrige) / 1_000_000 }.forEach {
            it shouldBeGreaterThanOrEqualTo 100L
        }
    }

    @Test
    fun `tasks i en gruppe kjører serielt i listerekkefølge og en feil stopper ikke de øvrige`() {
        val hendelser = ConcurrentLinkedQueue<String>()
        val ranB = AtomicInteger(0)

        val taskA: suspend (CorrelationId) -> TaskResultat = { _ ->
            hendelser.add("A")
            error("forventet feil i A")
        }
        val taskB: suspend (CorrelationId) -> TaskResultat = { _ ->
            hendelser.add("B")
            ranB.incrementAndGet()
            TaskResultat.Ferdig
        }

        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            grupper = nonEmptyListOf(
                TaskGruppe(navn = "gruppe", intervall = 30.milliseconds, tasks = nonEmptyListOf(taskA, taskB), initialDelay = 5.milliseconds),
            ),
        )
        // Vent i sanntid til minst to sykluser med A→B har kjørt.
        try {
            runBlocking {
                eventually(10.seconds) {
                    ranB.get() shouldBeGreaterThanOrEqualTo 2
                }
            }
        } finally {
            executor.stop()
        }

        // Rekkefølgen skal alltid være A før B innen en syklus.
        val liste = hendelser.toList()
        liste shouldHaveAtLeastSize 4
        liste.chunked(2).filter { it.size == 2 }.forEach { it shouldBe listOf("A", "B") }
    }

    @Test
    fun `alle tasks i samme gruppesyklus deler correlationId`() {
        val ids = ConcurrentLinkedQueue<CorrelationId>()
        val taskA: suspend (CorrelationId) -> TaskResultat = { id ->
            ids.add(id)
            TaskResultat.Ferdig
        }
        val taskB: suspend (CorrelationId) -> TaskResultat = { id ->
            ids.add(id)
            TaskResultat.Ferdig
        }

        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            grupper = nonEmptyListOf(
                TaskGruppe(navn = "gruppe", intervall = 30.milliseconds, tasks = nonEmptyListOf(taskA, taskB), initialDelay = 5.milliseconds),
            ),
        )
        // Vent i sanntid til minst én syklus med A og B har kjørt.
        try {
            runBlocking {
                eventually(10.seconds) {
                    ids.toList() shouldHaveAtLeastSize 2
                }
            }
        } finally {
            executor.stop()
        }

        val liste = ids.toList()
        liste shouldHaveAtLeastSize 2
        // Task A og B i første syklus deler id.
        liste[0] shouldBe liste[1]
    }

    @Test
    fun `en gruppe kjører ikke når poden ikke er leder`() {
        val fanger = Loggfanger("ikke-leder-test")
        val kjøringer = AtomicInteger(0)
        val ledersjekker = AtomicInteger(0)
        val ikkeLeder = RunCheckFactory(
            leaderPodLookup = object : LeaderPodLookup {
                override fun amITheLeader(localHostName: String) = false.right().also {
                    ledersjekker.incrementAndGet()
                }
            },
            isReady = { true },
        )

        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = ikkeLeder,
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            logger = fanger,
            grupper = nonEmptyListOf(
                TaskGruppe(
                    navn = "gruppe",
                    intervall = 20.milliseconds,
                    tasks = nonEmptyListOf({
                        kjøringer.incrementAndGet()
                        TaskResultat.Ferdig
                    }),
                    initialDelay = 5.milliseconds,
                ),
                TaskGruppe(
                    navn = "parallell",
                    intervall = 20.milliseconds,
                    tasks = nonEmptyListOf({
                        kjøringer.incrementAndGet()
                        TaskResultat.Ferdig
                    }),
                    initialDelay = 5.milliseconds,
                    kjøremodus = Kjøremodus.PARALLELT,
                ),
            ),
        )
        // Vent til både den serielle og den parallelle løkka har evaluert startkriteriene og hoppet over kjøring.
        try {
            runBlocking {
                eventually(10.seconds) {
                    ledersjekker.get() shouldBeGreaterThanOrEqualTo 4
                    fanger.meldinger.any { it.startsWith("Serielle grupper hoppes over") } shouldBe true
                    fanger.meldinger.any { it.startsWith("Gruppe 'parallell' hoppes over") } shouldBe true
                }
            }
        } finally {
            executor.stop()
        }

        kjøringer.get() shouldBe 0
    }

    @Test
    fun `stop lar pågående syklus kjøre ferdig og er idempotent`() {
        val startet = AtomicInteger(0)
        val fullført = AtomicInteger(0)
        val task: suspend (CorrelationId) -> TaskResultat = { _ ->
            startet.incrementAndGet()
            delay(80.milliseconds)
            fullført.incrementAndGet()
            TaskResultat.Ferdig
        }

        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            grupper = nonEmptyListOf(
                TaskGruppe(navn = "parallell", intervall = 20.milliseconds, tasks = nonEmptyListOf(task), initialDelay = 5.milliseconds, kjøremodus = Kjøremodus.PARALLELT),
            ),
        )
        // Vent i sanntid til en kjøring har startet, og stopp mens den pågår.
        try {
            runBlocking {
                eventually(10.seconds) {
                    startet.get() shouldBeGreaterThanOrEqualTo 1
                }
            }
            executor.stop() // skal blokkere til pågående kjøring er ferdig
        } finally {
            executor.stop() // idempotent
        }

        startet.get() shouldBe fullført.get()
        startet.get() shouldBeGreaterThanOrEqualTo 1
    }

    @Test
    fun `stop midt i kontinuerlig kjøring til tom starter ingen ny batch selv om det er mer arbeid`() {
        // Tasken melder alltid MerArbeid (uendelig etterslep) og bruker litt tid per batch, slik at stop() garantert treffer mens en batch pågår.
        val startet = AtomicInteger(0)
        val fullført = AtomicInteger(0)
        val task: suspend (CorrelationId) -> TaskResultat = { _ ->
            startet.incrementAndGet()
            delay(40.milliseconds)
            fullført.incrementAndGet()
            TaskResultat.MerArbeid
        }

        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            grupper = nonEmptyListOf(
                TaskGruppe(
                    navn = "kjør-til-tom",
                    intervall = 10.milliseconds,
                    tasks = nonEmptyListOf(task),
                    kjøremodus = Kjøremodus.PARALLELT,
                    initialDelay = 5.milliseconds,
                    kjørKontinuerligTilTom = true,
                ),
            ),
        )
        // Vent i sanntid til minst én batch har startet, og stopp mens kjøringen pågår.
        try {
            runBlocking {
                eventually(10.seconds) {
                    startet.get() shouldBeGreaterThanOrEqualTo 1
                }
            }
        } finally {
            executor.stop() // blokkerer til pågående batch er ferdig
        }

        // stop() venter på pågående batch, så alle startede batcher skal være fullført (ingen halv batch).
        startet.get() shouldBe fullført.get()
        val startedeVedStop = startet.get()
        startedeVedStop shouldBeGreaterThanOrEqualTo 1

        // Etter stop skal ingen ny batch starte, selv om tasken hele tiden melder MerArbeid.
        runBlocking {
            continually(100.milliseconds) {
                startet.get() shouldBe startedeVedStop
            }
        }
    }

    @Test
    fun `serielle grupper med likt intervall der alle tasks melder IngenArbeid logger én samlet debuglinje per runde`() {
        val fanger = Loggfanger("ingen-arbeid-samlet-test")
        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            logger = fanger,
            grupper = nonEmptyListOf(
                TaskGruppe(navn = "A", intervall = 25.milliseconds, tasks = nonEmptyListOf(ingenArbeid), initialDelay = 5.milliseconds),
                TaskGruppe(navn = "B", intervall = 25.milliseconds, tasks = nonEmptyListOf(ingenArbeid), initialDelay = 5.milliseconds),
            ),
        )
        // Vent i sanntid til en runde uten arbeid er logget; at begge gruppenavnene står i samme linje beviser at gruppene holder seg i samme runde.
        try {
            runBlocking {
                eventually(10.seconds) {
                    fanger.meldinger.any { it.matches(Regex("""Ingen av jobbene hadde arbeid i denne runden: A \(\d+ ms\), B \(\d+ ms\)""")) } shouldBe true
                }
            }
        } finally {
            executor.stop()
        }
    }

    @Test
    fun `runde der en av gruppene hadde arbeid logger ikke ingen-arbeid-linjen`() {
        val fanger = Loggfanger("ingen-arbeid-blandet-test")
        val kjøringer = AtomicInteger(0)
        val medArbeid: suspend (CorrelationId) -> TaskResultat = { _ ->
            kjøringer.incrementAndGet()
            TaskResultat.Ferdig
        }
        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            logger = fanger,
            grupper = nonEmptyListOf(
                TaskGruppe(navn = "medArbeid", intervall = 20.milliseconds, tasks = nonEmptyListOf(medArbeid), initialDelay = 5.milliseconds),
                TaskGruppe(navn = "utenArbeid", intervall = 20.milliseconds, tasks = nonEmptyListOf(ingenArbeid), initialDelay = 5.milliseconds),
            ),
        )
        // Vent i sanntid til flere runder har kjørt, slik at fraværet av linjen faktisk beviser noe.
        try {
            runBlocking {
                eventually(10.seconds) {
                    kjøringer.get() shouldBeGreaterThanOrEqualTo 3
                }
            }
        } finally {
            executor.stop()
        }

        fanger.meldinger.any { it.startsWith("Ingen av jobbene hadde arbeid") } shouldBe false
    }

    @Test
    fun `runde der en task feiler logger ikke ingen-arbeid-linjen selv om resten melder IngenArbeid`() {
        val fanger = Loggfanger("ingen-arbeid-feil-test")
        val kjøringer = AtomicInteger(0)
        val feiler: suspend (CorrelationId) -> TaskResultat = { _ ->
            kjøringer.incrementAndGet()
            error("forventet feil")
        }
        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            logger = fanger,
            grupper = nonEmptyListOf(
                TaskGruppe(navn = "gruppe", intervall = 20.milliseconds, tasks = nonEmptyListOf(feiler, ingenArbeid), initialDelay = 5.milliseconds),
            ),
        )
        // Vent i sanntid til flere runder har kjørt, slik at fraværet av linjen faktisk beviser noe.
        try {
            runBlocking {
                eventually(10.seconds) {
                    kjøringer.get() shouldBeGreaterThanOrEqualTo 3
                }
            }
        } finally {
            executor.stop()
        }

        fanger.meldinger.any { it.startsWith("Ingen av jobbene hadde arbeid") } shouldBe false
    }

    @Test
    fun `runde der en task melder Feilet logger ikke ingen-arbeid-linjen selv om resten melder IngenArbeid`() {
        val fanger = Loggfanger("ingen-arbeid-feilet-status-test")
        val kjøringer = AtomicInteger(0)
        val feilet: suspend (CorrelationId) -> TaskResultat = { _ ->
            kjøringer.incrementAndGet()
            TaskResultat.Feilet
        }
        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            logger = fanger,
            grupper = nonEmptyListOf(
                TaskGruppe(navn = "gruppe", intervall = 20.milliseconds, tasks = nonEmptyListOf(feilet, ingenArbeid), initialDelay = 5.milliseconds),
            ),
        )
        // Vent i sanntid til flere runder har kjørt, slik at fraværet av linjen faktisk beviser noe.
        try {
            runBlocking {
                eventually(10.seconds) {
                    kjøringer.get() shouldBeGreaterThanOrEqualTo 3
                }
            }
        } finally {
            executor.stop()
        }

        fanger.meldinger.any { it.startsWith("Ingen av jobbene hadde arbeid") } shouldBe false
    }

    @Test
    fun `parallell gruppe uten arbeid logger egen debuglinje`() {
        val fanger = Loggfanger("ingen-arbeid-parallell-test")
        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            logger = fanger,
            grupper = nonEmptyListOf(
                TaskGruppe(navn = "p", intervall = 20.milliseconds, tasks = nonEmptyListOf(ingenArbeid), initialDelay = 5.milliseconds, kjøremodus = Kjøremodus.PARALLELT),
            ),
        )
        // Vent i sanntid til en runde uten arbeid er logget for den parallelle gruppen.
        try {
            runBlocking {
                eventually(10.seconds) {
                    fanger.meldinger.any { it.matches(Regex("""Jobben 'p' hadde ikke arbeid i denne runden \(brukte \d+ ms\)\.""")) } shouldBe true
                }
            }
        } finally {
            executor.stop()
        }
    }

    @Test
    fun `gruppe med arbeid logger hvor lang tid kjøringen brukte`() {
        val fanger = Loggfanger("varighet-debug-test")
        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            logger = fanger,
            grupper = nonEmptyListOf(
                TaskGruppe(navn = "medArbeid", intervall = 20.milliseconds, tasks = nonEmptyListOf(ferdig), initialDelay = 5.milliseconds),
            ),
        )
        try {
            runBlocking {
                eventually(10.seconds) {
                    fanger.meldinger.any { it.matches(Regex("""Jobben 'medArbeid' brukte \d+ ms\.""")) } shouldBe true
                }
            }
        } finally {
            executor.stop()
        }

        fanger.feilmeldinger shouldHaveSize 0
    }

    @Test
    fun `kjøring som bruker mer enn loggFeilVedVarighetOver logges som feil, også når den ikke hadde arbeid`() {
        val fanger = Loggfanger("varighet-feil-test")
        val treg: suspend (CorrelationId) -> TaskResultat = { _ ->
            delay(50.milliseconds)
            TaskResultat.IngenArbeid
        }
        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            logger = fanger,
            enableDebuggingLogging = false,
            loggFeilVedVarighetOver = 20.milliseconds,
            grupper = nonEmptyListOf(
                TaskGruppe(navn = "treg", intervall = 20.milliseconds, tasks = nonEmptyListOf(treg), initialDelay = 5.milliseconds),
            ),
        )
        try {
            runBlocking {
                eventually(10.seconds) {
                    fanger.feilmeldinger.any {
                        it.matches(Regex("""Jobben 'treg' brukte \d+ ms, som er mer enn grensen på 20ms\."""))
                    } shouldBe true
                }
            }
        } finally {
            executor.stop()
        }
    }

    @Test
    fun `STANDARD_LOGG_FEIL_VED_VARIGHET_OVER er 10 sekunder`() {
        GruppertTaskExecutor.STANDARD_LOGG_FEIL_VED_VARIGHET_OVER shouldBe 10.seconds
    }

    @Test
    fun `STANDARD_JOBB_INTERVALL er 10 sekunder`() {
        GruppertTaskExecutor.STANDARD_JOBB_INTERVALL shouldBe 10.seconds
    }

    @Test
    fun `validerer input`() {
        shouldThrow<IllegalArgumentException> {
            GruppertTaskExecutor.startJob(
                alltidLeder(),
                grupper = nonEmptyListOf(
                    TaskGruppe("dup", 10.milliseconds, nonEmptyListOf(ferdig)),
                    TaskGruppe("dup", 10.milliseconds, nonEmptyListOf(ferdig)),
                ),
                mdcCallIdKey = "test",
                clock = clock,
                meterRegistry = nyttMeterRegistry(),
            )
        }
        shouldThrow<IllegalArgumentException> {
            GruppertTaskExecutor.startJob(
                alltidLeder(),
                grupper = nonEmptyListOf(TaskGruppe("a", 0.milliseconds, nonEmptyListOf(ferdig))),
                mdcCallIdKey = "test",
                clock = clock,
                meterRegistry = nyttMeterRegistry(),
            )
        }
        shouldThrow<IllegalArgumentException> {
            GruppertTaskExecutor.startJob(
                alltidLeder(),
                grupper = nonEmptyListOf(TaskGruppe("a", 10.milliseconds, nonEmptyListOf(ferdig), initialDelay = (-1).milliseconds)),
                mdcCallIdKey = "test",
                clock = clock,
                meterRegistry = nyttMeterRegistry(),
            )
        }
        shouldThrow<IllegalArgumentException> {
            GruppertTaskExecutor.startJob(
                alltidLeder(),
                grupper = nonEmptyListOf(TaskGruppe("a", 10.milliseconds, nonEmptyListOf(ferdig), pauseMellomRunder = (-1).milliseconds)),
                mdcCallIdKey = "test",
                clock = clock,
                meterRegistry = nyttMeterRegistry(),
            )
        }
        shouldThrow<IllegalArgumentException> {
            GruppertTaskExecutor.startJob(
                alltidLeder(),
                grupper = nonEmptyListOf(TaskGruppe("a", 10.milliseconds, nonEmptyListOf(ferdig))),
                mdcCallIdKey = "test",
                clock = clock,
                meterRegistry = nyttMeterRegistry(),
                loggFeilVedVarighetOver = Duration.ZERO,
            )
        }
    }

    @Test
    fun `bruker isReady-sjekken fra RunCheckFactory`() {
        // Dekker at IsReady faktisk kobles inn (left => hopp over).
        val kjøringer = AtomicInteger(0)
        val sjekker = AtomicInteger(0)
        val ikkeKlar = RunCheckFactory(
            leaderPodLookup = object : LeaderPodLookup {
                override fun amITheLeader(localHostName: String) = true.right()
            },
            isReady = {
                sjekker.incrementAndGet()
                false
            },
        )
        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = ikkeKlar,
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            grupper = nonEmptyListOf(
                TaskGruppe(
                    "a",
                    20.milliseconds,
                    nonEmptyListOf({
                        kjøringer.incrementAndGet()
                        TaskResultat.Ferdig
                    }),
                    initialDelay = 5.milliseconds,
                ),
            ),
        )
        // Vent til isReady har blitt evaluert flere ganger og stoppet kjøringen.
        try {
            runBlocking {
                eventually(10.seconds) {
                    sjekker.get() shouldBeGreaterThanOrEqualTo 3
                }
            }
        } finally {
            executor.stop()
        }
        kjøringer.get() shouldBe 0
    }

    @Test
    fun `custom runJobCheck respekteres`() {
        // Sikrer at en eksplisitt runJobCheck-liste brukes.
        val kjøringer = AtomicInteger(0)
        val sjekker = AtomicInteger(0)
        val nekt = object : RunJobCheck {
            override fun shouldRun() = JobbSkalIkkeKjøre.IkkeKlar.left().also {
                sjekker.incrementAndGet()
            }
        }
        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            runJobCheck = listOf(nekt),
            grupper = nonEmptyListOf(
                TaskGruppe(
                    "a",
                    20.milliseconds,
                    nonEmptyListOf({
                        kjøringer.incrementAndGet()
                        TaskResultat.Ferdig
                    }),
                    initialDelay = 5.milliseconds,
                ),
            ),
        )
        // Vent til runJobCheck har blitt evaluert flere ganger og nektet kjøring.
        try {
            runBlocking {
                eventually(10.seconds) {
                    sjekker.get() shouldBeGreaterThanOrEqualTo 3
                }
            }
        } finally {
            executor.stop()
        }
        kjøringer.get() shouldBe 0
    }

    @Test
    fun `timeout i en task feiler bare tasken og løkka fortsetter`() {
        val fanger = Loggfanger("timeout-i-task-test")
        val timeoutKjøringer = AtomicInteger(0)
        val etterpå = AtomicInteger(0)
        val timeout: suspend (CorrelationId) -> TaskResultat = { _ ->
            timeoutKjøringer.incrementAndGet()
            // withTimeout kaster TimeoutCancellationException, som Arrow sin Either.catch ville kastet videre og drept løkka.
            withTimeout(5.milliseconds) { delay(10.seconds) }
            TaskResultat.Ferdig
        }
        val neste: suspend (CorrelationId) -> TaskResultat = { _ ->
            etterpå.incrementAndGet()
            TaskResultat.Ferdig
        }
        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            logger = fanger,
            grupper = nonEmptyListOf(
                TaskGruppe(navn = "gruppe", intervall = 20.milliseconds, tasks = nonEmptyListOf(timeout, neste), initialDelay = 5.milliseconds),
            ),
        )
        try {
            runBlocking {
                eventually(10.seconds) {
                    timeoutKjøringer.get() shouldBeGreaterThanOrEqualTo 3
                    etterpå.get() shouldBeGreaterThanOrEqualTo 3
                }
            }
        } finally {
            executor.stop()
        }

        fanger.meldinger.any { it.startsWith("Feil ved kjøring av task i gruppe 'gruppe'") } shouldBe true
    }

    @Test
    fun `seriell loop hopper over runde uten å logge ingen-arbeid når klokken justeres bakover`() {
        val fanger = Loggfanger("tom-due-test")
        val kjøringer = AtomicInteger(0)
        val klokkeKall = AtomicInteger(0)
        val startTid = Instant.parse("2026-01-01T00:00:00Z")
        val testKlokke = object : Clock() {
            override fun getZone(): ZoneId = ZoneOffset.UTC
            override fun withZone(zone: ZoneId): Clock = this
            override fun instant(): Instant = when (klokkeKall.incrementAndGet()) {
                1, 2 -> startTid

                // Klokken hopper bakover rett etter første ventetid, slik at ingen grupper er due.
                3 -> startTid.minusSeconds(1)

                else -> startTid.plusMillis(100)
            }
        }
        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = testKlokke,
            meterRegistry = nyttMeterRegistry(),
            logger = fanger,
            grupper = nonEmptyListOf(
                TaskGruppe(
                    navn = "gruppe",
                    intervall = 20.milliseconds,
                    tasks = nonEmptyListOf({
                        kjøringer.incrementAndGet()
                        TaskResultat.Ferdig
                    }),
                    initialDelay = 10.milliseconds,
                ),
            ),
        )
        try {
            runBlocking {
                eventually(10.seconds) {
                    kjøringer.get() shouldBeGreaterThanOrEqualTo 1
                }
            }
        } finally {
            executor.stop()
        }

        fanger.meldinger.any { it.startsWith("Ingen av jobbene hadde arbeid") } shouldBe false
    }

    @Test
    fun `enableDebuggingLogging false undertrykker debug-logging ved hoppet over, ingen arbeid og normal varighet`() {
        val fanger = Loggfanger("ingen-debug-logging-test")
        val ledersjekker = AtomicInteger(0)
        val ikkeLeder = RunCheckFactory(
            leaderPodLookup = object : LeaderPodLookup {
                override fun amITheLeader(localHostName: String) = false.right().also {
                    ledersjekker.incrementAndGet()
                }
            },
            isReady = { true },
        )
        val ikkeLederExecutor = GruppertTaskExecutor.startJob(
            runCheckFactory = ikkeLeder,
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            logger = fanger,
            enableDebuggingLogging = false,
            grupper = nonEmptyListOf(
                TaskGruppe(navn = "seriell", intervall = 20.milliseconds, tasks = nonEmptyListOf(ferdig), initialDelay = 5.milliseconds),
                TaskGruppe(navn = "parallell", intervall = 20.milliseconds, tasks = nonEmptyListOf(ferdig), initialDelay = 5.milliseconds, kjøremodus = Kjøremodus.PARALLELT),
            ),
        )
        try {
            runBlocking {
                eventually(10.seconds) {
                    ledersjekker.get() shouldBeGreaterThanOrEqualTo 4
                }
            }
        } finally {
            ikkeLederExecutor.stop()
        }

        val medArbeidKjøringer = AtomicInteger(0)
        val utenArbeidKjøringer = AtomicInteger(0)
        val aktivExecutor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            logger = fanger,
            enableDebuggingLogging = false,
            grupper = nonEmptyListOf(
                TaskGruppe(
                    navn = "medArbeid",
                    intervall = 20.milliseconds,
                    tasks = nonEmptyListOf({
                        medArbeidKjøringer.incrementAndGet()
                        TaskResultat.Ferdig
                    }),
                    initialDelay = 5.milliseconds,
                ),
                TaskGruppe(
                    navn = "parallellUtenArbeid",
                    intervall = 20.milliseconds,
                    tasks = nonEmptyListOf({
                        utenArbeidKjøringer.incrementAndGet()
                        TaskResultat.IngenArbeid
                    }),
                    initialDelay = 5.milliseconds,
                    kjøremodus = Kjøremodus.PARALLELT,
                ),
            ),
        )
        try {
            runBlocking {
                eventually(10.seconds) {
                    medArbeidKjøringer.get() shouldBeGreaterThanOrEqualTo 2
                    utenArbeidKjøringer.get() shouldBeGreaterThanOrEqualTo 2
                }
            }
        } finally {
            aktivExecutor.stop()
        }

        fanger.meldinger.any { it.contains("hoppes over") } shouldBe false
        fanger.meldinger.any { it.contains("hadde ikke arbeid") } shouldBe false
        fanger.meldinger.any { it.matches(Regex("""Jobben 'medArbeid' brukte \d+ ms\.""")) } shouldBe false
    }

    @Test
    fun `feil i oppfølgingsbatch under kontinuerlig kjøring til tom avslutter kjøringen uten å registrere den som vellykket`() {
        val kjøringer = AtomicInteger(0)
        val task: suspend (CorrelationId) -> TaskResultat = { _ ->
            if (kjøringer.incrementAndGet() == 1) TaskResultat.MerArbeid else TaskResultat.Feilet
        }
        val executor = GruppertTaskExecutor.startJob(
            runCheckFactory = alltidLeder(),
            mdcCallIdKey = "test",
            clock = clock,
            meterRegistry = nyttMeterRegistry(),
            grupper = nonEmptyListOf(
                TaskGruppe(
                    navn = "kjør-til-tom-feil",
                    intervall = 10.seconds,
                    tasks = nonEmptyListOf(task),
                    kjøremodus = Kjøremodus.PARALLELT,
                    initialDelay = 5.milliseconds,
                    kjørKontinuerligTilTom = true,
                ),
            ),
        )
        try {
            runBlocking {
                eventually(10.seconds) {
                    kjøringer.get() shouldBe 2
                }
            }
        } finally {
            executor.stop()
        }
    }
}
