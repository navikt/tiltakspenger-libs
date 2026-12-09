package no.nav.tiltakspenger.libs.texas

import arrow.core.Either
import arrow.core.getOrElse
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.http.HttpStatusCode
import io.ktor.http.auth.AuthScheme
import io.ktor.http.auth.HttpAuthHeader
import io.ktor.server.auth.AuthenticationContext
import io.ktor.server.auth.AuthenticationFailedCause
import io.ktor.server.auth.AuthenticationProvider
import io.ktor.server.auth.parseAuthorizationHeader
import io.ktor.server.response.respond
import no.nav.tiltakspenger.libs.common.personopplysning.Fnr
import no.nav.tiltakspenger.libs.texas.client.TexasClient

val tillatteInnloggingsnivaer = listOf("idporten-loa-high", "Level4")
val log = KotlinLogging.logger("TexasAuth")

class TexasAuthenticationProvider(
    config: Config,
) : AuthenticationProvider(config) {
    class Config(
        name: String?,
        val identityProvider: IdentityProvider,
        val texasClient: TexasClient,
        val requireIdportenLevelHigh: Boolean = true,
    ) : AuthenticationProvider.Config(name)

    private val texasClient = config.texasClient
    private val identityProvider = config.identityProvider
    private val requireIdportenLevelHigh = config.requireIdportenLevelHigh

    override suspend fun onAuthenticate(context: AuthenticationContext) {
        val applicationCall = context.call
        val token =
            (applicationCall.request.parseAuthorizationHeader() as? HttpAuthHeader.Single)
                ?.takeIf { header -> header.authScheme.lowercase() == AuthScheme.Bearer.lowercase() }
                ?.blob

        if (token == null) {
            log.warn { "unauthenticated: no Bearer token found in Authorization header" }
            context.loginChallenge(AuthenticationFailedCause.NoCredentials)
            return
        }

        val introspectResponse =
            Either.catch {
                texasClient.introspectToken(token, identityProvider)
            }.getOrElse { e ->
                log.error { "unauthenticated: introspect request failed: ${e.message}" }
                context.loginChallenge(AuthenticationFailedCause.Error(e.message ?: "introspect request failed"))
                return
            }

        if (!introspectResponse.active) {
            log.warn { "unauthenticated: ${introspectResponse.error}" }
            context.loginChallenge(AuthenticationFailedCause.InvalidCredentials)
            return
        }

        val tokenClaims = introspectResponse.other
        val tilganger = if (isSystembruker(tokenClaims)) {
            introspectResponse.roles
        } else {
            introspectResponse.groups
        } ?: emptyList()

        val principal = when (identityProvider) {
            IdentityProvider.TOKENX -> context.getPrincipalForUser(tokenClaims, token) ?: return

            IdentityProvider.AZUREAD -> getPrincipalForInternalUser(tokenClaims, token, tilganger)

            // Uten return ville challengen blitt overstyrt av principalen under, og kallet sluppet gjennom med 200.
            IdentityProvider.MASKINPORTEN, IdentityProvider.IDPORTEN -> {
                context.loginChallenge(AuthenticationFailedCause.Error("Not implemented"))
                return
            }
        }
        context.principal(
            principal,
        )
    }

    private suspend fun AuthenticationContext.getPrincipalForUser(
        tokenClaims: Map<String, Any?>,
        token: String,
    ): TexasPrincipalExternalUser? {
        val level = tokenClaims["acr"]?.toString()
        if (requireIdportenLevelHigh && (level == null || level !in tillatteInnloggingsnivaer)) {
            log.warn { "unauthenticated: må ha innloggingsnivå 4" }
            call.respond(HttpStatusCode.Unauthorized)
            return null
        }
        val fnrString = tokenClaims["pid"]?.toString()
        if (fnrString == null) {
            log.warn { "Fant ikke fnr i pid-claim" }
            call.respond(HttpStatusCode.InternalServerError)
            return null
        }
        val fnr = Fnr.fromString(fnrString)
        return TexasPrincipalExternalUser(
            claims = tokenClaims,
            token = token,
            fnr = fnr,
        )
    }

    private fun getPrincipalForInternalUser(
        tokenClaims: Map<String, Any?>,
        token: String,
        tilganger: List<String>,
    ): TexasPrincipalInternal {
        return TexasPrincipalInternal(
            claims = tokenClaims,
            token = token,
            tilganger = tilganger,
        )
    }

    private fun AuthenticationContext.loginChallenge(cause: AuthenticationFailedCause) {
        challenge("Texas", cause) { authenticationProcedureChallenge, call ->
            call.respond(HttpStatusCode.Unauthorized)
            authenticationProcedureChallenge.complete()
        }
    }
}

fun isSystembruker(claims: Map<String, Any?>) = claims["idtyp"]?.toString() == "app"
