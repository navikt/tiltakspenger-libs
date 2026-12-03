package no.nav.tiltakspenger.libs.texas.client

import no.nav.tiltakspenger.libs.common.AccessToken
import no.nav.tiltakspenger.libs.common.personopplysning.Fnr
import no.nav.tiltakspenger.libs.json.deserialize
import no.nav.tiltakspenger.libs.texas.IdentityProvider
import java.time.Clock
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Fake av [TexasClient] for tester og lokal kjøring.
 *
 * Et token gir et aktivt svar bare for identity provideren det er lagt til for.
 * Andre tokens får svaret fra [ukjentToken], som standard et inaktivt svar.
 * Sett [ukjentToken] til [introspeksjonssvarFraJwt] for å speile claims fra et JWT, eller til en funksjon som godtar alle tokens ved lokal kjøring.
 * Appen gjør selv om egne typer, som saksbehandler, roller og systembruker, til claims.
 */
open class TexasClientFake(
    private val clock: Clock,
    private val ukjentToken: (token: String, identityProvider: IdentityProvider) -> TexasIntrospectionResponse = { _, _ -> inaktivtIntrospeksjonssvar() },
) : TexasClient {
    private val tokens = ConcurrentHashMap<Pair<String, IdentityProvider>, TexasIntrospectionResponse>()

    fun leggTilToken(token: String, identityProvider: IdentityProvider, svar: TexasIntrospectionResponse) {
        tokens[token to identityProvider] = svar
    }

    /** Claimene [no.nav.tiltakspenger.libs.texas.TexasPrincipalInternal] trenger for en saksbehandler i Azure AD. */
    fun leggTilSaksbehandler(
        token: String,
        navIdent: String = "Z12345",
        epost: String = "Sak.Behandler@nav.no",
        grupper: List<String> = emptyList(),
        klientnavn: String = "klientnavn",
        klientId: String = "klientId",
    ) {
        leggTilToken(
            token = token,
            identityProvider = IdentityProvider.AZUREAD,
            svar = aktivtSvar(
                groups = grupper,
                other = mapOf("azp_name" to klientnavn, "azp" to klientId, "NAVident" to navIdent, "preferred_username" to epost),
            ),
        )
    }

    /** Claimene [no.nav.tiltakspenger.libs.texas.TexasPrincipalInternal] trenger for en systembruker i Azure AD. */
    fun leggTilSystembruker(
        token: String,
        roller: List<String> = emptyList(),
        klientnavn: String = "klientnavn",
        klientId: String = "klientId",
    ) {
        leggTilToken(
            token = token,
            identityProvider = IdentityProvider.AZUREAD,
            svar = aktivtSvar(roles = roller, other = mapOf("azp_name" to klientnavn, "azp" to klientId, "idtyp" to "app")),
        )
    }

    /** Claimene [no.nav.tiltakspenger.libs.texas.TexasAuthenticationProvider] leser for en innbygger. */
    fun leggTilInnbygger(
        token: String,
        fnr: Fnr,
        acr: String = "idporten-loa-high",
        identityProvider: IdentityProvider = IdentityProvider.TOKENX,
    ) {
        leggTilToken(token = token, identityProvider = identityProvider, svar = aktivtSvar(other = mapOf("pid" to fnr.verdi, "acr" to acr)))
    }

    override suspend fun introspectToken(token: String, identityProvider: IdentityProvider): TexasIntrospectionResponse =
        tokens[token to identityProvider] ?: ukjentToken(token, identityProvider)

    override suspend fun getSystemToken(audienceTarget: String, identityProvider: IdentityProvider, skipCache: Boolean): AccessToken =
        AccessToken("systemtoken-for-$audienceTarget", Instant.now(clock).plusSeconds(3600))

    override suspend fun exchangeToken(
        userToken: String,
        audienceTarget: String,
        identityProvider: IdentityProvider,
        skipCache: Boolean,
    ): AccessToken = AccessToken("vekslet-token-for-$audienceTarget", Instant.now(clock).plusSeconds(3600))
}

fun inaktivtIntrospeksjonssvar(error: String = "Tokenet er ikke lagt til i TexasClientFake"): TexasIntrospectionResponse =
    TexasIntrospectionResponse(active = false, error = error, groups = null, roles = null)

/**
 * Leser claimene i et JWT uten å sjekke signaturen, og gir dem tilbake slik Texas ville gjort.
 * Et token som ikke kan leses som et JWT, gir et inaktivt svar.
 */
fun introspeksjonssvarFraJwt(token: String): TexasIntrospectionResponse {
    val claims = try {
        deserialize<Map<String, Any?>>(String(Base64.getUrlDecoder().decode(token.split(".")[1])), enforceBanlist = false)
    } catch (_: Exception) {
        return inaktivtIntrospeksjonssvar("Tokenet er ikke et JWT")
    }
    @Suppress("UNCHECKED_CAST")
    return aktivtSvar(
        groups = claims["groups"] as List<String>?,
        roles = claims["roles"] as List<String>?,
        other = claims - "groups" - "roles",
    )
}

private fun aktivtSvar(
    groups: List<String>? = null,
    roles: List<String>? = null,
    other: Map<String, Any?>,
) = TexasIntrospectionResponse(active = true, error = null, groups = groups, roles = roles, other = other)
