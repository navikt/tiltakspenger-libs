package no.nav.tiltakspenger.libs.httpklient.infra

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import no.nav.tiltakspenger.libs.common.getOrFail
import no.nav.tiltakspenger.libs.httpklient.infra.kall.Header
import no.nav.tiltakspenger.libs.httpklient.infra.kall.Nullregel
import no.nav.tiltakspenger.libs.httpklient.infra.kall.Statusregel
import no.nav.tiltakspenger.libs.httpklient.infra.transport.FakeHttpTransport
import org.junit.jupiter.api.Test
import java.net.URI

internal class HttpKlientGetTest {
    @Test
    fun `uri-scheme er case-insensitivt (RFC 3986) og store bokstaver godtas`() = runTest {
        // RFC 3986 §3.1: scheme er case-insensitivt.
        // JDK-klienten lowercaser scheme selv, så HTTP:// skal fungere som http://.
        val transport = FakeHttpTransport()
        transport.leggIKøJson("""{"status":"ok","antall":1}""")
        val klient = fakeHttpKlient(transport)

        @Suppress("HttpUrlsUsage")
        val uri = URI.create("HTTP://store-scheme.test/store-scheme")
        klient.getJson<TestResponseDto>(uri).getOrFail().body shouldBe TestResponseDto(status = "ok", antall = 1)
    }

    @Test
    fun `getJson sender GET med konsument-headere og deserialiserer response-dto`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøJson("""{"status":"ok","antall":1}""")
        val klient = fakeHttpKlient(transport)
        val uri = URI.create("http://bruker.test/bruker")

        val response = klient.getJson<TestResponseDto>(
            uri = uri,
            headere = listOf(Header("X-Trace-Id", "trace-1")),
        ).getOrFail()

        response.statusCode shouldBe 200
        response.body shouldBe TestResponseDto(status = "ok", antall = 1)
        response.metadata.requestHeaders["Accept"] shouldBe listOf("application/json")
        response.metadata.requestHeaders["X-Trace-Id"] shouldBe listOf("trace-1")
        response.metadata.statusCode shouldBe 200
        response.metadata.rawResponseString shouldBe """{"status":"ok","antall":1}"""
        response.metadata.rawRequestString shouldBe """GET $uri
        |X-Trace-Id: trace-1
        |Accept: application/json
        """.trimMargin()
        val call = transport.mottatteKall.single()
        call.metode shouldBe "GET"
        call.uri shouldBe uri
        call.request.headers().firstValue("Accept").orElse(null) shouldBe "application/json"
        call.request.headers().firstValue("X-Trace-Id").orElse(null) shouldBe "trace-1"
    }

    @Test
    fun `putJsonUtenSvar og patchJsonUtenSvar sender riktig http-metode`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøTomRespons()
        transport.leggIKøTomRespons()
        val klient = fakeHttpKlient(transport)
        val putUri = URI.create("http://method.test/put")
        val patchUri = URI.create("http://method.test/patch")

        klient.putJsonUtenSvar(putUri, TestRequestDto(id = "1", antall = 1)).getOrFail().statusCode shouldBe 204
        klient.patchJsonUtenSvar(patchUri, TestRequestDto(id = "2", antall = 2)).getOrFail().statusCode shouldBe 204

        val (putCall, patchCall) = transport.mottatteKall
        putCall.metode shouldBe "PUT"
        putCall.uri shouldBe putUri
        putCall.request.headers().firstValue("Content-Type").orElse(null) shouldBe "application/json"
        putCall.bodyTekst shouldBe """{"id":"1","antall":1}"""
        patchCall.metode shouldBe "PATCH"
        patchCall.uri shouldBe patchUri
        patchCall.request.headers().firstValue("Content-Type").orElse(null) shouldBe "application/json"
        patchCall.bodyTekst shouldBe """{"id":"2","antall":2}"""
    }

    @Test
    fun `godta med Eksakt aksepterer en ikke-2xx-status som suksess`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøJson("""{"status":"accepted","antall":0}""", statusCode = 202)
        val klient = fakeHttpKlient(transport)

        val response = klient.getJson<TestResponseDto>(URI.create("http://accepted.test/accepted"), godta = Statusregel.Eksakt(202)).getOrFail()

        response.statusCode shouldBe 202
        response.body shouldBe TestResponseDto(status = "accepted", antall = 0)
    }

    @Test
    fun `getJsonEllerNull gir null-body for status uten body (304)`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøStatus(304)
        val klient = fakeHttpKlient(transport)

        val response = klient.getJsonEllerNull<TestResponseDto>(
            uri = URI.create("http://not-modified.test/not-modified"),
            nullVed = Nullregel.VedStatus(304),
        ).getOrFail()

        response.statusCode shouldBe 304
        response.body shouldBe null
    }

    @Test
    fun `kan deserialisere generiske response-typer som List Set og Map`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøJson("""[{"status":"ok","antall":1},{"status":"feil","antall":2}]""")
        transport.leggIKøJson("""[{"status":"ok","antall":1},{"status":"feil","antall":2}]""")
        transport.leggIKøJson("""{"a":{"status":"ok","antall":1},"b":{"status":"feil","antall":2}}""")
        val klient = fakeHttpKlient(transport)

        val list = klient.getJson<List<TestResponseDto>>(URI.create("http://generics.test/list")).getOrFail()
        list.body shouldBe listOf(
            TestResponseDto(status = "ok", antall = 1),
            TestResponseDto(status = "feil", antall = 2),
        )
        // Tving en faktisk feltbruk — hvis Jackson returnerte List<LinkedHashMap> ville denne kaste.
        list.body.first().status shouldBe "ok"

        val set = klient.getJson<Set<TestResponseDto>>(URI.create("http://generics.test/set")).getOrFail()
        set.body shouldBe setOf(
            TestResponseDto(status = "ok", antall = 1),
            TestResponseDto(status = "feil", antall = 2),
        )

        val map = klient.getJson<Map<String, TestResponseDto>>(URI.create("http://generics.test/map")).getOrFail()
        map.body shouldBe mapOf(
            "a" to TestResponseDto(status = "ok", antall = 1),
            "b" to TestResponseDto(status = "feil", antall = 2),
        )
        map.body.getValue("a").antall shouldBe 1
        transport.mottatteKall.map { it.metode } shouldBe listOf("GET", "GET", "GET")
    }

    @Test
    fun `stor respons-body leses komplett som bytes`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøBytes(ByteArray(1_000_000) { 'x'.code.toByte() }, contentType = "application/pdf")
        val klient = fakeHttpKlient(transport)

        val response = klient.getPdf(URI.create("http://large.test/stor")).getOrFail()

        response.body.size shouldBe 1_000_000
    }
}
