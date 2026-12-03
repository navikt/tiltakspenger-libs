package no.nav.tiltakspenger.libs.texas.client

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import no.nav.tiltakspenger.libs.common.AccessToken
import no.nav.tiltakspenger.libs.common.fixedClock
import no.nav.tiltakspenger.libs.common.personopplysning.Fnr
import no.nav.tiltakspenger.libs.texas.IdentityProvider
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Base64

class TexasClientFakeTest {
    private val enTimeEtterFixedClock = Instant.now(fixedClock).plusSeconds(3600)

    @Test
    fun `ukjent token gir inaktivt svar`() = runTest {
        TexasClientFake(fixedClock).introspectToken("ukjent", IdentityProvider.AZUREAD) shouldBe
            TexasIntrospectionResponse(
                active = false,
                error = "Tokenet er ikke lagt til i TexasClientFake",
                groups = null,
                roles = null,
            )
    }

    @Test
    fun `leggTilSaksbehandler gir grupper og claims`() = runTest {
        val texasClient = TexasClientFake(fixedClock)
        texasClient.leggTilSaksbehandler(
            token = "saksbehandler",
            navIdent = "Z99999",
            epost = "test@nav.no",
            grupper = listOf("gruppe-id"),
            klientnavn = "frontend",
            klientId = "frontend-id",
        )

        texasClient.introspectToken("saksbehandler", IdentityProvider.AZUREAD) shouldBe
            TexasIntrospectionResponse(
                active = true,
                error = null,
                groups = listOf("gruppe-id"),
                roles = null,
                other = mapOf(
                    "azp_name" to "frontend",
                    "azp" to "frontend-id",
                    "NAVident" to "Z99999",
                    "preferred_username" to "test@nav.no",
                ),
            )
    }

    @Test
    fun `systembruker gir roller og idtyp app`() = runTest {
        val texasClient = TexasClientFake(fixedClock)
        texasClient.leggTilSystembruker(
            token = "system",
            roller = listOf("rolle"),
            klientnavn = "konsument",
            klientId = "konsument-id",
        )

        texasClient.introspectToken("system", IdentityProvider.AZUREAD) shouldBe
            TexasIntrospectionResponse(
                active = true,
                error = null,
                groups = null,
                roles = listOf("rolle"),
                other = mapOf(
                    "azp_name" to "konsument",
                    "azp" to "konsument-id",
                    "idtyp" to "app",
                ),
            )
    }

    @Test
    fun `standardverdiene gir gyldige claims for saksbehandler og systembruker`() = runTest {
        val texasClient = TexasClientFake(fixedClock)
        texasClient.leggTilSaksbehandler("saksbehandler")
        texasClient.leggTilSystembruker("system")

        texasClient.introspectToken("saksbehandler", IdentityProvider.AZUREAD).other shouldBe mapOf(
            "azp_name" to "klientnavn",
            "azp" to "klientId",
            "NAVident" to "Z12345",
            "preferred_username" to "Sak.Behandler@nav.no",
        )
        texasClient.introspectToken("system", IdentityProvider.AZUREAD).roles shouldBe emptyList()
    }

    @Test
    fun `innbygger gir pid og acr for TokenX`() = runTest {
        val texasClient = TexasClientFake(fixedClock)
        texasClient.leggTilInnbygger(token = "innbygger", fnr = Fnr.fromString("12845678910"), acr = "idporten-loa-substantial")

        texasClient.introspectToken("innbygger", IdentityProvider.TOKENX) shouldBe
            TexasIntrospectionResponse(
                active = true,
                error = null,
                groups = null,
                roles = null,
                other = mapOf("pid" to "12845678910", "acr" to "idporten-loa-substantial"),
            )
    }

    @Test
    fun `token gir inaktivt svar for en annen identity provider enn den det er lagt til for`() = runTest {
        val texasClient = TexasClientFake(fixedClock)
        texasClient.leggTilInnbygger(token = "innbygger", fnr = Fnr.fromString("12845678910"))

        texasClient.introspectToken("innbygger", IdentityProvider.AZUREAD).active shouldBe false
    }

    @Test
    fun `leggTilToken gir svaret som er lagt til`() = runTest {
        val texasClient = TexasClientFake(fixedClock)
        val svar = TexasIntrospectionResponse(active = true, error = null, groups = null, roles = null, other = mapOf("claim" to 1))
        texasClient.leggTilToken("token", IdentityProvider.MASKINPORTEN, svar)

        texasClient.introspectToken("token", IdentityProvider.MASKINPORTEN) shouldBe svar
    }

    @Test
    fun `ukjentToken bestemmer svaret for tokens som ikke er lagt til`() = runTest {
        val texasClient = TexasClientFake(fixedClock) { token, identityProvider ->
            TexasIntrospectionResponse(active = true, error = null, groups = null, roles = null, other = mapOf("pid" to "$token-${identityProvider.value}"))
        }

        texasClient.introspectToken("abc", IdentityProvider.TOKENX).other shouldBe mapOf("pid" to "abc-tokenx")
    }

    @Test
    fun `systemtoken og vekslet token utløper om en time`() = runTest {
        val texasClient = TexasClientFake(fixedClock)

        texasClient.getSystemToken("cluster:namespace:app", IdentityProvider.AZUREAD) shouldBe
            AccessToken("systemtoken-for-cluster:namespace:app", enTimeEtterFixedClock)
        texasClient.exchangeToken("brukertoken", "cluster:namespace:app", IdentityProvider.TOKENX) shouldBe
            AccessToken("vekslet-token-for-cluster:namespace:app", enTimeEtterFixedClock)
    }

    @Test
    fun `introspeksjonssvarFraJwt speiler claims fra tokenet`() {
        val token = jwt("""{"pid":"12845678910","groups":["gruppe"],"roles":["rolle"],"idtyp":"app"}""")

        introspeksjonssvarFraJwt(token) shouldBe TexasIntrospectionResponse(
            active = true,
            error = null,
            groups = listOf("gruppe"),
            roles = listOf("rolle"),
            other = mapOf("pid" to "12845678910", "idtyp" to "app"),
        )
    }

    @Test
    fun `introspeksjonssvarFraJwt gir inaktivt svar når tokenet ikke er et JWT`() {
        introspeksjonssvarFraJwt("ikke-en-jwt") shouldBe inaktivtIntrospeksjonssvar("Tokenet er ikke et JWT")
        introspeksjonssvarFraJwt("a.ikke-base64-json.c") shouldBe inaktivtIntrospeksjonssvar("Tokenet er ikke et JWT")
    }

    private fun jwt(payload: String): String {
        val koder = Base64.getUrlEncoder().withoutPadding()
        return "${koder.encodeToString("""{"alg":"none"}""".toByteArray())}.${koder.encodeToString(payload.toByteArray())}.signatur"
    }
}
