package no.nav.tiltakspenger.libs.httpklient.infra

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import no.nav.tiltakspenger.libs.common.FnrGenerator
import no.nav.tiltakspenger.libs.common.getOrFail
import no.nav.tiltakspenger.libs.httpklient.infra.kall.Header
import no.nav.tiltakspenger.libs.httpklient.infra.kall.SerialisertJson
import no.nav.tiltakspenger.libs.httpklient.infra.transport.FakeHttpTransport
import no.nav.tiltakspenger.libs.httpklient.infra.transport.TransportRespons
import no.nav.tiltakspenger.libs.httpklient.requestHeader
import org.junit.jupiter.api.Test
import java.net.URI

internal class HttpKlientPostTest {
    private data class LagretDto(val lagret: Boolean)

    @Test
    fun `postJson med SerialisertJson sender verbatim og deserialiserer responsen`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøJson("""{"lagret":true}""")
        val klient = fakeHttpKlient(transport)
        val uri = URI.create("http://post.test/echo")

        val response = klient.postJson<LagretDto>(
            uri = uri,
            body = SerialisertJson("""{"navn":"test"}"""),
            headere = listOf(Header("X-Test", "1")),
        ).getOrFail()

        response.body shouldBe LagretDto(lagret = true)
        response.metadata.rawRequestString shouldBe """POST $uri
        |X-Test: 1
        |Content-Type: application/json
        |Accept: application/json
        |
        |{"navn":"test"}
        """.trimMargin()
        response.metadata.rawResponseString shouldBe """{"lagret":true}"""
        val call = transport.mottatteKall.single()
        call.metode shouldBe "POST"
        call.uri shouldBe uri
        call.request.headers().firstValue("Accept").orElse(null) shouldBe "application/json"
        call.request.headers().firstValue("Content-Type").orElse(null) shouldBe "application/json"
        call.request.headers().firstValue("X-Test").orElse(null) shouldBe "1"
        call.bodyTekst shouldBe """{"navn":"test"}"""
    }

    @Test
    fun `postJson serialiserer request-dto og deserialiserer response-dto`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKø(
            TransportRespons(
                statusCode = 201,
                headere = mapOf("Content-Type" to listOf("application/json"), "X-Response" to listOf("ja")),
                body = """{"status":"opprettet","antall":4}""".toByteArray(),
            ),
        )
        val klient = fakeHttpKlient(transport)
        val uri = URI.create("http://post.test/dto-til-dto")

        val response = klient.postJson<TestResponseDto>(
            uri = uri,
            body = TestRequestDto(id = "abc", antall = 4),
        ).getOrFail()

        response.statusCode shouldBe 201
        response.body shouldBe TestResponseDto(status = "opprettet", antall = 4)
        response.metadata.responseHeaders["X-Response"] shouldBe listOf("ja")
        response.metadata.requestHeaders["Accept"] shouldBe listOf("application/json")
        response.metadata.requestHeaders["Content-Type"] shouldBe listOf("application/json")
        val call = transport.mottatteKall.single()
        call.metode shouldBe "POST"
        call.uri shouldBe uri
        call.request.headers().firstValue("Accept").orElse(null) shouldBe "application/json"
        call.request.headers().firstValue("Content-Type").orElse(null) shouldBe "application/json"
        call.bodyTekst shouldBe """{"id":"abc","antall":4}"""
    }

    @Test
    fun `postJsonUtenSvar sender DTO som JSON og ignorerer respons-bodyen typemessig`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøStatus(200, "ignorert tekst", contentType = "text/plain")
        val klient = fakeHttpKlient(transport)
        val uri = URI.create("http://post.test/p")

        val response = klient.postJsonUtenSvar(uri, TestRequestDto(id = "abc", antall = 1)).getOrFail()

        response.body shouldBe Unit
        // Bodyen fanges fortsatt lesbart i metadata selv om den ignoreres typemessig.
        response.rawResponseString shouldBe "ignorert tekst"
        val call = transport.mottatteKall.single()
        call.metode shouldBe "POST"
        call.uri shouldBe uri
        call.request.headers().firstValue("Content-Type").orElse(null) shouldBe "application/json"
        call.request.headers().firstValue("Accept").orElse(null) shouldBe null
        call.bodyTekst shouldBe """{"id":"abc","antall":1}"""
    }

    @Test
    fun `postJsonUtenSvar setter ikke Accept-header`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøTomRespons()
        val klient = fakeHttpKlient(transport)
        val uri = URI.create("http://post.test/uten-accept")

        klient.postJsonUtenSvar(uri, TestRequestDto(id = "a", antall = 1)).getOrFail()

        val call = transport.mottatteKall.single()
        call.metode shouldBe "POST"
        call.uri shouldBe uri
        call.request.headers().firstValue("Accept").orElse(null) shouldBe null
        call.request.headers().firstValue("Content-Type").orElse(null) shouldBe "application/json"
        call.bodyTekst shouldBe """{"id":"a","antall":1}"""
    }

    @Test
    fun `postJson med SerialisertJson og kun defaults deserialiserer responsen`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøJson("""{"lagret":true}""")
        val klient = fakeHttpKlient(transport)
        val uri = URI.create("http://post.test/defaults-verbatim")

        klient.postJson<LagretDto>(uri, SerialisertJson("""{"a":1}""")).getOrFail()
            .body shouldBe LagretDto(lagret = true)
        val call = transport.mottatteKall.single()
        call.metode shouldBe "POST"
        call.uri shouldBe uri
        call.request.headers().firstValue("Accept").orElse(null) shouldBe "application/json"
        call.request.headers().firstValue("Content-Type").orElse(null) shouldBe "application/json"
        call.bodyTekst shouldBe """{"a":1}"""
    }

    @Test
    fun `postJson med SerialisertJson dobbel-serialiserer ikke`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøTomRespons()
        val klient = fakeHttpKlient(transport)
        val uri = URI.create("http://post.test/verbatim")

        klient.postJsonUtenSvar(uri, SerialisertJson("""{"navn":"verbatim"}""")).getOrFail()

        // Hadde strengen blitt serialisert på nytt ville bodyen vært en JSON-string-literal ("{\"navn\":...}"), som ikke matcher dette JSON-objektet.
        val call = transport.mottatteKall.single()
        call.metode shouldBe "POST"
        call.uri shouldBe uri
        call.request.headers().firstValue("Content-Type").orElse(null) shouldBe "application/json"
        call.bodyTekst shouldBe """{"navn":"verbatim"}"""
    }

    @Test
    fun `postTekst sender raa tekst med text-plain og deserialiserer json-respons`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøJson("""{"status":"ok","antall":1}""")
        val klient = fakeHttpKlient(transport)
        val uri = URI.create("http://post.test/raw")

        val response = klient.postTekst<TestResponseDto>(uri, tekst = "hei").getOrFail()

        response.body shouldBe TestResponseDto(status = "ok", antall = 1)
        response.metadata.requestHeader("Content-Type") shouldBe "text/plain; charset=utf-8"
        val call = transport.mottatteKall.single()
        call.metode shouldBe "POST"
        call.uri shouldBe uri
        call.request.headers().firstValue("Content-Type").orElse(null) shouldBe "text/plain; charset=utf-8"
        call.request.headers().firstValue("Accept").orElse(null) shouldBe "application/json"
        call.bodyTekst shouldBe "hei"
    }

    @Test
    fun `postTekst med Unit ignorerer respons-bodyen og setter ikke Accept`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøTomRespons()
        val klient = fakeHttpKlient(transport)
        val fnr = FnrGenerator().generer().verdi
        val uri = URI.create("http://post.test/tekst-unit")

        val response = klient.postTekst<Unit>(uri, tekst = fnr).getOrFail()

        response.statusCode shouldBe 204
        val call = transport.mottatteKall.single()
        call.metode shouldBe "POST"
        call.uri shouldBe uri
        call.request.headers().firstValue("Accept").orElse(null) shouldBe null
        call.bodyTekst shouldBe fnr
    }

    @Test
    fun `postForm url-koder felter og setter content-type`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøTomRespons()
        val klient = fakeHttpKlient(transport)
        val uri = URI.create("http://post.test/token")

        klient.postForm<Unit>(
            uri = uri,
            felter = listOf("grant_type" to "client_credentials", "scope" to "api://app x"),
        ).getOrFail()

        val call = transport.mottatteKall.single()
        call.metode shouldBe "POST"
        call.uri shouldBe uri
        call.request.headers().firstValue("Content-Type").orElse(null) shouldBe "application/x-www-form-urlencoded"
        call.bodyTekst shouldBe "grant_type=client_credentials&scope=api%3A%2F%2Fapp+x"
    }

    @Test
    fun `postForm bevarer gjentatte nøkler`() = runTest {
        // For application/x-www-form-urlencoded er gjentatte felter gyldige (f.eks. scope=a&scope=b), så liste-formen må ikke kollapse duplikater.
        val transport = FakeHttpTransport()
        transport.leggIKøTomRespons()
        val klient = fakeHttpKlient(transport)
        val uri = URI.create("http://post.test/scopes")

        klient.postForm<Unit>(
            uri = uri,
            felter = listOf("scope" to "a", "scope" to "b", "grant_type" to "client_credentials"),
        ).getOrFail()

        val call = transport.mottatteKall.single()
        call.metode shouldBe "POST"
        call.uri shouldBe uri
        call.request.headers().firstValue("Content-Type").orElse(null) shouldBe "application/x-www-form-urlencoded"
        call.bodyTekst shouldBe "scope=a&scope=b&grant_type=client_credentials"
    }

    @Test
    fun `postForm deserialiserer json-respons`() = runTest {
        val transport = FakeHttpTransport()
        transport.leggIKøJson("""{"status":"token","antall":1}""")
        val klient = fakeHttpKlient(transport)
        val uri = URI.create("http://post.test/token-json")

        val response = klient.postForm<TestResponseDto>(
            uri = uri,
            felter = listOf("grant_type" to "client_credentials"),
        ).getOrFail()

        response.body shouldBe TestResponseDto(status = "token", antall = 1)
        val call = transport.mottatteKall.single()
        call.metode shouldBe "POST"
        call.uri shouldBe uri
        call.request.headers().firstValue("Content-Type").orElse(null) shouldBe "application/x-www-form-urlencoded"
        call.request.headers().firstValue("Accept").orElse(null) shouldBe "application/json"
        call.bodyTekst shouldBe "grant_type=client_credentials"
    }
}
