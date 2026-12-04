package no.nav.tiltakspenger.libs.kafka.infra

import org.apache.kafka.clients.consumer.CloseOptions
import org.apache.kafka.clients.consumer.Consumer
import org.apache.kafka.clients.consumer.ConsumerGroupMetadata
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.ConsumerRecords
import org.apache.kafka.clients.consumer.OffsetAndMetadata
import org.apache.kafka.clients.consumer.OffsetAndTimestamp
import org.apache.kafka.clients.consumer.OffsetCommitCallback
import org.apache.kafka.clients.consumer.SubscriptionPattern
import org.apache.kafka.common.Metric
import org.apache.kafka.common.MetricName
import org.apache.kafka.common.PartitionInfo
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.Uuid
import org.apache.kafka.common.errors.WakeupException
import org.apache.kafka.common.header.Header
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.metrics.KafkaMetric
import org.apache.kafka.common.record.TimestampType
import java.time.Duration
import java.util.Optional
import java.util.OptionalLong
import java.util.concurrent.locks.ReentrantLock
import java.util.regex.Pattern
import kotlin.concurrent.withLock

/**
 * Trådsikker in-memory [Consumer] for enhetstesting av [ManagedKafkaConsumer] uten Docker og Testcontainers.
 *
 * Modellerer partisjonslogger, posisjoner, [seek], [commitSync], blokkerende [poll] og sticky [wakeup] slik en ekte Kafka-konsument gjør.
 */
internal class FakeKafkaConsumer<K, V>(
    private val maxPollRecords: Int = 1,
    private val initialOffsets: Map<TopicPartition, Long> = emptyMap(),
    private val pollFeil: (() -> Throwable?)? = null,
    private val wakeupFeil: (() -> Throwable?)? = null,
    private val påWakeup: () -> Unit = {},
    ekstraWakeupVedCommit: Int = 0,
) : Consumer<K, V> {
    private val lock = ReentrantLock()
    private val signal = lock.newCondition()

    private val partisjoner = linkedMapOf<TopicPartition, MutableList<ConsumerRecord<K, V>>>()
    private val posisjoner = mutableMapOf<TopicPartition, Long>()
    private val committeteOffsets = initialOffsets.toMutableMap()
    private var abonnerteTopics: Set<String> = emptySet()
    private var wakeupPending = false
    private var lukket = false
    private var gjenståendeEkstraWakeupVedCommit = ekstraWakeupVedCommit

    /** Om [close] har blitt kalt på consumeren. */
    val erLukket: Boolean
        get() = lock.withLock { lukket }

    /** Øyeblikksbilde av committete offsets per partisjon. */
    fun committedOffsets(): Map<TopicPartition, Long> = lock.withLock { committeteOffsets.toMap() }

    /** Legger til en ny record bakerst i angitt partisjon og vekker en ventende [poll] umiddelbart. */
    fun leggTil(
        topic: String,
        key: K,
        value: V,
        partition: Int = 0,
        headers: Iterable<Header> = emptyList(),
    ): Long = lock.withLock {
        val topicPartition = TopicPartition(topic, partition)
        val logg = partisjoner.getOrPut(topicPartition) { mutableListOf() }
        val offset = logg.size.toLong()
        logg.add(
            ConsumerRecord(
                topic,
                partition,
                offset,
                ConsumerRecord.NO_TIMESTAMP,
                TimestampType.NO_TIMESTAMP_TYPE,
                ConsumerRecord.NULL_SIZE,
                ConsumerRecord.NULL_SIZE,
                key,
                value,
                RecordHeaders(headers),
                Optional.empty(),
            ),
        )
        signal.signalAll()
        offset
    }

    override fun subscribe(topics: Collection<String>) = lock.withLock {
        abonnerteTopics = topics.toSet()
        signal.signalAll()
    }

    override fun poll(timeout: Duration): ConsumerRecords<K, V> {
        lock.withLock {
            krevIkkeWakeup()
            pollFeil?.invoke()?.let { throw it }

            var gjenståendeNanosekunder = timeout.toNanos()
            while (true) {
                krevIkkeWakeup()
                val batch = hentBatch()
                if (batch.isNotEmpty()) {
                    val nesteOffsets = batch.mapValues { (partisjon, _) -> OffsetAndMetadata(posisjoner.getValue(partisjon)) }
                    return ConsumerRecords(batch, nesteOffsets)
                }
                if (gjenståendeNanosekunder <= 0L) {
                    return ConsumerRecords.empty()
                }
                gjenståendeNanosekunder = signal.awaitNanos(gjenståendeNanosekunder)
            }
        }
    }

    override fun commitSync() = lock.withLock {
        krevIkkeWakeup()
        if (gjenståendeEkstraWakeupVedCommit > 0) {
            gjenståendeEkstraWakeupVedCommit--
            throw WakeupException()
        }
        posisjoner.forEach { (partisjon, posisjon) ->
            committeteOffsets[partisjon] = posisjon
        }
    }

    override fun seek(partition: TopicPartition, offset: Long) = lock.withLock {
        posisjoner[partition] = offset
    }

    override fun wakeup() {
        wakeupFeil?.invoke()?.let { throw it }
        lock.withLock {
            wakeupPending = true
            signal.signalAll()
        }
        påWakeup()
    }

    override fun close() = lock.withLock {
        lukket = true
        signal.signalAll()
    }

    @Deprecated("Deprecated in Java")
    override fun close(timeout: Duration) = close()

    override fun close(option: CloseOptions) = close()

    private fun krevIkkeWakeup() {
        if (wakeupPending) {
            wakeupPending = false
            throw WakeupException()
        }
    }

    private fun hentBatch(): Map<TopicPartition, List<ConsumerRecord<K, V>>> {
        val resultat = linkedMapOf<TopicPartition, List<ConsumerRecord<K, V>>>()
        var igjen = maxPollRecords
        for ((partisjon, logg) in partisjoner) {
            if (igjen <= 0) break
            if (partisjon.topic() !in abonnerteTopics) continue
            val fra = posisjoner.getOrPut(partisjon) { initialOffsets[partisjon] ?: 0L }
            if (fra >= logg.size) continue
            val til = minOf(logg.size.toLong(), fra + igjen)
            resultat[partisjon] = logg.subList(fra.toInt(), til.toInt()).toList()
            posisjoner[partisjon] = til
            igjen -= (til - fra).toInt()
        }
        return resultat
    }

    override fun assignment(): Set<TopicPartition> = throw UnsupportedOperationException()

    override fun subscription(): Set<String> = throw UnsupportedOperationException()

    override fun subscribe(topics: Collection<String>, callback: ConsumerRebalanceListener) =
        throw UnsupportedOperationException()

    override fun assign(partitions: Collection<TopicPartition>) = throw UnsupportedOperationException()

    override fun subscribe(pattern: Pattern, callback: ConsumerRebalanceListener) =
        throw UnsupportedOperationException()

    override fun subscribe(pattern: Pattern) = throw UnsupportedOperationException()

    override fun subscribe(pattern: SubscriptionPattern, callback: ConsumerRebalanceListener) =
        throw UnsupportedOperationException()

    override fun subscribe(pattern: SubscriptionPattern) = throw UnsupportedOperationException()

    override fun unsubscribe() = throw UnsupportedOperationException()

    override fun commitSync(timeout: Duration) = throw UnsupportedOperationException()

    override fun commitSync(offsets: Map<TopicPartition, OffsetAndMetadata>) =
        throw UnsupportedOperationException()

    override fun commitSync(offsets: Map<TopicPartition, OffsetAndMetadata>, timeout: Duration) =
        throw UnsupportedOperationException()

    override fun commitAsync() = throw UnsupportedOperationException()

    override fun commitAsync(callback: OffsetCommitCallback) = throw UnsupportedOperationException()

    override fun commitAsync(
        offsets: Map<TopicPartition, OffsetAndMetadata>,
        callback: OffsetCommitCallback,
    ) = throw UnsupportedOperationException()

    override fun registerMetricForSubscription(metric: KafkaMetric) = throw UnsupportedOperationException()

    override fun unregisterMetricFromSubscription(metric: KafkaMetric) = throw UnsupportedOperationException()

    override fun seek(partition: TopicPartition, offsetAndMetadata: OffsetAndMetadata) =
        throw UnsupportedOperationException()

    override fun seekToBeginning(partitions: Collection<TopicPartition>) = throw UnsupportedOperationException()

    override fun seekToEnd(partitions: Collection<TopicPartition>) = throw UnsupportedOperationException()

    override fun position(partition: TopicPartition): Long = throw UnsupportedOperationException()

    override fun position(partition: TopicPartition, timeout: Duration): Long = throw UnsupportedOperationException()

    override fun committed(partitions: Set<TopicPartition>): Map<TopicPartition, OffsetAndMetadata> =
        throw UnsupportedOperationException()

    override fun committed(
        partitions: Set<TopicPartition>,
        timeout: Duration,
    ): Map<TopicPartition, OffsetAndMetadata> = throw UnsupportedOperationException()

    override fun clientInstanceId(timeout: Duration): Uuid = throw UnsupportedOperationException()

    override fun metrics(): Map<MetricName, Metric> = throw UnsupportedOperationException()

    override fun partitionsFor(topic: String): List<PartitionInfo> = throw UnsupportedOperationException()

    override fun partitionsFor(topic: String, timeout: Duration): List<PartitionInfo> =
        throw UnsupportedOperationException()

    override fun listTopics(): Map<String, List<PartitionInfo>> = throw UnsupportedOperationException()

    override fun listTopics(timeout: Duration): Map<String, List<PartitionInfo>> =
        throw UnsupportedOperationException()

    override fun paused(): Set<TopicPartition> = throw UnsupportedOperationException()

    override fun pause(partitions: Collection<TopicPartition>) = throw UnsupportedOperationException()

    override fun resume(partitions: Collection<TopicPartition>) = throw UnsupportedOperationException()

    override fun offsetsForTimes(timestampsToSearch: Map<TopicPartition, Long>): Map<TopicPartition, OffsetAndTimestamp> =
        throw UnsupportedOperationException()

    override fun offsetsForTimes(
        timestampsToSearch: Map<TopicPartition, Long>,
        timeout: Duration,
    ): Map<TopicPartition, OffsetAndTimestamp> = throw UnsupportedOperationException()

    override fun beginningOffsets(partitions: Collection<TopicPartition>): Map<TopicPartition, Long> =
        throw UnsupportedOperationException()

    override fun beginningOffsets(
        partitions: Collection<TopicPartition>,
        timeout: Duration,
    ): Map<TopicPartition, Long> = throw UnsupportedOperationException()

    override fun endOffsets(partitions: Collection<TopicPartition>): Map<TopicPartition, Long> =
        throw UnsupportedOperationException()

    override fun endOffsets(
        partitions: Collection<TopicPartition>,
        timeout: Duration,
    ): Map<TopicPartition, Long> = throw UnsupportedOperationException()

    override fun currentLag(topicPartition: TopicPartition): OptionalLong = throw UnsupportedOperationException()

    override fun groupMetadata(): ConsumerGroupMetadata = throw UnsupportedOperationException()

    override fun enforceRebalance() = throw UnsupportedOperationException()

    override fun enforceRebalance(reason: String) = throw UnsupportedOperationException()
}
