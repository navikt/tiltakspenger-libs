package no.nav.tiltakspenger.libs.kafka.infra

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.apache.kafka.clients.producer.MockProducer
import org.apache.kafka.common.serialization.StringSerializer
import org.junit.jupiter.api.Test

class ProducerTest {

    @Test
    fun `produce sender melding til underliggende produsent med kanLoggeKey true`() {
        val mockProducer = MockProducer(true, null, StringSerializer(), StringSerializer())
        val producer = Producer(producer = mockProducer, kanLoggeKey = true)

        producer.produce(topic = "test-topic", key = "nøkkel", value = "verdi")

        mockProducer.history() shouldHaveSize 1
        mockProducer.history().single().topic() shouldBe "test-topic"
        mockProducer.history().single().key() shouldBe "nøkkel"
        mockProducer.history().single().value() shouldBe "verdi"
    }

    @Test
    fun `produce sender melding til underliggende produsent med kanLoggeKey false`() {
        val mockProducer = MockProducer(true, null, StringSerializer(), StringSerializer())
        val producer = Producer(producer = mockProducer, kanLoggeKey = false)

        producer.produce(topic = "sensitiv-topic", key = "sensitiv-nøkkel", value = "verdi")

        mockProducer.history() shouldHaveSize 1
        mockProducer.history().single().topic() shouldBe "sensitiv-topic"
        mockProducer.history().single().key() shouldBe "sensitiv-nøkkel"
        mockProducer.history().single().value() shouldBe "verdi"
    }

    @Test
    fun `close lukker underliggende produsent`() {
        val mockProducer = MockProducer(true, null, StringSerializer(), StringSerializer())
        val producer = Producer(producer = mockProducer, kanLoggeKey = false)

        producer.close()

        mockProducer.closed() shouldBe true
    }

    @Test
    fun `offentlig konstruktør oppretter og lukker KafkaProducer uten broker`() {
        val producer = Producer<String, String>(
            producerConfig = KafkaConfig("localhost:1").producerConfig(),
            kanLoggeKey = false,
        )

        producer.close()
    }
}
