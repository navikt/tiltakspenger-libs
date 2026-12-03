package fixture.importkunforkdoc

import fixture.annet.BrukesIKode
import fixture.annet.Original as AliasIKode
import fixture.annet.extensionEgenskap
import fixture.annet.suffiks
import fixture.annet.helt.Ubrukt
import fixture.annet.tilParametre
import fixture.wildcard.*
import kotlin.getValue

/**
 * Se [BrukesIKode], [AliasIKode], [fixture.annet.FullSti] og [tekst][fixture.annet.MedVisningstekst].
 * Delegeringen bruker [getValue] implisitt.
 * Ordet BrukesIKodeMedSuffiks teller ikke som bruk av importen.
 * Malen bruker [suffiks].
 */
class Ren(val verdi: BrukesIKode, val alias: AliasIKode) {
    val lat by lazy { 5.extensionEgenskap }
    val url = "https://example.com//BareIStreng"
    val anførselstegn = '"'
    val nøstet = "${"https://example.com".suffiks()}"

    fun parametre() = listOf(
        *5.tilParametre(),
    )
}
