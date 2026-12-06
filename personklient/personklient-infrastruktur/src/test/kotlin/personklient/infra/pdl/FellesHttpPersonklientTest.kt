package no.nav.tiltakspenger.libs.personklient.infra.pdl

import arrow.core.left
import com.marcinziolo.kotlin.wiremock.equalTo
import com.marcinziolo.kotlin.wiremock.post
import com.marcinziolo.kotlin.wiremock.returns
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeTypeOf
import kotlinx.coroutines.test.runTest
import no.nav.tiltakspenger.libs.common.AccessToken
import no.nav.tiltakspenger.libs.common.fixedClock
import no.nav.tiltakspenger.libs.common.withWireMockServer
import no.nav.tiltakspenger.libs.httpklient.HttpKlientError
import no.nav.tiltakspenger.libs.httpklient.Timeoutfase
import no.nav.tiltakspenger.libs.httpklient.endepunkt
import no.nav.tiltakspenger.libs.httpklient.infra.transport.FakeHttpTransport
import no.nav.tiltakspenger.libs.personklient.infra.pdl.FellesPersonklientError.DeserializationException
import no.nav.tiltakspenger.libs.personklient.infra.pdl.FellesPersonklientError.UkjentFeil
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceLock
import java.io.IOException
import java.net.URI
import java.net.http.HttpConnectTimeoutException
import java.time.Instant
import kotlin.time.Duration.Companion.milliseconds

// WireMock-tester serialiseres: parallell kjøring gir ingen fartsvinst, men skaper CPU-press og ustabile timeouts.
@ResourceLock("wiremock")
internal class FellesHttpPersonklientTest {

    private val token = AccessToken("token", Instant.now(fixedClock).plusSeconds(3600))

    @Test
    fun `create gir en fungerende klient - offentlig inngang med påkrevd clock`() {
        withWireMockServer { wiremock ->
            wiremock.post {
                url equalTo "/"
            } returns {
                statusCode = 200
                header = "Content-Type" to "application/json"
                body = pdlResponse
            }

            val pdlClient = FellesPersonklient.create(endepunkt = wiremock.baseUrl(), clock = fixedClock)

            runTest {
                pdlClient.graphqlRequest(token, "{}").getOrNull()!!
            }
        }
    }

    @Test
    fun `should be able to serialize non-errors`() {
        withWireMockServer { wiremock ->
            wiremock.post {
                url equalTo "/"
            } returns {
                statusCode = 200
                header = "Content-Type" to "application/json"
                body = pdlResponse
            }

            val pdlClient = FellesHttpPersonklient(
                endepunkt = wiremock.baseUrl(),
                clock = fixedClock,
                connectTimeout = 100.milliseconds,
            )
            runTest {
                pdlClient.graphqlRequest(token, "{}").getOrNull()!!
            }
        }
    }

    @Test
    fun `should be able to serialize errors`() {
        withWireMockServer { wiremock ->
            wiremock.post {
                url equalTo "/"
            } returns {
                statusCode = 200
                header = "Content-Type" to "application/json"
                body = pdlErrorResponse
            }
            val pdlClient = FellesHttpPersonklient(
                endepunkt = wiremock.baseUrl(),
                clock = fixedClock,
                connectTimeout = 100.milliseconds,
            )
            runTest {
                pdlClient.graphqlRequest(token, "body").swap().getOrNull()!! shouldBe UkjentFeil(
                    errors = listOf(
                        PdlError(
                            message = "Validation error of type FieldUndefined: Field 'rettIdentitetErUkjentadsa' in type 'FalskIdentitet' is undefined @ 'hentPerson/falskIdentitet/rettIdentitetErUkjentadsa'",
                            locations = listOf(PdlErrorLocation(line = 5, column = 7)),
                            path = null,
                            extensions = PdlErrorExtension(code = null, classification = "ValidationError"),
                        ),
                    ),
                )
            }
        }
    }

    @Test
    fun `should handle `() {
        val response = """{ "lol": "lal" }"""
        withWireMockServer { wiremock ->
            wiremock.post {
                url equalTo "/"
            } returns {
                statusCode = 200
                header = "Content-Type" to "application/json"
                body = response
            }

            val pdlClient = FellesHttpPersonklient(
                endepunkt = wiremock.baseUrl(),
                clock = fixedClock,
                connectTimeout = 100.milliseconds,
            )
            runTest {
                pdlClient.graphqlRequest(token, "body") shouldBe FellesPersonklientError.ResponsManglerData.left()
            }
        }
    }

    @Test
    fun `should map invalid json to serialization`() {
        val response = """asd{ "lol": "lal" }"""
        withWireMockServer { wiremock ->
            wiremock.post {
                url equalTo "/"
            } returns {
                statusCode = 200
                header = "Content-Type" to "application/json"
                body = response
            }

            val pdlClient = FellesHttpPersonklient(
                endepunkt = wiremock.baseUrl(),
                clock = fixedClock,
                connectTimeout = 100.milliseconds,
            )
            runTest {
                pdlClient.graphqlRequest(token, "body").swap().getOrNull()!!.also {
                    it.shouldBeTypeOf<DeserializationException>()
                    it.exception.shouldBeTypeOf<tools.jackson.core.exc.StreamReadException>()
                    it.exception.message shouldContain "Unrecognized token 'asd'"
                }
            }
        }
    }

    @Test
    fun `should handle navn with null in folkeregisterdata`() {
        withWireMockServer { wiremock ->
            wiremock.post {
                url equalTo "/"
            } returns {
                statusCode = 200
                header = "Content-Type" to "application/json"
                body = pdlResponseManglerFolkeregisterdata
            }
            val pdlClient = FellesHttpPersonklient(
                endepunkt = wiremock.baseUrl(),
                clock = fixedClock,
                connectTimeout = 100.milliseconds,
            )
            runTest {
                pdlClient.graphqlRequest(token, "body").getOrNull()!!
            }
        }
    }

    @Test
    fun `sender bearer token, tema, behandlingsnummer og graphql-payloaden verbatim`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøJson(json = pdlResponse)
        val pdlClient = FellesHttpPersonklient(
            endepunkt = "http://pdl.test/graphql",
            clock = fixedClock,
            transport = transport,
        )

        pdlClient.graphqlRequest(token, """{"query":"hentPerson"}""").getOrNull()!!

        val kall = transport.mottatteKall.single()
        kall.uri shouldBe URI.create("http://pdl.test/graphql")
        kall.request.headers().firstValue("Authorization").get() shouldBe "Bearer token"
        kall.request.headers().firstValue("Tema").get() shouldBe "IND"
        kall.request.headers().firstValue("behandlingsnummer").get() shouldBe "B470"
        kall.request.headers().firstValue("Content-Type").get() shouldBe "application/json"
        kall.request.headers().firstValue("Accept").get() shouldBe "application/json"
        kall.bodyTekst shouldBe """{"query":"hentPerson"}"""
    }

    @Test
    fun `401 mappes til Ikke2xx med status og lesbar body`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøStatus(statusCode = 401, body = "unauthorized")
        val pdlClient = FellesHttpPersonklient(
            endepunkt = "http://pdl.test/graphql",
            clock = fixedClock,
            transport = transport,
        )

        pdlClient.graphqlRequest(token, "{}").swap().getOrNull()!!.also {
            it.shouldBeTypeOf<FellesPersonklientError.Ikke2xx>()
            it.status shouldBe 401
            it.body shouldBe "unauthorized"
        }
    }

    @Test
    fun `request som ikke lar seg bygge mappes til NetworkError`() = runTest {
        // Ikke-ASCII-hostnavn avvises av JDK-ens HttpRequest-validering før noe sendes (RequestIkkeSendt).
        val pdlClient = FellesHttpPersonklient(
            endepunkt = "http://pdl-æøå.test/graphql",
            clock = fixedClock,
            transport = FakeHttpTransport(),
        )

        pdlClient.graphqlRequest(token, "{}").swap().getOrNull()!!
            .shouldBeTypeOf<FellesPersonklientError.NetworkError>()
    }

    @Test
    fun `PDL-error med fant-ikke-person-melding mappes til FantIkkePerson`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøJson(json = """{"errors":[{"message":"Fant ikke person","locations":[],"extensions":{"classification":"NotFound"}}],"data":null}""")
        val pdlClient = FellesHttpPersonklient(
            endepunkt = "http://pdl.test/graphql",
            clock = fixedClock,
            transport = transport,
        )

        pdlClient.graphqlRequest(token, "{}").swap().getOrNull()!! shouldBe FellesPersonklientError.FantIkkePerson
    }

    @Test
    fun `ikke-2xx mappes til Ikke2xx med status og lesbar body`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøStatus(statusCode = 500, body = "intern serverfeil")
        val pdlClient = FellesHttpPersonklient(
            endepunkt = "http://pdl.test/graphql",
            clock = fixedClock,
            transport = transport,
        )

        pdlClient.graphqlRequest(token, "{}").swap().getOrNull()!!.also {
            it.shouldBeTypeOf<FellesPersonklientError.Ikke2xx>()
            it.status shouldBe 500
            it.body shouldBe "intern serverfeil"
        }
    }

    @Test
    fun `transportfeil mappes til NetworkError`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøKast(IOException("simulert nettverksfeil"))
        val pdlClient = FellesHttpPersonklient(
            endepunkt = "http://pdl.test/graphql",
            clock = fixedClock,
            transport = transport,
        )

        pdlClient.graphqlRequest(token, "{}").swap().getOrNull()!!.also {
            it.shouldBeTypeOf<FellesPersonklientError.NetworkError>()
            it.exception?.message shouldBe "simulert nettverksfeil"
        }
    }

    /**
     * Klienten logger ikke selv lenger, så alt konsumenten trenger for å skrive én god feillinje må ligge i feilen.
     * Testen pinner nettopp det: feilart og endepunkt, som stacktracen fra en asynkron transportfeil aldri kan gi oss.
     */
    @Test
    fun `feilen bærer feilart og endepunkt videre til konsumentens logging`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøKast(HttpConnectTimeoutException("HTTP connect timed out"))
        val pdlClient = FellesHttpPersonklient(
            endepunkt = "http://pdl.test/graphql",
            clock = fixedClock,
            transport = transport,
        )

        val feil = pdlClient.graphqlRequest(token, "{}").swap().getOrNull()!!
        feil.shouldBeTypeOf<FellesPersonklientError.NetworkError>()

        feil.httpKlientError.shouldBeTypeOf<HttpKlientError.Timeout>().fase shouldBe Timeoutfase.Oppkobling
        feil.httpKlientError.beskrivelse shouldBe "Timeout (oppkobling)"
        feil.httpKlientError.endepunkt shouldBe "POST http://pdl.test/graphql"
    }
}
