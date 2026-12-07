package no.nav.tiltakspenger.libs.httpklient.infra

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import no.nav.tiltakspenger.libs.common.FnrGenerator
import no.nav.tiltakspenger.libs.httpklient.Timeoutfase
import no.nav.tiltakspenger.libs.httpklient.infra.kall.Header
import no.nav.tiltakspenger.libs.httpklient.infra.kall.HttpMethod
import no.nav.tiltakspenger.libs.httpklient.infra.kall.NavHeadere
import no.nav.tiltakspenger.libs.httpklient.infra.kall.Statusregel
import no.nav.tiltakspenger.libs.httpklient.infra.retry.AttemptOutcome
import org.junit.jupiter.api.Test
import java.net.URI

/**
 * Infrastrukturens motstykke til domenets `MaskeringTest`: typene som bærer request-innhold eller throwables skal ikke lekke personopplysninger gjennom `toString()`.
 */
internal class MaskeringTest {
    private val fnr = FnrGenerator().generer().verdi

    @Test
    fun `Header maskerer verdien også når den ikke er merket sensitiv`() {
        listOf(NavHeadere.ident(fnr), Header("X-Egen", fnr)).forEach {
            it.toString() shouldNotContain fnr
            it.toString() shouldContain "navn=${it.navn}"
        }
    }

    @Test
    fun `Body-variantene viser aldri innholdet`() {
        data class Dto(val fnr: String)

        listOf(
            HttpKlientRequest.Body.Json(Dto(fnr)),
            HttpKlientRequest.Body.FerdigJson("""{"fnr":"$fnr"}"""),
            HttpKlientRequest.Body.Tekst(fnr, sensitiv = false),
            HttpKlientRequest.Body.Form("fnr=$fnr"),
        ).forEach { it.toString() shouldNotContain fnr }
    }

    @Test
    fun `HttpKlientRequest viser hverken uri, headerverdier eller body`() {
        val tekst = HttpKlientRequest(
            method = HttpMethod.POST,
            uri = URI.create("https://pdl.test/person/$fnr"),
            headers = mapOf("ident" to listOf(fnr)),
            sensitiveHeaderNavn = setOf("ident"),
            body = HttpKlientRequest.Body.Tekst(fnr, sensitiv = true),
            authToken = null,
            godta = Statusregel.Alle2xx,
            responsFormat = ResponsFormat.IngenBody,
        ).toString()

        tekst shouldNotContain fnr
        tekst shouldContain "headers=[ident]"
    }

    @Test
    fun `AttemptOutcome viser bare klassenavnet på throwable`() {
        val feil = IllegalStateException("feil for $fnr")

        listOf(AttemptOutcome.Timeout(feil, Timeoutfase.Svar), AttemptOutcome.NetworkError(feil)).forEach {
            it.toString() shouldNotContain fnr
            it.toString() shouldContain "throwable=IllegalStateException"
        }
    }
}
