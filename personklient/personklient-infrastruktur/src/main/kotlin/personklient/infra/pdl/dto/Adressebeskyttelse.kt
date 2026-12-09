package no.nav.tiltakspenger.libs.personklient.infra.pdl.dto

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import no.nav.tiltakspenger.libs.personklient.infra.pdl.FellesPersonklientError
import no.nav.tiltakspenger.libs.personklient.infra.pdl.dto.AdressebeskyttelseGradering.UGRADERT

/** Rekkefølgen går fra strengest til minst streng, og `avklarGradering` avhenger av den. */
enum class AdressebeskyttelseGradering {
    STRENGT_FORTROLIG_UTLAND,
    STRENGT_FORTROLIG,
    FORTROLIG,
    UGRADERT,
    ;

    fun erFortrolig() = this == FORTROLIG
    fun erStrengtFortrolig() = this == STRENGT_FORTROLIG
    fun erStrengtFortroligUtland() = this == STRENGT_FORTROLIG_UTLAND
}

data class Adressebeskyttelse(
    val gradering: AdressebeskyttelseGradering,
    override val folkeregistermetadata: FolkeregisterMetadata? = null,
    override val metadata: EndringsMetadata,
) : Changeable

/**
 * Velger den strengeste graderingen som ikke er meldt inn av brukeren selv, uavhengig av når den ble registrert.
 * Tom liste betyr at personen er ugradert.
 * Er alle graderingene meldt inn av brukeren selv, kan graderingen ikke avklares.
 */
fun avklarGradering(gradering: List<Adressebeskyttelse>): Either<FellesPersonklientError, AdressebeskyttelseGradering> {
    if (gradering.isEmpty()) return UGRADERT.right()
    val strengeste = gradering
        .filterNot { kildeErUdokumentert(it.metadata) }
        .minOfOrNull { it.gradering }
    return if (strengeste != null) {
        strengeste.right()
    } else {
        FellesPersonklientError.AdressebeskyttelseKunneIkkeAvklares.left()
    }
}
