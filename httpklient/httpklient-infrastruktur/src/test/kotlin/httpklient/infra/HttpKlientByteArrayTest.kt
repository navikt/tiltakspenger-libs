package no.nav.tiltakspenger.libs.httpklient.infra

import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import no.nav.tiltakspenger.libs.common.getOrFail
import no.nav.tiltakspenger.libs.common.withWireMockServer
import no.nav.tiltakspenger.libs.httpklient.HttpKlientError
import no.nav.tiltakspenger.libs.httpklient.infra.kall.SerialisertJson
import no.nav.tiltakspenger.libs.httpklient.infra.transport.FakeHttpTransport
import no.nav.tiltakspenger.libs.httpklient.infra.transport.TransportRespons
import no.nav.tiltakspenger.libs.httpklient.requestHeader
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceLock
import java.net.URI

/**
 * Verifiserer binære responser (PDF via [HttpKlient.getPdf]/[HttpKlient.postJsonMotPdf]) og tekst-dekodingen i metadata.
 * Kjernegarantien er todelt: konsumenten får bytene eksakt som de kom på wire, mens metadata/feil ([no.nav.tiltakspenger.libs.httpklient.HttpKlientMetadata.rawResponseString], [HttpKlientError.ResponsMottatt.body]) forblir lesbar tekst som trygt kan sendes til sikkerlogg.
 */
// WireMock-tester serialiseres: parallell kjøring gir ingen fartsvinst, men skaper CPU-press og ustabile timeouts.
@ResourceLock("wiremock")
internal class HttpKlientByteArrayTest {
    // %PDF-magic etterfulgt av bytes som er ugyldige som UTF-8, slik at enhver charset-dekoding underveis ville korruptert innholdet.
    private val binærBody = byteArrayOf(0x25, 0x50, 0x44, 0x46, 0xFF.toByte(), 0xFE.toByte(), 0x00, 0x9C.toByte())

    @Test
    fun `getPdf bevarer bytene eksakt og gir placeholder i rawResponseString`() = runTest {
        withWireMockServer { wiremock ->
            wiremock.stubFor(
                get(urlEqualTo("/pdf")).willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/pdf").withBody(binærBody),
                ),
            )
            testHttpKlient().use { klient ->

                val response = klient.getPdf(URI.create("${wiremock.baseUrl()}/pdf")).getOrFail()

                response.body.toList() shouldBe binærBody.toList()
                // Sikkerloggen til konsumentene skal aldri få rå binærdata — kun en placeholder.
                response.metadata.rawResponseString shouldBe "<binær respons, 8 bytes>"
            }
        }
    }

    @Test
    fun `postJsonMotPdf sender JSON og mottar bytene eksakt`() = runTest {
        withWireMockServer { wiremock ->
            wiremock.stubFor(
                post(urlEqualTo("/genpdf")).willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/pdf").withBody(binærBody),
                ),
            )
            testHttpKlient().use { klient ->

                val response = klient.postJsonMotPdf(
                    uri = URI.create("${wiremock.baseUrl()}/genpdf"),
                    body = SerialisertJson("""{"brev":"vedtak"}"""),
                ).getOrFail()

                response.body.toList() shouldBe binærBody.toList()
                wiremock.verify(
                    1,
                    postRequestedFor(urlEqualTo("/genpdf"))
                        .withHeader("Accept", equalTo("application/pdf"))
                        .withHeader("Content-Type", equalTo("application/json")),
                )
            }
        }
    }

    @Test
    fun `postJsonMotPdf med dto-body serialiserer payloaden og mottar bytene`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøBytes(binærBody, contentType = "application/pdf")
        val klient = fakeHttpKlient(transport)
        val uri = URI.create("http://pdf.test/genpdf-dto")

        val response = klient.postJsonMotPdf(
            uri = uri,
            body = TestRequestDto(id = "brev", antall = 1),
        ).getOrFail()

        response.body.toList() shouldBe binærBody.toList()
        val call = transport.mottatteKall.single()
        call.metode shouldBe "POST"
        call.uri shouldBe uri
        call.request.headers().firstValue("Content-Type").orElse(null) shouldBe "application/json"
        call.bodyTekst shouldBe """{"id":"brev","antall":1}"""
    }

    @Test
    fun `Accept-headeren følger metoden - pdf for getPdf og json for getJson`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøBytes(binærBody, contentType = "application/pdf")
        transport.leggIKøJson("""{"status":"ok","antall":1}""")
        val klient = fakeHttpKlient(transport)
        val pdfUri = URI.create("http://pdf.test/bytes")
        val jsonUri = URI.create("http://pdf.test/dto")

        klient.getPdf(pdfUri).getOrFail().metadata.requestHeader("Accept") shouldBe "application/pdf"
        klient.getJson<TestResponseDto>(jsonUri).getOrFail().metadata.requestHeader("Accept") shouldBe "application/json"

        val (pdfCall, jsonCall) = transport.mottatteKall
        pdfCall.metode shouldBe "GET"
        pdfCall.uri shouldBe pdfUri
        pdfCall.request.headers().firstValue("Accept").orElse(null) shouldBe "application/pdf"
        jsonCall.metode shouldBe "GET"
        jsonCall.uri shouldBe jsonUri
        jsonCall.request.headers().firstValue("Accept").orElse(null) shouldBe "application/json"
    }

    @Test
    fun `rawResponseString dekodes med eksplisitt charset fra Content-Type`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøBytes("blåbærsyltetøy".toByteArray(Charsets.ISO_8859_1), contentType = "text/plain; charset=ISO-8859-1")
        val klient = fakeHttpKlient(transport)

        val response = klient.getPdf(URI.create("http://pdf.test/latin1")).getOrFail()

        // Tekstlig Content-Type gir dekodet tekst i metadata, uansett hvilken metode som hentet bytene.
        response.metadata.rawResponseString shouldBe "blåbærsyltetøy"
        response.body.toList() shouldBe "blåbærsyltetøy".toByteArray(Charsets.ISO_8859_1).toList()
    }

    @Test
    fun `rawResponseString uten charset i Content-Type dekodes som UTF-8`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøBytes("blåbærsyltetøy".toByteArray(Charsets.UTF_8), contentType = "text/plain")
        val klient = fakeHttpKlient(transport)

        klient.getPdf(URI.create("http://pdf.test/utf8")).getOrFail().metadata.rawResponseString shouldBe "blåbærsyltetøy"
    }

    @Test
    fun `charset-parameter med mellomrom rundt likhetstegnet godtas, selv om RFC 9110 ikke tillater det`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøBytes("blåbærsyltetøy".toByteArray(Charsets.ISO_8859_1), contentType = "text/plain; charset = ISO-8859-1")
        val klient = fakeHttpKlient(transport)

        klient.getPdf(URI.create("http://pdf.test/latin1-slurvete")).getOrFail().metadata.rawResponseString shouldBe "blåbærsyltetøy"
    }

    @Test
    fun `respons uten Content-Type behandles som tekst med UTF-8 i metadata`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKø(TransportRespons(statusCode = 200, headere = emptyMap(), body = "blåbærsyltetøy".toByteArray(Charsets.UTF_8)))
        val klient = fakeHttpKlient(transport)

        klient.getPdf(URI.create("http://pdf.test/uten-content-type")).getOrFail().metadata.rawResponseString shouldBe "blåbærsyltetøy"
    }

    @Test
    fun `ugyldig charset-navn i Content-Type faller tilbake til UTF-8 i stedet for å feile kallet`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøBytes("blåbærsyltetøy".toByteArray(Charsets.UTF_8), contentType = "text/plain; charset=finnes-ikke")
        val klient = fakeHttpKlient(transport)

        klient.getPdf(URI.create("http://pdf.test/rart-charset")).getOrFail().metadata.rawResponseString shouldBe "blåbærsyltetøy"
    }

    @Test
    fun `JSON-deserialisering fra bytes fungerer, inkludert norske tegn`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøBytes("""{"status":"blåbær","antall":2}""".toByteArray(Charsets.UTF_8), contentType = "application/json")
        val klient = fakeHttpKlient(transport)

        val response = klient.getJson<TestResponseDto>(URI.create("http://pdf.test/json")).getOrFail()

        response.body shouldBe TestResponseDto(status = "blåbær", antall = 2)
        // JSON er tekstlig innhold, så rawResponseString forblir den lesbare JSON-en.
        response.metadata.rawResponseString shouldBe """{"status":"blåbær","antall":2}"""
    }

    @Test
    fun `UventetStatus for binær respons gir placeholder i body og rawResponseString`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøBytes(binærBody, contentType = "application/pdf", statusCode = 500)
        val klient = fakeHttpKlient(transport)

        val error = klient.getPdf(URI.create("http://pdf.test/binaer-feil")).swap().getOrNull()!!

        val uventetStatus = error.shouldBeInstanceOf<HttpKlientError.UventetStatus>()
        uventetStatus.statusCode shouldBe 500
        uventetStatus.body shouldBe "<binær respons, 8 bytes>"
        uventetStatus.metadata.rawResponseString shouldBe "<binær respons, 8 bytes>"
    }

    @Test
    fun `UventetStatus med tekstlig feil-body forblir lesbar, også for +json-suffikser`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøStatus(400, """{"title":"ugyldig request"}""", contentType = "application/problem+json")
        val klient = fakeHttpKlient(transport)

        val error = klient.getPdf(URI.create("http://pdf.test/problem")).swap().getOrNull()!!

        val uventetStatus = error.shouldBeInstanceOf<HttpKlientError.UventetStatus>()
        uventetStatus.body shouldBe """{"title":"ugyldig request"}"""
        uventetStatus.metadata.rawResponseString shouldBe """{"title":"ugyldig request"}"""
    }

    @Test
    fun `DeserializationError for binær respons gir placeholder i body, ikke rå bytes`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøBytes(binærBody, contentType = "application/pdf")
        val klient = fakeHttpKlient(transport)

        val error = klient.getJson<TestResponseDto>(URI.create("http://pdf.test/binaer-som-dto")).swap().getOrNull()!!

        val deserializationError = error.shouldBeInstanceOf<HttpKlientError.DeserializationError>()
        deserializationError.body shouldBe "<binær respons, 8 bytes>"
        deserializationError.metadata.rawResponseString shouldBe "<binær respons, 8 bytes>"
    }
}
