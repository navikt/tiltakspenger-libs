package no.nav.tiltakspenger.libs.kafka.infra

import io.github.oshai.kotlinlogging.KLogger
import io.github.oshai.kotlinlogging.KLoggingEventBuilder
import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.oshai.kotlinlogging.Level
import io.github.oshai.kotlinlogging.Marker
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import no.nav.tiltakspenger.libs.common.fixedClock
import org.apache.kafka.clients.consumer.Consumer
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.ConsumerRecords
import org.apache.kafka.clients.consumer.OffsetAndMetadata
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.header.internals.RecordHeader
import org.apache.kafka.common.serialization.StringDeserializer
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

class ManagedKafkaConsumerTest {

    private fun nyttTopic() = "test.topic-${UUID.randomUUID()}"
    private fun nyttMeterRegistry() = SimpleMeterRegistry()

    private val testLogger = KotlinLogging.logger {}
    private val testPollDuration = Duration.ofMillis(20)
    private val testShutdownTimeout = Duration.ofSeconds(10)
    private val testBaseBackoffDelayMillis = 1L
    private val testInitialBackoffDelayMillis = 1L

    /** Trådsikker in-memory logger per test uten delt global tilstand. */
    private class Loggfanger(
        override val name: String,
    ) : KLogger {
        val meldinger = ConcurrentLinkedQueue<String>()
        val advarsler = ConcurrentLinkedQueue<String>()
        val feil = ConcurrentLinkedQueue<String>()

        override fun isLoggingEnabledFor(level: Level, marker: Marker?): Boolean = true

        override fun at(level: Level, marker: Marker?, block: KLoggingEventBuilder.() -> Unit) {
            val hendelse = KLoggingEventBuilder().apply(block)
            val melding = hendelse.message ?: return
            meldinger.add(melding)
            if (level == Level.WARN) advarsler.add(melding)
            if (level == Level.ERROR) feil.add(melding)
        }
    }

    private fun <K, V> lagConsumer(
        topic: String,
        fake: FakeKafkaConsumer<K, V>,
        kanLoggeKey: Boolean = true,
        pollDuration: Duration = testPollDuration,
        shutdownTimeout: Duration = testShutdownTimeout,
        baseBackoffDelayMillis: Long = testBaseBackoffDelayMillis,
        initialBackoffDelayMillis: Long = testInitialBackoffDelayMillis,
        log: KLogger? = testLogger,
        onRecordsPolled: (Int) -> Unit = {},
        consumeRecord: (suspend (record: ConsumerRecord<K, V>) -> Unit)? = null,
        consume: suspend (key: K, value: V) -> Unit = ManagedKafkaConsumer.standardConsume(),
    ): ManagedKafkaConsumer<K, V> = ManagedKafkaConsumer(
        topic = topic,
        consumerFactory = { fake },
        pollDuration = pollDuration,
        shutdownTimeout = shutdownTimeout,
        kanLoggeKey = kanLoggeKey,
        baseBackoffDelayMillis = baseBackoffDelayMillis,
        initialBackoffDelayMillis = initialBackoffDelayMillis,
        log = log,
        onRecordsPolled = onRecordsPolled,
        clock = fixedClock,
        meterRegistry = nyttMeterRegistry(),
        consumeRecord = consumeRecord,
        consume = consume,
    )

    @Test
    fun `ManagedKafkaConsumer - konsumerer record med String, String`() {
        val topic = nyttTopic()
        val key = "key"
        val value = "value"
        val cache = ConcurrentHashMap<String, String>()
        val fake = FakeKafkaConsumer<String, String>().apply {
            leggTil(topic = topic, key = key, value = value)
        }

        val consumer = lagConsumer(topic = topic, fake = fake) { k, v ->
            cache[k] = v
        }
        consumer.run()

        try {
            runBlocking {
                eventually(EVENTUALLY_GRENSE) {
                    cache[key] shouldBe value
                }
            }
        } finally {
            consumer.stop()
        }
        fake.erLukket shouldBe true
    }

    @Test
    fun `ManagedKafkaConsumer - fungerer med null som logger`() {
        val topic = nyttTopic()
        val cache = ConcurrentHashMap<String, String>()
        val fake = FakeKafkaConsumer<String, String>().apply {
            leggTil(topic = topic, key = "key", value = "value")
        }

        val consumer = lagConsumer(topic = topic, fake = fake, log = null) { k, v ->
            cache[k] = v
        }
        consumer.run()

        try {
            runBlocking {
                eventually(EVENTUALLY_GRENSE) {
                    cache["key"] shouldBe "value"
                }
            }
        } finally {
            consumer.stop()
        }
    }

    @Test
    fun `ManagedKafkaConsumer - consumeRecord får med headerne`() {
        val topic = nyttTopic()
        val key = "header-key"
        val cache = ConcurrentHashMap<String, String>()
        val fake = FakeKafkaConsumer<String, String>().apply {
            leggTil(
                topic = topic,
                key = key,
                value = "value",
                headers = listOf(RecordHeader("fagsystem", "TILTAKSPENGER".toByteArray())),
            )
        }

        val consumer = lagConsumer(
            topic = topic,
            fake = fake,
            consumeRecord = { cache[it.key()] = String(it.headers().lastHeader("fagsystem").value()) },
        )
        consumer.run()

        try {
            runBlocking {
                eventually(EVENTUALLY_GRENSE) {
                    cache[key] shouldBe "TILTAKSPENGER"
                }
            }
        } finally {
            consumer.stop()
        }
    }

    @Test
    fun `ManagedKafkaConsumer - konsumerer record med UUID, ByteArray`() {
        val topic = nyttTopic()
        val key = UUID.randomUUID()
        val value = "value".toByteArray()
        val cache = ConcurrentHashMap<UUID, ByteArray>()
        val fake = FakeKafkaConsumer<UUID, ByteArray>().apply {
            leggTil(topic = topic, key = key, value = value)
        }

        val consumer = lagConsumer(topic = topic, fake = fake) { k, v ->
            cache[k] = v
        }
        consumer.run()

        try {
            runBlocking {
                eventually(EVENTUALLY_GRENSE) {
                    cache[key] shouldBe value
                }
            }
        } finally {
            consumer.stop()
        }
    }

    @Test
    fun `ManagedKafkaConsumer - prøver å konsumere melding på nytt hvis noe feiler`() {
        val topic = nyttTopic()
        val antallGangerKalt = AtomicInteger(0)
        val fake = FakeKafkaConsumer<String, String>().apply {
            leggTil(topic = topic, key = "key", value = "value")
        }

        val consumer = lagConsumer(topic = topic, fake = fake) { _, _ ->
            antallGangerKalt.incrementAndGet()
            error("skal feile noen ganger")
        }
        consumer.run()

        try {
            runBlocking {
                eventually(EVENTUALLY_GRENSE) {
                    (antallGangerKalt.get() >= 2) shouldBe true
                    consumer.status.retries shouldBe antallGangerKalt.get()
                }
            }
        } finally {
            consumer.stop()
        }
    }

    @Test
    fun `ManagedKafkaConsumer - konsumerer mange meldinger med feil og flere partisjoner`() {
        val topic = nyttTopic()
        val data = (1..30).toList()
        val consumed = CopyOnWriteArrayList<Int>()
        val failures = CopyOnWriteArrayList(listOf(7, 22, 22))
        val fake = FakeKafkaConsumer<Int, Int>(maxPollRecords = 1)

        val consumer = lagConsumer(topic = topic, fake = fake) { k, _ ->
            if (failures.remove(k)) {
                error("Skal feile på $k")
            }
            consumed.add(k)
        }

        consumer.start()
        data.forEach {
            val partition = it % 4
            fake.leggTil(topic = topic, key = it, value = it, partition = partition)
        }

        try {
            runBlocking {
                eventually(EVENTUALLY_GRENSE) {
                    // Hvis vi leser flere meldinger av gangen vil antall konsumerte meldinger være større enn antall produserte meldinger.
                    // Så lenge MAX_POLL_RECORDS er 1 skal disse være like.
                    consumed.size shouldBe data.size
                    consumed.toSet().size shouldBe data.size
                }
            }
        } finally {
            consumer.stop()
        }
    }

    @Test
    fun `ManagedKafkaConsumer - konsumerer mange meldinger med samme key i riktig rekkefølge`() {
        val topic = nyttTopic()
        val keys = (1..10).toList()
        val firstValue = 1
        val lastValue = 2
        val data = keys.map { Pair(it, firstValue) } + keys.map { Pair(it, lastValue) }
        val consumed = ConcurrentHashMap<Int, Int>()
        val failures = CopyOnWriteArrayList(listOf(7))
        val fake = FakeKafkaConsumer<Int, Int>(maxPollRecords = 1)

        val consumer = lagConsumer(topic = topic, fake = fake) { k, v ->
            if (failures.remove(k)) {
                error("Skal feile på $k")
            }
            if (v == lastValue) {
                consumed[k] shouldBe firstValue
            }
            consumed[k] = v
        }

        consumer.start()
        data.forEach {
            val partition = it.first % 4
            fake.leggTil(topic = topic, key = it.first, value = it.second, partition = partition)
        }

        try {
            runBlocking {
                eventually(EVENTUALLY_GRENSE) {
                    consumed.size shouldBe keys.size
                    consumed.values.toSet() shouldBe setOf(lastValue)
                }
            }
        } finally {
            consumer.stop()
        }
    }

    @Test
    fun `ManagedKafkaConsumer - konsumerer flere meldinger per poll når MAX_POLL_RECORDS over 1`() {
        val topic = nyttTopic()
        val maxPollRecords = 100
        val antallMeldinger = 500
        val data = (1..antallMeldinger).toList()
        val consumed = CopyOnWriteArrayList<Int>()
        val pollBatchSizes = CopyOnWriteArrayList<Int>()
        val fake = FakeKafkaConsumer<Int, Int>(maxPollRecords = maxPollRecords)

        // Legg inn meldingene før konsumenten starter, slik at de samles opp og en enkelt poll returnerer flere.
        data.forEach {
            val partition = it % 4
            fake.leggTil(topic = topic, key = it, value = it, partition = partition)
        }

        val consumer = lagConsumer(
            topic = topic,
            fake = fake,
            onRecordsPolled = { count -> if (count > 0) pollBatchSizes.add(count) },
        ) { k, _ ->
            consumed.add(k)
        }

        consumer.start()

        try {
            runBlocking {
                eventually(EVENTUALLY_GRENSE) {
                    consumed.size shouldBe data.size
                    consumed.toSet() shouldBe data.toSet()
                    // Verifiser at minst én poll faktisk returnerte mer enn 1 record, og at vi aldri overskrider grensen.
                    (pollBatchSizes.max() > 1) shouldBe true
                    (pollBatchSizes.max() <= maxPollRecords) shouldBe true
                }
            }
        } finally {
            consumer.stop()
        }
    }

    @Test
    fun `ManagedKafkaConsumer - seekToBatchStart spoler tilbake alle partisjoner ved feil midt i en batch`() {
        val topic = nyttTopic()
        val feiletFørste = AtomicBoolean(false)
        val sett = CopyOnWriteArrayList<Int>()
        val ferdige = CopyOnWriteArrayList<Int>()
        val fake = FakeKafkaConsumer<Int, Int>(maxPollRecords = 4).apply {
            leggTil(topic = topic, key = 1, value = 1, partition = 0)
            leggTil(topic = topic, key = 2, value = 2, partition = 0)
            leggTil(topic = topic, key = 3, value = 3, partition = 1)
            leggTil(topic = topic, key = 4, value = 4, partition = 1)
        }

        val consumer = lagConsumer(topic = topic, fake = fake) { k, _ ->
            sett.add(k)
            if (k == 3 && feiletFørste.compareAndSet(false, true)) {
                error("feil midt i batchen")
            }
            ferdige.add(k)
        }
        consumer.run()

        try {
            runBlocking {
                eventually(EVENTUALLY_GRENSE) {
                    fake.committedOffsets() shouldBe mapOf(
                        TopicPartition(topic, 0) to 2L,
                        TopicPartition(topic, 1) to 2L,
                    )
                }
            }
            ferdige.toSet() shouldBe setOf(1, 2, 3, 4)
            sett.count { it == 1 } shouldBe 2
            sett.count { it == 2 } shouldBe 2
            sett.count { it == 3 } shouldBe 2
            sett.count { it == 4 } shouldBe 1
        } finally {
            consumer.stop()
        }
    }

    @Test
    fun `ManagedKafkaConsumer - run er idempotent`() {
        val topic = nyttTopic()
        val fake = FakeKafkaConsumer<String, String>()
        val consumer = lagConsumer(topic = topic, fake = fake) { _, _ -> }

        try {
            val firstJob = consumer.run()
            // Gjentatte kall skal ikke starte en ny loop, men returnere den samme job-en.
            consumer.run() shouldBe firstJob
            consumer.start() shouldBe firstJob
        } finally {
            consumer.stop()
        }
    }

    @Test
    fun `ManagedKafkaConsumer - stop venter på at pågående prosessering blir ferdig`() {
        val topic = nyttTopic()
        val behandlingStartet = CountDownLatch(1)
        val wakeupKalt = CountDownLatch(1)
        val tillatFullføring = CompletableDeferred<Unit>()
        val behandlingFullført = AtomicBoolean(false)
        val fake = FakeKafkaConsumer<String, String>(
            påWakeup = { wakeupKalt.countDown() },
        ).apply {
            leggTil(topic = topic, key = "key", value = "value")
        }

        val consumer = lagConsumer(topic = topic, fake = fake) { _, _ ->
            behandlingStartet.countDown()
            tillatFullføring.await()
            behandlingFullført.set(true)
        }
        consumer.run()

        behandlingStartet.await(5, TimeUnit.SECONDS) shouldBe true

        val stopTråd = Thread { consumer.stop() }
        stopTråd.start()
        wakeupKalt.await(5, TimeUnit.SECONDS) shouldBe true
        behandlingFullført.get() shouldBe false

        tillatFullføring.complete(Unit)
        stopTråd.join(5_000)

        stopTråd.isAlive shouldBe false
        behandlingFullført.get() shouldBe true
    }

    @Test
    fun `ManagedKafkaConsumer - record under behandling når stop kalles blir committet`() {
        val topic = nyttTopic()
        val behandlingStartet = CountDownLatch(1)
        val wakeupKalt = CountDownLatch(1)
        val tillatFullføring = CompletableDeferred<Unit>()
        val førsteFake = FakeKafkaConsumer<String, String>(
            påWakeup = { wakeupKalt.countDown() },
        ).apply {
            leggTil(topic = topic, key = "key", value = "value")
        }

        val førsteConsumer = lagConsumer(topic = topic, fake = førsteFake) { _, _ ->
            behandlingStartet.countDown()
            tillatFullføring.await()
        }
        førsteConsumer.run()

        behandlingStartet.await(5, TimeUnit.SECONDS) shouldBe true

        // stop() kalles midt i behandlingen slik at sticky wakeup treffer første commitSync(), og andre commitSync() committer batchen.
        val stopTråd = Thread { førsteConsumer.stop() }
        stopTråd.start()
        wakeupKalt.await(5, TimeUnit.SECONDS) shouldBe true

        tillatFullføring.complete(Unit)
        stopTråd.join(5_000)

        stopTråd.isAlive shouldBe false
        førsteFake.committedOffsets() shouldBe mapOf(TopicPartition(topic, 0) to 1L)

        // En ny consumer som overtar fra committete offsets skal ikke få recorden på nytt.
        val reprosessert = AtomicInteger(0)
        val antallPolls = AtomicInteger(0)
        val andreFake = FakeKafkaConsumer<String, String>(
            initialOffsets = førsteFake.committedOffsets(),
        ).apply {
            leggTil(topic = topic, key = "key", value = "value")
        }
        val andreConsumer = lagConsumer(
            topic = topic,
            fake = andreFake,
            onRecordsPolled = { antallPolls.incrementAndGet() },
        ) { _, _ ->
            reprosessert.incrementAndGet()
        }
        andreConsumer.run()

        try {
            runBlocking {
                eventually(EVENTUALLY_GRENSE) {
                    antallPolls.get() shouldBeGreaterThanOrEqualTo 2
                }
            }
            reprosessert.get() shouldBe 0
        } finally {
            andreConsumer.stop()
        }
    }

    @Test
    fun `ManagedKafkaConsumer - kanLoggeKey false håndterer både suksess og feil`() {
        val topic = nyttTopic()
        val feiletFørste = AtomicBoolean(false)
        val konsumert = AtomicBoolean(false)
        val fake = FakeKafkaConsumer<String, String>().apply {
            leggTil(topic = topic, key = "sensitiv-key", value = "value")
        }

        val consumer = lagConsumer(topic = topic, fake = fake, kanLoggeKey = false) { _, _ ->
            if (feiletFørste.compareAndSet(false, true)) {
                error("feiler første gang")
            }
            konsumert.set(true)
        }
        consumer.run()

        try {
            runBlocking {
                eventually(EVENTUALLY_GRENSE) {
                    konsumert.get() shouldBe true
                }
            }
        } finally {
            consumer.stop()
        }
    }

    @Test
    fun `ManagedKafkaConsumer - stop før run returnerer uten feil`() {
        val consumer = lagConsumer(topic = nyttTopic(), fake = FakeKafkaConsumer<String, String>()) { _, _ -> }

        consumer.stop()
    }

    @Test
    fun `ManagedKafkaConsumer - stop fullfører selv om wakeup kaster`() {
        val topic = nyttTopic()
        val antallPolls = AtomicInteger(0)
        val fake = FakeKafkaConsumer<String, String>(
            wakeupFeil = { IllegalStateException("wakeup feilet") },
        )
        val consumer = lagConsumer(
            topic = topic,
            fake = fake,
            onRecordsPolled = { antallPolls.incrementAndGet() },
        ) { _, _ -> }
        consumer.run()

        runBlocking {
            eventually(EVENTUALLY_GRENSE) {
                antallPolls.get() shouldBeGreaterThanOrEqualTo 1
            }
        }
        consumer.stop()

        fake.erLukket shouldBe true
    }

    @Test
    fun `ManagedKafkaConsumer - stop avbryter coroutinen når behandling overskrider shutdownTimeout`() {
        val topic = nyttTopic()
        val behandlingStartet = CountDownLatch(1)
        val blokkert = CompletableDeferred<Unit>()
        val fake = FakeKafkaConsumer<String, String>().apply {
            leggTil(topic = topic, key = "key", value = "value")
        }

        val consumer = lagConsumer(
            topic = topic,
            fake = fake,
            shutdownTimeout = Duration.ofMillis(30),
        ) { _, _ ->
            behandlingStartet.countDown()
            blokkert.await()
        }
        val jobb = consumer.run()

        behandlingStartet.await(5, TimeUnit.SECONDS) shouldBe true
        consumer.stop()

        runBlocking {
            eventually(EVENTUALLY_GRENSE) {
                jobb.isCompleted shouldBe true
            }
        }
    }

    @Test
    fun `ManagedKafkaConsumer - stop avbryter under pågående backoff`() {
        val topic = nyttTopic()
        val fanger = Loggfanger("backoff-stopp-test")
        val fake = FakeKafkaConsumer<String, String>().apply {
            leggTil(topic = topic, key = "key", value = "value")
        }

        val consumer = lagConsumer(
            topic = topic,
            fake = fake,
            shutdownTimeout = Duration.ofSeconds(2),
            initialBackoffDelayMillis = 30_000L,
            baseBackoffDelayMillis = 1_000L,
            log = fanger,
        ) { _, _ ->
            error("utløs lang backoff")
        }
        consumer.run()

        runBlocking {
            eventually(EVENTUALLY_GRENSE) {
                fanger.meldinger.any { "delaying " in it } shouldBe true
            }
        }

        consumer.stop()

        fake.erLukket shouldBe true
        fanger.advarsler.any { "stoppet ikke innen" in it } shouldBe false
    }

    @Test
    fun `ManagedKafkaConsumer - CancellationException i consumeLoop propagerer uten å logges som feil`() {
        val topic = nyttTopic()
        val fanger = Loggfanger("kansellering-test")
        val fake = FakeKafkaConsumer<String, String>().apply {
            leggTil(topic = topic, key = "key", value = "value")
        }

        val consumer = lagConsumer(
            topic = topic,
            fake = fake,
            initialBackoffDelayMillis = 30_000L,
            baseBackoffDelayMillis = 1_000L,
            log = fanger,
        ) { _, _ ->
            error("utløs backoff før kansellering")
        }
        val jobb = consumer.run()

        runBlocking {
            eventually(EVENTUALLY_GRENSE) {
                fanger.meldinger.any { "delaying " in it } shouldBe true
            }
            jobb.cancel()
            jobb.join()
        }

        jobb.isCancelled shouldBe true
        fake.erLukket shouldBe true
        fanger.feil.any { "Something went wrong with consumer" in it } shouldBe false
    }

    @Test
    fun `ManagedKafkaConsumer - feil i poll gir backoff som nullstilles etter vellykket tom poll`() {
        val topic = nyttTopic()
        val skalFeile = AtomicBoolean(true)
        val antallPolls = AtomicInteger(0)
        val fake = FakeKafkaConsumer<String, String>(
            pollFeil = {
                if (skalFeile.compareAndSet(true, false)) {
                    RuntimeException("midlertidig pollfeil")
                } else {
                    null
                }
            },
        )

        val consumer = lagConsumer(
            topic = topic,
            fake = fake,
            onRecordsPolled = { antallPolls.incrementAndGet() },
        ) { _, _ -> }
        consumer.run()

        try {
            runBlocking {
                eventually(EVENTUALLY_GRENSE) {
                    skalFeile.get() shouldBe false
                    antallPolls.get() shouldBeGreaterThanOrEqualTo 1
                    consumer.status.isFailure shouldBe false
                }
            }
        } finally {
            consumer.stop()
        }
    }

    @Test
    fun `ManagedKafkaConsumer - WakeupException som bobler ut fra commit avslutter loopen rent`() {
        val topic = nyttTopic()
        val fake = FakeKafkaConsumer<String, String>(
            ekstraWakeupVedCommit = 2,
        ).apply {
            leggTil(topic = topic, key = "key", value = "value")
        }

        val consumer = lagConsumer(topic = topic, fake = fake) { _, _ -> }
        val jobb = consumer.run()

        try {
            runBlocking {
                eventually(EVENTUALLY_GRENSE) {
                    jobb.isCompleted shouldBe true
                }
            }
            fake.erLukket shouldBe true
        } finally {
            consumer.stop()
        }
    }

    @Test
    fun `ManagedKafkaConsumer - standard consume feiler når verken consume eller consumeRecord er oppgitt`() {
        val topic = nyttTopic()
        val fake = FakeKafkaConsumer<String, String>().apply {
            leggTil(topic = topic, key = "key", value = "value")
        }

        val consumer = lagConsumer(topic = topic, fake = fake)
        consumer.run()

        try {
            runBlocking {
                eventually(EVENTUALLY_GRENSE) {
                    consumer.status.retries shouldBeGreaterThanOrEqualTo 1
                }
            }
        } finally {
            consumer.stop()
        }
    }

    @Test
    fun `ManagedKafkaConsumer - offentlig konstruktør med tomt topic fanger subscribe-feil i consumeLoop`() {
        val config = KafkaConfig(kafkaBrokers = "localhost:1").consumerConfig(
            keyDeserializer = StringDeserializer(),
            valueDeserializer = StringDeserializer(),
            groupId = "test-gruppe-${UUID.randomUUID()}",
        )
        val consumer = ManagedKafkaConsumer<String, String>(
            topic = "",
            config = config,
            kanLoggeKey = true,
            clock = fixedClock,
            meterRegistry = nyttMeterRegistry(),
        )
        val jobb = consumer.run()

        try {
            runBlocking {
                eventually(EVENTUALLY_GRENSE) {
                    jobb.isCompleted shouldBe true
                }
            }
        } finally {
            consumer.stop()
        }
    }

    @Test
    fun `ManagedKafkaConsumer - seekToBatchStart ignorerer partisjon med tom record-liste ved feil`() {
        val topic = nyttTopic()
        val feiletFørste = AtomicBoolean(false)
        val konsumert = AtomicBoolean(false)
        val fake = FakeKafkaConsumer<String, String>().apply {
            leggTil(topic = topic, key = "key", value = "value", partition = 0)
        }
        val tomPartisjon = TopicPartition(topic, 1)
        val sendtTomPartisjon = AtomicBoolean(false)
        val consumerMedTomPartisjon = object : Consumer<String, String> by fake {
            override fun poll(timeout: Duration): ConsumerRecords<String, String> {
                val records = fake.poll(timeout)
                if (!records.isEmpty && sendtTomPartisjon.compareAndSet(false, true)) {
                    val aktivPartisjon = TopicPartition(topic, 0)
                    return ConsumerRecords(
                        mapOf(
                            tomPartisjon to emptyList(),
                            aktivPartisjon to records.records(aktivPartisjon),
                        ),
                        mapOf(
                            tomPartisjon to OffsetAndMetadata(0L),
                            aktivPartisjon to OffsetAndMetadata(1L),
                        ),
                    )
                }
                return records
            }
        }

        val consumer = ManagedKafkaConsumer<String, String>(
            topic = topic,
            consumerFactory = { consumerMedTomPartisjon },
            pollDuration = testPollDuration,
            shutdownTimeout = testShutdownTimeout,
            kanLoggeKey = true,
            baseBackoffDelayMillis = testBaseBackoffDelayMillis,
            initialBackoffDelayMillis = testInitialBackoffDelayMillis,
            log = testLogger,
            onRecordsPolled = {},
            clock = fixedClock,
            meterRegistry = nyttMeterRegistry(),
            consumeRecord = null,
            consume = { _, _ ->
                if (feiletFørste.compareAndSet(false, true)) {
                    error("utløs seekToBatchStart")
                }
                konsumert.set(true)
            },
        )
        consumer.run()

        try {
            runBlocking {
                eventually(EVENTUALLY_GRENSE) {
                    konsumert.get() shouldBe true
                }
            }
        } finally {
            consumer.stop()
        }
    }
}

/** Uten eksplisitt grense venter kotest sin `eventually` uendelig lenge, og da henger bygget i stedet for å feile. */
private val EVENTUALLY_GRENSE = 10.seconds
