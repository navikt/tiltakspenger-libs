package no.nav.tiltakspenger.libs.personklient.infra.skjerming

import arrow.core.nonEmptyListOf
import arrow.core.right
import com.marcinziolo.kotlin.wiremock.equalTo
import com.marcinziolo.kotlin.wiremock.post
import com.marcinziolo.kotlin.wiremock.returns
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeTypeOf
import kotlinx.coroutines.test.runTest
import no.nav.tiltakspenger.libs.common.AccessToken
import no.nav.tiltakspenger.libs.common.CorrelationId
import no.nav.tiltakspenger.libs.common.FnrGenerator
import no.nav.tiltakspenger.libs.common.fixedClock
import no.nav.tiltakspenger.libs.common.withWireMockServer
import no.nav.tiltakspenger.libs.httpklient.infra.transport.FakeHttpTransport
import no.nav.tiltakspenger.libs.personklient.pdl.FellesSkjermingError
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceLock
import java.io.IOException
import java.net.URI
import java.time.Instant

/**
 * Testene bruker FakeHttpTransport for klientpipelinen, mens create-røyktesten verifiserer wire-formatet via WireMock.
 */
// WireMock-tester serialiseres: parallell kjøring gir ingen fartsvinst, men skaper CPU-press og ustabile timeouts.
@ResourceLock("wiremock")
internal class FellesHttpSkjermingsklientTest {

    private val token = AccessToken("skjerming-token", Instant.now(fixedClock).plusSeconds(3600))
    private val fnr = FnrGenerator().generer()
    private val annetFnr = FnrGenerator(start = 1).generer()
    private val correlationId = CorrelationId("test-correlation-id")

    private fun klient(
        baseUrl: String,
        getToken: suspend () -> AccessToken = { token },
        transport: FakeHttpTransport = FakeHttpTransport(),
    ) = FellesHttpSkjermingsklient(
        endepunkt = baseUrl,
        getToken = getToken,
        clock = fixedClock,
        transport = transport,
    )

    @Test
    fun `create gir en fungerende klient - offentlig inngang med påkrevd clock`() {
        withWireMockServer { wiremock ->
            wiremock.post {
                url equalTo "/skjermet"
            } returns {
                statusCode = 200
                header = "Content-Type" to "application/json"
                body = "false"
            }

            val skjermingsklient = FellesSkjermingsklient.create(endepunkt = wiremock.baseUrl(), getToken = { token }, clock = fixedClock)

            runTest {
                skjermingsklient.erSkjermetPerson(fnr, correlationId) shouldBe false.right()
            }
        }
    }

    @Test
    fun `erSkjermetPerson parser boolsk svar og sender payload, Nav-Call-Id og bearer-token`() {
        val transport = FakeHttpTransport()
        transport.leggIKøJson(json = "true")

        runTest {
            klient("http://skjerming.test", transport = transport).erSkjermetPerson(fnr, correlationId) shouldBe true.right()
        }

        val kall = transport.mottatteKall.single()
        kall.uri shouldBe URI.create("http://skjerming.test/skjermet")
        kall.request.headers().firstValue("Nav-Call-Id").get() shouldBe "test-correlation-id"
        kall.request.headers().firstValue("Authorization").get() shouldBe "Bearer skjerming-token"
        kall.request.headers().firstValue("Content-Type").get() shouldBe "application/json"
        kall.bodyTekst shouldBe """{"personident":"${fnr.verdi}"}"""
    }

    @Test
    fun `erSkjermetPerson mapper false-svar`() {
        val transport = FakeHttpTransport()
        transport.leggIKøJson(json = "false")

        runTest {
            klient("http://skjerming.test", transport = transport).erSkjermetPerson(fnr, correlationId) shouldBe false.right()
        }
    }

    @Test
    fun `svar som ikke er boolsk mappes til DeserializationException med body og status`() {
        val transport = FakeHttpTransport()
        transport.leggIKøStatus(statusCode = 200, body = "definitivt-ikke-json")

        runTest {
            klient("http://skjerming.test", transport = transport).erSkjermetPerson(fnr, correlationId).swap().getOrNull()!!.also {
                it.shouldBeTypeOf<FellesSkjermingError.DeserializationException>()
                it.body shouldBe "definitivt-ikke-json"
                it.status shouldBe 200
            }
        }
    }

    @Test
    fun `ikke-2xx mappes til Ikke2xx med status og body`() {
        val transport = FakeHttpTransport()
        transport.leggIKøStatus(statusCode = 503, body = "utilgjengelig")

        runTest {
            klient("http://skjerming.test", transport = transport).erSkjermetPerson(fnr, correlationId).swap().getOrNull()!!.also {
                it.shouldBeTypeOf<FellesSkjermingError.Ikke2xx>()
                it.status shouldBe 503
                it.body shouldBe "utilgjengelig"
            }
        }
    }

    @Test
    fun `erSkjermetPersoner mapper bulk-svar til Fnr-nøkler og dedupliserer payloaden`() {
        val transport = FakeHttpTransport()
        transport.leggIKøJson(json = """{"${fnr.verdi}":true,"${annetFnr.verdi}":false}""")

        runTest {
            klient("http://skjerming.test", transport = transport).erSkjermetPersoner(nonEmptyListOf(fnr, annetFnr, fnr), correlationId) shouldBe
                mapOf(fnr to true, annetFnr to false).right()
        }

        val kall = transport.mottatteKall.single()
        kall.uri shouldBe URI.create("http://skjerming.test/skjermetBulk")
        kall.request.headers().firstValue("Nav-Call-Id").get() shouldBe "test-correlation-id"
        kall.request.headers().firstValue("Authorization").get() shouldBe "Bearer skjerming-token"
        kall.bodyTekst shouldBe """{"personidenter":["${fnr.verdi}","${annetFnr.verdi}"]}"""
    }

    @Test
    fun `bulk-svar med ugyldig fnr-nøkkel mappes til DeserializationException`() {
        val transport = FakeHttpTransport()
        transport.leggIKøJson(json = """{"ikke-et-fnr":true}""")

        runTest {
            klient("http://skjerming.test", transport = transport).erSkjermetPersoner(nonEmptyListOf(fnr), correlationId).swap().getOrNull()!!.also {
                it.shouldBeTypeOf<FellesSkjermingError.DeserializationException>()
                it.status shouldBe 200
            }
        }
    }

    @Test
    fun `bulk-oppslag med ikke-2xx mappes til Ikke2xx`() {
        val transport = FakeHttpTransport()
        transport.leggIKøStatus(statusCode = 503, body = "utilgjengelig", contentType = "text/plain")

        runTest {
            klient("http://skjerming.test", transport = transport).erSkjermetPersoner(nonEmptyListOf(fnr), correlationId).swap().getOrNull()!!.also {
                it.shouldBeTypeOf<FellesSkjermingError.Ikke2xx>()
                it.status shouldBe 503
            }
        }
    }

    @Test
    fun `bulk-oppslag der getToken kaster mappes til NetworkError`() {
        val transport = FakeHttpTransport()

        runTest {
            val feil = klient("http://skjerming.test", getToken = { error("token-feil") }, transport = transport)
                .erSkjermetPersoner(nonEmptyListOf(fnr), correlationId)
                .swap()
                .getOrNull()!!

            feil.shouldBeTypeOf<FellesSkjermingError.NetworkError>()
            feil.exception?.message shouldBe "token-feil"
        }
    }

    @Test
    fun `nettverksfeil mappes til NetworkError`() {
        val transport = FakeHttpTransport()
        transport.leggIKøException(IOException("simulert nettverksfeil"))

        runTest {
            klient("http://skjerming.test", transport = transport)
                .erSkjermetPerson(fnr, correlationId)
                .swap()
                .getOrNull()!!
                .shouldBeTypeOf<FellesSkjermingError.NetworkError>()
        }
    }

    @Test
    fun `getToken som kaster mappes til NetworkError, som før migreringen`() {
        val transport = FakeHttpTransport()

        runTest {
            val feil = klient("http://skjerming.test", getToken = { error("token-feil") }, transport = transport)
                .erSkjermetPerson(fnr, correlationId)
                .swap()
                .getOrNull()!!

            feil.shouldBeTypeOf<FellesSkjermingError.NetworkError>()
            feil.exception?.message shouldBe "token-feil"
        }
    }
}
