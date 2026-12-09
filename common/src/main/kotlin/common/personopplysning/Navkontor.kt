package no.nav.tiltakspenger.libs.common.personopplysning

/**
 * Nav-kontor (kontornummer/enhetsnummer/oppfølgingsenhet) en person er knyttet til, se https://www.nav.no/sok-nav-kontor.
 * Kan røpe hvor personen bor eller følges opp, noe som er særlig sensitivt ved adressebeskyttelse eller skjerming.
 * Kontornummer og eventuelt navn kommer fra Navs enhetsregister/oppfølgingsenhet.
 * Maskerer både [kontornummer] og [kontornavn] i [toString]; bruk [toStringForSikkerlogg] kun mot sikkerlogg.
 */
data class Navkontor(
    val kontornummer: String,
    val kontornavn: String?,
) : Stedsinformasjon {
    override fun begrunnelse(): String = "Nav-kontoret personen er knyttet til kan røpe hvor personen bor eller følges opp. For personer med adressebeskyttelse eller skjerming kan det være svært sensitivt."

    override fun toString(): String = "Navkontor(********)"

    /**
     * Full representasjon med de faktiske verdiene.
     * Skal kun brukes når vi logger til sikkerlogg — aldri i vanlig logg.
     */
    fun toStringForSikkerlogg(): String = "Navkontor(kontornummer=$kontornummer, kontornavn=$kontornavn)"
}
