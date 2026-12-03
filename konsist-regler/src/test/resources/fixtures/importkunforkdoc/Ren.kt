package fixture.importkunforkdoc

import fixture.annet.BrukesIKode
import fixture.annet.Original as AliasIKode
import fixture.annet.extensionEgenskap
import fixture.annet.helt.Ubrukt
import fixture.annet.tilParametre
import fixture.wildcard.*
import kotlin.getValue

/**
 * Se [BrukesIKode], [AliasIKode], [fixture.annet.FullSti] og [tekst][fixture.annet.MedVisningstekst].
 * Delegeringen bruker [getValue] implisitt.
 * Ordet BrukesIKodeMedSuffiks teller ikke som bruk av importen.
 */
class Ren(val verdi: BrukesIKode, val alias: AliasIKode) {
    val lat by lazy { 5.extensionEgenskap }
    val url = "https://example.com//BareIStreng"
    val anførselstegn = '"'

    fun parametre() = listOf(
        *5.tilParametre(),
    )
}
