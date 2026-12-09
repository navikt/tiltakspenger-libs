package no.nav.tiltakspenger.libs.common

/**
 * Markerer typer som kan inneholde informasjon som ikke hører hjemme i vanlige logger.
 * Implementasjonene maskerer `toString()`, slik at verdier som tokens, passord, rå payloads eller personopplysninger ikke lekker ved vanlig logging.
 * Hver type som implementerer grensesnittet skal forklare i KDoc hvilken informasjon som maskeres og hvorfor.
 * Råverdi, json-serialisering og lagring ligger utenfor beskyttelsen.
 * Personopplysningstyper bruker underinterfacet [no.nav.tiltakspenger.libs.common.personopplysning.Personopplysning] (eller [no.nav.tiltakspenger.libs.common.personopplysning.Stedsinformasjon]).
 */
interface Loggmaskert {
    override fun toString(): String
}
