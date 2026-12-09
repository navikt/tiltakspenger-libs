package no.nav.tiltakspenger.libs.personklient.infra.pdl.dto

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import no.nav.tiltakspenger.libs.personklient.infra.pdl.FellesPersonklientError
import java.time.LocalDate

data class Fødsel(
    val foedselsdato: LocalDate,
    override val folkeregistermetadata: FolkeregisterMetadata? = null,
    override val metadata: EndringsMetadata,
) : Changeable

internal const val FREG = "FREG"
internal fun String.isFreg() = this.equals(FREG, ignoreCase = true)

fun avklarFødsel(foedsler: List<Fødsel>): Either<FellesPersonklientError, Fødsel> {
    val foedslerSortert = foedsler.sortedByDescending { getEndringstidspunktOrNull(it) }
    val valgt = foedslerSortert.find { it.metadata.master.isFreg() } ?: foedslerSortert.firstOrNull()
    return if (valgt != null) {
        valgt.right()
    } else {
        FellesPersonklientError.FødselKunneIkkeAvklares.left()
    }
}
