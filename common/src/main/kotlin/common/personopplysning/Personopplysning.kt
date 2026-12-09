package no.nav.tiltakspenger.libs.common.personopplysning

import no.nav.tiltakspenger.libs.common.Loggmaskert

/**
 * Markerer typer som inneholder personopplysninger.
 * Implementasjonene maskerer `toString()`, og en `data class` som har typen som felt arver maskeringen i sin genererte `toString()`.
 * Råverdi, json-serialisering og lagring ligger utenfor beskyttelsen.
 * Interfacet er åpent slik at konsumentrepoene kan merke egne domenetyper og DTO-er direkte, mens delte verdityper legges i denne pakken.
 */
interface Personopplysning : Loggmaskert {
    /**
     * Hva verdien kan røpe om personen, statisk per type og lesbart for andre enn utviklere, som grunnlag for PVK.
     * Deklarert som funksjon i stedet for `val`-egenskap slik at Jackson ikke serialiserer begrunnelsen på DTO-er.
     */
    fun begrunnelse(): String
}
