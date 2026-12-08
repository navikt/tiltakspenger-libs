package no.nav.tiltakspenger.libs.httpklient.infra

import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.runBlocking
import no.nav.tiltakspenger.libs.common.getOrFail
import no.nav.tiltakspenger.libs.common.withWireMockServer
import no.nav.tiltakspenger.libs.httpklient.HttpKlientError
import no.nav.tiltakspenger.libs.httpklient.Timeoutfase
import no.nav.tiltakspenger.libs.httpklient.infra.transport.FakeHttpTransport
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Isolated
import java.net.URI
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpTimeoutException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/**
 * Verifiserer at både connect-timeout og request-timeout fungerer korrekt — både når kallet holder seg innenfor timeouten og når det overskrider den.
 * Timeout er klient-config i v2 (ingen per-kall-overstyring); et endepunkt med avvikende behov får en egen klientinstans.
 *
 * Vi bruker `runBlocking` (ikke `runTest`) fordi vi måler reell veggklokketid: timeouten håndheves av `java.net.http.HttpClient` i ekte tid, og `runTest` ville hoppet over `delay`-basert venting.
 *
 * Regresjonsvern: en kjent bug i ktor 3.5.0 gjorde at hvert kall ventet hele timeouten før det returnerte — også når serveren svarte umiddelbart.
 * Vi vil aldri se den oppførselen her, så de positive testene sjekker eksplisitt at responsen kommer tilbake i *god tid før* timeouten utløper.
 */
// Isolert fra alle andre tester: testen måler reell veggklokketid mot WireMock og blir ustabil under parallell CPU-last.
@Isolated
internal class HttpKlientTimeoutTest {

    @Test
    fun `rask respons innenfor timeout returnerer raskt og venter ikke til timeout utløper`() {
        runBlocking {
            withWireMockServer { wiremock ->
                wiremock.stubFor(get(urlEqualTo("/rask")).willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/pdf").withBody("rask")))
                testHttpKlient(timeout = 5.seconds).use { klient ->
                    val uri = URI.create("${wiremock.baseUrl()}/rask")

                    // Varm opp JVM/HttpClient/wiremock slik at målingen ikke fanger cold-start-kostnad.
                    klient.getPdf(uri).getOrFail()

                    val (result, elapsed) = measureTimedValue {
                        klient.getPdf(uri)
                    }

                    result.getOrFail().body.toString(Charsets.UTF_8) shouldBe "rask"
                    // Skal komme tilbake langt raskere enn timeouten.
                    // Hvis kallet ventet hele timeouten (slik ktor 3.5.0-bugen gjorde), ville dette vært ~5s.
                    elapsed shouldBeLessThan 1.seconds
                }
            }
        }
    }

    @Test
    fun `respons som overskrider request-timeout gir Timeout uten å vente på serveren`() {
        runBlocking {
            withWireMockServer { wiremock ->
                wiremock.stubFor(
                    get(urlEqualTo("/treg")).willReturn(aResponse().withStatus(200).withFixedDelay(3_000).withBody("treg")),
                )
                testHttpKlient(timeout = 100.milliseconds).use { klient ->
                    val uri = URI.create("${wiremock.baseUrl()}/treg")

                    val (result, elapsed) = measureTimedValue {
                        klient.getPdf(uri)
                    }

                    result.swap().getOrNull()!!.shouldBeInstanceOf<HttpKlientError.Timeout>()
                    // Timeouten skal fyre rundt 100ms, ikke vente på serverens 3s-delay.
                    elapsed shouldBeLessThan 1.seconds
                }
            }
        }
    }

    @Test
    fun `tilkobling innenfor connect-timeout lykkes`() {
        runBlocking {
            withWireMockServer { wiremock ->
                wiremock.stubFor(get(urlEqualTo("/connect-ok")).willReturn(aResponse().withStatus(200).withBody("ok")))
                // Eksplisitt kort connect-timeout: en localhost-tilkobling skal lykkes godt innenfor.
                testHttpKlient(connectTimeout = 1.seconds, timeout = 2.seconds).use { klient ->

                    klient.getPdf(URI.create("${wiremock.baseUrl()}/connect-ok")).getOrFail().statusCode shouldBe 200
                }
            }
        }
    }

    @Test
    fun `tilkobling som henger begrenses av connect-timeout, ikke av request-timeout`() {
        runBlocking {
            // 192.0.2.1 er TEST-NET-1 (RFC 5737), reservert for dokumentasjon og rutes normalt ikke.
            // Et tilkoblingsforsøk dit henger til connect-timeouten fyrer (eventuelt feiler raskt med en nettverksfeil på enkelte oppsett).
            // Poenget: connect-fasen begrenses av den korte connect-timeouten og henger IKKE til den langt romsligere request-timeouten.
            val connectTimeout = 300.milliseconds
            val requestTimeout = 30.seconds
            testHttpKlient(connectTimeout = connectTimeout, timeout = requestTimeout).use { klient ->

                val (result, elapsed) = measureTimedValue {
                    klient.getPdf(URI.create("http://192.0.2.1/henger"))
                }

                result.isLeft() shouldBe true
                // Connect-fasen feiler uten en fullstendig respons: enten connect-timeout (Timeout) eller en rask nettverksfeil (NetworkError), avhengig av oppsett.
                // Begge er IngenRespons; poenget er at vi aldri får en respons og ikke henger til request-timeouten.
                result.swap().getOrNull()!!.shouldBeInstanceOf<HttpKlientError.IngenRespons>()
                // Skal feile lenge før request-timeouten på 30s — bundet av connect-timeouten.
                elapsed shouldBeLessThan 10.seconds
            }
        }
    }

    /**
     * Pinner klassifiseringen av de to timeout-typene deterministisk, uten å være avhengig av hvordan nettverket oppfører seg.
     * Testen over kan gi enten `Timeout` eller `NetworkError` avhengig av oppsett, så den kan ikke bære dekningen av oppkoblings-grenen alene.
     *
     * Rekkefølgen i klassifiseringen er det som testes: `HttpConnectTimeoutException` arver `HttpTimeoutException`, så en `when` med feil rekkefølge ville stemplet alt som [Timeoutfase.Svar].
     */
    @Test
    fun `connect-timeout og request-timeout klassifiseres til hver sin fase`() = runBlocking {
        val transport = FakeHttpTransport()
        transport.leggIKøException(HttpConnectTimeoutException("HTTP connect timed out"))
        transport.leggIKøException(HttpTimeoutException("request timed out"))
        val klient = fakeHttpKlient(transport)

        klient.getPdf(URI.create("http://test/en")).swap().getOrNull()!!
            .shouldBeInstanceOf<HttpKlientError.Timeout>().fase shouldBe Timeoutfase.Oppkobling

        klient.getPdf(URI.create("http://test/to")).swap().getOrNull()!!
            .shouldBeInstanceOf<HttpKlientError.Timeout>().fase shouldBe Timeoutfase.Svar
    }

    /** Grensa som brøt står i beskrivelsen, slik at logglinja ikke må leses sammen med konfigurasjonen for å gi mening. */
    @Test
    fun `timeout-beskrivelsen navngir grensa som brøt`() = runBlocking {
        val transport = FakeHttpTransport()
        transport.leggIKøException(HttpTimeoutException("request timed out"))
        val klient = fakeHttpKlient(transport)

        klient.getPdf(URI.create("http://test/en")).swap().getOrNull()!!
            .beskrivelse shouldBe "Timeout (svar, grense 10s)"
    }
}
