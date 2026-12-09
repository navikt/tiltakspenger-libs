package no.nav.tiltakspenger.libs.kafka.infra

import io.github.oshai.kotlinlogging.KLogger
import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.ConsumerRecords
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.common.errors.WakeupException
import java.time.Clock
import java.time.Duration
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.min
import kotlin.time.Duration.Companion.milliseconds
import org.apache.kafka.clients.consumer.Consumer as ApacheKafkaConsumer

/**
 * Kjører konsument-loopen for ett topic.
 *
 * Konsumenten stopper seg ikke selv ved shutdown; den som starter den, kaller [stop].
 * I appene gjør livssyklusen i `ktor-common` det, via `KafkaConsumerOppsett`.
 * Den registrerer bevisst ingen shutdown-hook, fordi en slik hook kjører parallelt med avslutningen i Ktor, gjør at [stop] kalles to ganger, og etterlater en tråd per instans.
 */
class ManagedKafkaConsumer<K, V> internal constructor(
    private val topic: String,
    private val consumerFactory: () -> ApacheKafkaConsumer<K, V>,
    private val pollDuration: Duration,
    private val shutdownTimeout: Duration,
    private val kanLoggeKey: Boolean,
    baseBackoffDelayMillis: Long,
    initialBackoffDelayMillis: Long,
    private val log: KLogger?,
    private val onRecordsPolled: (Int) -> Unit,
    clock: Clock,
    meterRegistry: MeterRegistry,
    private val consumeRecord: (suspend (record: ConsumerRecord<K, V>) -> Unit)?,
    private val consume: suspend (key: K, value: V) -> Unit,
) {
    /**
     * Oppretter en konsument-loop som bygger en ekte [KafkaConsumer] fra [config] når [run] kalles.
     *
     * @param shutdownTimeout Maks tid [stop] venter på at en pågående batch blir ferdig behandlet og committet før coroutinen avbrytes.
     * @param kanLoggeKey Styrer om key-en kan skrives til vanlig logg; sett `false` når key-en er en personopplysning, for eksempel fnr.
     * @param clock Klokke som brukes til å registrere tidspunktet for siste vellykkede poll som epoch-sekunder.
     * @param meterRegistry Register som mottar målingene for siste vellykkede poll og pollintervallet.
     * @param consumeRecord Brukes i stedet for [consume] når consumeren trenger mer enn nøkkel og verdi, for eksempel headerne.
     */
    constructor(
        topic: String,
        config: Map<String, *>,
        pollDuration: Duration = Duration.ofSeconds(1),
        shutdownTimeout: Duration = Duration.ofSeconds(10),
        kanLoggeKey: Boolean,
        baseBackoffDelayMillis: Long = 500L,
        initialBackoffDelayMillis: Long = 1000L,
        log: KLogger? = KotlinLogging.logger {},
        onRecordsPolled: (Int) -> Unit = {},
        clock: Clock,
        meterRegistry: MeterRegistry,
        consumeRecord: (suspend (record: ConsumerRecord<K, V>) -> Unit)? = null,
        consume: suspend (key: K, value: V) -> Unit = standardConsume(),
    ) : this(
        topic = topic,
        consumerFactory = { KafkaConsumer(config) },
        pollDuration = pollDuration,
        shutdownTimeout = shutdownTimeout,
        kanLoggeKey = kanLoggeKey,
        baseBackoffDelayMillis = baseBackoffDelayMillis,
        initialBackoffDelayMillis = initialBackoffDelayMillis,
        log = log,
        onRecordsPolled = onRecordsPolled,
        clock = clock,
        meterRegistry = meterRegistry,
        consumeRecord = consumeRecord,
        consume = consume,
    )

    private val job = Job()
    private val scope = CoroutineScope(Dispatchers.IO + job)

    @Volatile
    private var running = false

    private val målinger = Bakgrunnsprosessmålinger(meterRegistry, clock).also {
        it.registrer(topic, pollDuration)
    }

    /** Job-en til den kjørende konsument-loopen, slik at [stop] kan vente på at den blir ferdig. */
    @Volatile
    private var consumerJob: Job? = null

    /**
     * Referanse til den kjørende consumeren slik at [stop] kan kalle [ApacheKafkaConsumer.wakeup] for å avbryte en blokkerende poll eller commit.
     * Metoden wakeup er den eneste trådsikre metoden på consumeren.
     */
    @Volatile
    private var consumer: ApacheKafkaConsumer<K, V>? = null

    val status: ConsumerStatus = ConsumerStatus(
        baseDelayMillis = baseBackoffDelayMillis,
        initialDelayMillis = initialBackoffDelayMillis,
    )

    private fun medLogg(block: KLogger.() -> Unit) {
        log?.block()
    }

    fun run(): Job = synchronized(this) {
        val eksisterende = consumerJob
        if (eksisterende != null) {
            medLogg { error { "Consumer for topic $topic er allerede startet; ignorerer nytt kall til run()." } }
            return eksisterende
        }
        // Sett running=true _før_ vi starter coroutinen.
        // Ellers er det en race der stop() kan sette running=false før coroutinen rekker å sette den til true, slik at consumeren kjører videre.
        running = true

        scope.launch {
            medLogg { info { "Starting consumer for topic: $topic" } }
            try {
                consumerFactory().use { kafkaConsumer ->
                    consumer = kafkaConsumer
                    try {
                        consumeLoop(kafkaConsumer)
                    } finally {
                        consumer = null
                    }
                }
            } finally {
                running = false
            }
        }.also { consumerJob = it }
    }

    fun start() = run()

    fun stop() {
        medLogg { info { "Stopping consumer for topic: $topic" } }
        running = false
        // Avbryt en eventuell blokkerende poll slik at consumeren avslutter raskt, i stedet for å vente ut pollDuration eller en pågående backoff.
        // Treffer wakeup() mens en batch behandles, kaster den første commitSync() WakeupException; da committer vi på nytt (se commitEtterBehandling), slik at batchen likevel blir committet.
        try {
            consumer?.wakeup()
        } catch (t: Throwable) {
            medLogg { warn(t) { "Klarte ikke å vekke consumer for topic $topic ved stopp" } }
        }
        // Vent på at konsument-loopen fullfører pågående prosessering + commit, slik at vi ikke avbryter midt i en batch.
        // Da unngår vi unødvendig reprosessering (at-least-once) ved oppstart.
        // Venter vi lenger enn shutdownTimeout, avbrytes coroutinen, og batchen leses på nytt ved neste oppstart.
        val activeJob = consumerJob ?: return
        runBlocking {
            try {
                withTimeout(shutdownTimeout.toMillis().milliseconds) {
                    activeJob.join()
                }
            } catch (_: TimeoutCancellationException) {
                medLogg {
                    warn {
                        "Consumer for topic $topic stoppet ikke innen $shutdownTimeout, avbryter coroutinen."
                    }
                }
                activeJob.cancel()
            }
        }
    }

    private suspend fun consumeLoop(consumer: ApacheKafkaConsumer<K, V>) {
        try {
            consumer.subscribe(listOf(topic))
            while (running) {
                // Én enkelt backoff per feil (ikke dobbel).
                // Backoffen er avbruddsbar slik at stop() ikke blokkerer i opptil flere minutter.
                if (status.isFailure) {
                    medLogg {
                        info {
                            "Consumer status for topic $topic is failure, " +
                                "delaying ${status.backoffDuration}ms before retrying"
                        }
                    }
                    backoff()
                    if (!running) break
                }
                pollAndProcess(consumer)
            }
        } catch (_: WakeupException) {
            medLogg { info { "Consumer for $topic is exiting" } }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            medLogg { error(t) { "Something went wrong with consumer for topic $topic" } }
        } finally {
            running = false
        }
    }

    private suspend fun pollAndProcess(consumer: ApacheKafkaConsumer<K, V>) {
        val records = try {
            consumer.poll(pollDuration)
        } catch (e: WakeupException) {
            throw e
        } catch (t: Throwable) {
            // Feil ved selve pollingen (typisk broker-/tilkoblingsfeil).
            // Vi forblir abonnert og lar backoffen styre forsinkelsen før neste forsøk.
            medLogg { error(t) { t.message } }
            status.failure()
            return
        }

        onRecordsPolled(records.count())

        if (records.isEmpty) {
            // En vellykket (tom) poll betyr at ev. tidligere feil er over -> nullstill backoff.
            status.success()
            målinger.registrerVellykketKjøring(topic)
            return
        }

        medLogg { debug { "Consumer for $topic polled ${records.count()} records." } }

        try {
            records.forEach { record -> process(record) }
            // det er viktig at committing av offset først skjer når alle records er behandlet ok, hvis ikke risikerer vi at records som har feilet ikke blir forsøkt på nytt hvis vi har lest flere records i en poll
            commitEtterBehandling(consumer)
            status.success()
            målinger.registrerVellykketKjøring(topic)
        } catch (e: WakeupException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            medLogg { error(t) { t.message } }
            status.failure()
            // Spol tilbake til starten av batchen slik at de samme recordene leses på nytt, uten å måtte unsubscribe og utløse en full (kostbar) rebalance.
            seekToBatchStart(consumer, records)
        }
    }

    /**
     * Committer offset etter at batchen er behandlet.
     * [stop] kaller wakeup() som er sticky, så en wakeup som traff under behandlingen får første commitSync() til å kaste [WakeupException] uten å committe.
     * Wakeupen er da brukt opp, og vi committer på nytt slik at den ferdig behandlede batchen ikke leses om igjen etter deploy.
     */
    private fun commitEtterBehandling(consumer: ApacheKafkaConsumer<K, V>) {
        try {
            consumer.commitSync()
        } catch (_: WakeupException) {
            medLogg { info { "Consumer for $topic ble vekket under commit; committer batchen på nytt før den avslutter." } }
            consumer.commitSync()
        }
    }

    /**
     * Avbruddsbar backoff: deler ventetiden opp i korte intervaller slik at [stop] (running=false) fører til at vi avslutter innen [BACKOFF_STEP_MILLIS] i stedet for å vente ut hele backoff-perioden (som kan være opptil flere minutter).
     */
    private suspend fun backoff() {
        var remaining = status.backoffDuration
        while (remaining > 0 && running) {
            val step = min(BACKOFF_STEP_MILLIS, remaining)
            delay(step.milliseconds)
            remaining -= step
        }
    }

    private fun seekToBatchStart(consumer: ApacheKafkaConsumer<K, V>, records: ConsumerRecords<K, V>) {
        records.partitions().forEach { partition ->
            val firstOffset = records.records(partition).firstOrNull()?.offset()
            if (firstOffset != null) {
                consumer.seek(partition, firstOffset)
            }
        }
    }

    private suspend fun process(record: ConsumerRecord<K, V>) {
        // noen topics bruker fnr som key, og da skal ikke disse logges til vanlig logg
        val keyLogStatement = if (kanLoggeKey) {
            "key=${record.key()} "
        } else {
            ""
        }
        try {
            consumeRecord?.invoke(record) ?: consume(record.key(), record.value())
            medLogg {
                debug {
                    "Consumed record for " +
                        "topic=${record.topic()} " +
                        keyLogStatement +
                        "partition=${record.partition()} " +
                        "offset=${record.offset()}"
                }
            }
        } catch (t: Throwable) {
            val msg = "Failed to consume record for " +
                "topic=${record.topic()} " +
                keyLogStatement +
                "partition=${record.partition()} " +
                "offset=${record.offset()}"
            throw ConsumerProcessingException(msg, t)
        }
    }

    class ConsumerProcessingException(
        msg: String,
        cause: Throwable?,
    ) : RuntimeException(msg, cause)

    internal companion object {
        private const val BACKOFF_STEP_MILLIS = 200L

        internal fun <K, V> standardConsume(): suspend (K, V) -> Unit = { _, _ ->
            error("ManagedKafkaConsumer trenger consume eller consumeRecord")
        }
    }
}
