package no.nav.tiltakspenger.libs.texas

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import no.nav.tiltakspenger.libs.common.GenerellSystembruker
import no.nav.tiltakspenger.libs.common.GenerellSystembrukerrolle
import no.nav.tiltakspenger.libs.common.GenerellSystembrukerroller
import no.nav.tiltakspenger.libs.common.Saksbehandler
import no.nav.tiltakspenger.libs.common.Saksbehandlerroller

data class TexasPrincipalInternal(
    val claims: Map<String, Any?>,
    val token: String,
    val tilganger: List<String>,
) {
    fun toSaksbehandler(
        autoriserteBrukerroller: List<AdRolle>,
    ): Either<InternalPrincipalMappingfeil, Saksbehandler> {
        val klientnavn =
            claims.hentClaim("azp_name") ?: return InternalPrincipalMappingfeil.ManglerClaim("azp_name").left()
        val klientId = claims.hentClaim("azp") ?: return InternalPrincipalMappingfeil.ManglerClaim("azp").left()
        if (isSystembruker(claims)) {
            log.warn { "Brukeren er ikke en saksbehandler. Klientnavn: $klientnavn. KlientId: $klientId" }
            return InternalPrincipalMappingfeil.IkkeSaksbehandler.left()
        }
        val navIdent =
            claims.hentClaim("NAVident") ?: return InternalPrincipalMappingfeil.ManglerClaim("NAVident").left()
        val epost = claims.hentClaim("preferred_username")
            ?: return InternalPrincipalMappingfeil.ManglerClaim("preferred_username").left()
        val roller = tilganger.mapNotNull {
            autoriserteBrukerroller.find { autorisertRolle -> it == autorisertRolle.objectId }?.name
        }.let { Saksbehandlerroller(it) }
        // Gjelder både tom gruppeliste og grupper som ikke er mappet til noen autorisert rolle.
        if (roller.isEmpty()) {
            log.warn { "Saksbehandler har ingen forhåndsgodkjente roller. NavIdent: $navIdent. Klientnavn: $klientnavn. KlientId: $klientId" }
            return InternalPrincipalMappingfeil.IngenRoller.left()
        }

        log.debug { "Mapping OK for saksbehandler $navIdent med roller $roller" }
        return Saksbehandler(
            navIdent = navIdent,
            brukernavn = epostToBrukernavn(epost),
            epost = epost,
            roller = roller,
            scopes = IngenSystembrukerroller(roller = emptySet()),
            klientId = klientId,
            klientnavn = klientnavn,
        ).right()
    }

    fun toSystembruker(
        systembrukerMapper: (klientId: String, klientnavn: String, roller: Set<String>) -> GenerellSystembruker<
            GenerellSystembrukerrolle,
            GenerellSystembrukerroller<GenerellSystembrukerrolle>,
            >,
    ): Either<InternalPrincipalMappingfeil, GenerellSystembruker<*, *>> {
        val klientnavn =
            claims.hentClaim("azp_name") ?: return InternalPrincipalMappingfeil.ManglerClaim("azp_name").left()
        val klientId = claims.hentClaim("azp") ?: return InternalPrincipalMappingfeil.ManglerClaim("azp").left()
        if (!isSystembruker(claims)) {
            log.warn { "Brukeren er ikke en systembruker. Klientnavn: $klientnavn. KlientId: $klientId" }
            return InternalPrincipalMappingfeil.IkkeSystembruker.left()
        }
        if (tilganger.isEmpty()) {
            log.warn { "Systembruker har ingen forhåndsgodkjente roller. Klientnavn: $klientnavn. KlientId: $klientId" }
            return InternalPrincipalMappingfeil.IngenRoller.left()
        }
        val systembruker = tilganger.map {
            it.trim().lowercase()
        }.let { systembrukerMapper(klientId, klientnavn, it.toSet()) }

        log.debug { "Mapping OK for systembruker. KlientNavn: $klientnavn. KlientId: $klientId. Roller ${systembruker.roller}." }
        return systembruker.right()
    }
}

private fun Map<String, Any?>.hentClaim(navn: String): String? {
    val verdi = this[navn] ?: return null
    return verdi.toString()
}

private fun epostToBrukernavn(epost: String): String = epost.split("@").first().replace(".", " ")

sealed interface InternalPrincipalMappingfeil {
    data class ManglerClaim(val claim: String) : InternalPrincipalMappingfeil
    data object IkkeSaksbehandler : InternalPrincipalMappingfeil
    data object IkkeSystembruker : InternalPrincipalMappingfeil
    data object IngenRoller : InternalPrincipalMappingfeil
}

// Brukes for mapping av saksbehandler for å slippe å sende inn systembrukermapper for saksbehandler siden saksbehandler uansett ikke har noen systembruker-roller
private data class IngenSystembrukerroller(
    override val value: Set<GenerellSystembrukerrolle>,
) : GenerellSystembrukerroller<GenerellSystembrukerrolle>,
    Set<GenerellSystembrukerrolle> by value {

    constructor(roller: Collection<GenerellSystembrukerrolle>) : this(roller.toSet())

    override fun harRolle(rolle: GenerellSystembrukerrolle): Boolean = contains(rolle)
}
