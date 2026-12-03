package no.nav.tiltakspenger.libs.texas

import arrow.core.Either
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.principal
import no.nav.tiltakspenger.libs.common.GenerellSystembruker
import no.nav.tiltakspenger.libs.common.GenerellSystembrukerrolle
import no.nav.tiltakspenger.libs.common.GenerellSystembrukerroller
import no.nav.tiltakspenger.libs.common.Saksbehandler
import no.nav.tiltakspenger.libs.common.personopplysning.Fnr
import no.nav.tiltakspenger.libs.ktor.common.ErrorJson
import no.nav.tiltakspenger.libs.ktor.common.respond403Forbidden
import no.nav.tiltakspenger.libs.ktor.common.respond500InternalServerError
import no.nav.tiltakspenger.libs.ktor.common.respondError

fun ApplicationCall.fnr(): Fnr {
    val principal = principal<TexasPrincipalExternalUser>() ?: throw IllegalStateException("Mangler principal")
    return principal.fnr
}

/**
 * Returnerer saksbehandleren bak kallet, eller svarer selv med avvisningen fra [saksbehandlerEllerAvvisning] og returnerer `null`.
 */
suspend fun ApplicationCall.saksbehandler(
    autoriserteBrukerroller: List<AdRolle>,
): Saksbehandler? {
    return saksbehandlerEllerAvvisning(autoriserteBrukerroller).fold(
        ifLeft = { (status, errorJson) ->
            this.respondError(status, errorJson)
            null
        },
        ifRight = { it },
    )
}

/**
 * Returnerer saksbehandleren bak kallet, eller statusen og feilmeldingen kallet skal avvises med.
 * Svarer ikke selv, slik at ruten kan avgjøre hva som skjer ved avvisning.
 */
fun ApplicationCall.saksbehandlerEllerAvvisning(
    autoriserteBrukerroller: List<AdRolle>,
): Either<Pair<HttpStatusCode, ErrorJson>, Saksbehandler> {
    val principal = principal<TexasPrincipalInternal>() ?: throw IllegalStateException("Mangler principal")
    return principal.toSaksbehandler(autoriserteBrukerroller).mapLeft { it.tilAvvisningForSaksbehandler() }
}

/**
 * Oversetter en mappingfeil fra [TexasPrincipalInternal.toSaksbehandler] til status og feilmelding.
 * Ikke saksbehandler/systembruker og ingen roller er allerede logget med klient og ident i [TexasPrincipalInternal], så de logges ikke her.
 * [InternalPrincipalMappingfeil.IkkeSystembruker] kan ikke oppstå i denne retningen, men when-et er uttømmende over sealed-interfacet slik at en ny variant blir en kompileringsfeil framfor en stille 500.
 */
internal fun InternalPrincipalMappingfeil.tilAvvisningForSaksbehandler(): Pair<HttpStatusCode, ErrorJson> {
    return when (this) {
        is InternalPrincipalMappingfeil.IkkeSaksbehandler -> {
            HttpStatusCode.Forbidden to ErrorJson(
                melding = "Brukeren er ikke en saksbehandler",
                kode = "ikke_saksbehandler",
            )
        }

        is InternalPrincipalMappingfeil.IngenRoller -> {
            HttpStatusCode.Forbidden to ErrorJson(
                melding = "Saksbehandler må ha minst en autorisert rolle for å aksessere denne ressursen",
                kode = "mangler_rolle",
            )
        }

        is InternalPrincipalMappingfeil.ManglerClaim -> {
            log.warn { "Tokenet mangler claim: $claim" }
            HttpStatusCode.Forbidden to ErrorJson(
                melding = "Tokenet mangler claim: $claim",
                kode = "ugyldig_token",
            )
        }

        is InternalPrincipalMappingfeil.IkkeSystembruker -> {
            log.warn { "Noe gikk galt ved mapping til saksbehandler" }
            HttpStatusCode.InternalServerError to ErrorJson(
                melding = "Noe gikk galt ved mapping til saksbehandler",
                kode = "ukjent_feil",
            )
        }
    }
}

suspend fun ApplicationCall.systembruker(
    systembrukerMapper: (klientId: String, klientnavn: String, roller: Set<String>) -> GenerellSystembruker<
        GenerellSystembrukerrolle,
        GenerellSystembrukerroller<GenerellSystembrukerrolle>,
        >,
): GenerellSystembruker<*, *>? {
    val principal = principal<TexasPrincipalInternal>() ?: throw IllegalStateException("Mangler principal")

    return principal.toSystembruker(systembrukerMapper).fold(
        ifLeft = {
            this.respondMappingfeilForSystembruker(it)
            null
        },
        ifRight = { it },
    )
}

/**
 * Oversetter en mappingfeil fra [TexasPrincipalInternal.toSystembruker] til respons.
 * Ikke saksbehandler/systembruker og ingen roller er allerede logget med klient og ident i [TexasPrincipalInternal], så de logges ikke her.
 * [InternalPrincipalMappingfeil.IkkeSaksbehandler] kan ikke oppstå i denne retningen, men when-et er uttømmende over sealed-interfacet slik at en ny variant blir en kompileringsfeil framfor en stille 500.
 */
internal suspend fun ApplicationCall.respondMappingfeilForSystembruker(feil: InternalPrincipalMappingfeil) {
    when (feil) {
        is InternalPrincipalMappingfeil.IkkeSystembruker -> {
            this.respond403Forbidden(
                melding = "Brukeren er ikke en systembruker",
                kode = "ikke_systembruker",
            )
        }

        is InternalPrincipalMappingfeil.IngenRoller -> {
            this.respond403Forbidden(
                melding = "Systembrukeren må ha minst en autorisert rolle for å aksessere denne ressursen",
                kode = "mangler_rolle",
            )
        }

        is InternalPrincipalMappingfeil.ManglerClaim -> {
            log.warn { "Tokenet mangler claim: ${feil.claim}" }
            this.respond403Forbidden(
                melding = "Tokenet mangler claim: ${feil.claim}",
                kode = "ugyldig_token",
            )
        }

        is InternalPrincipalMappingfeil.IkkeSaksbehandler -> {
            log.warn { "Noe gikk galt ved mapping til systembruker" }
            this.respond500InternalServerError(
                melding = "Noe gikk galt ved mapping til systembruker",
                kode = "ukjent_feil",
            )
        }
    }
}
