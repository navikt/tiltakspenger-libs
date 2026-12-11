package no.nav.tiltakspenger.libs.httpklient.infra.kall

/**
 * Når en vellykket respons på `getJsonEllerNull` / `postJsonEllerNull` skal gi `null`-body i stedet for en deserialisert DTO.
 * Ren data (ingen predikater): verdiene kan sammenlignes, logges og asserters i tester, på linje med [Statusregel].
 *
 * Velg den smaleste varianten kontrakten krever, slik at en uventet `204` eller JSON-`null` ikke maskerer feil fra nedstrømstjenesten.
 */
sealed interface Nullregel {
    /**
     * Statuskodene i [statuser] gir `null`-body uten deserialisering (for eksempel `204` når en tjeneste svarer uten innhold, eller `404` når fravær er et normalt oppslagsresultat).
     * JSON-`null` på andre statuser avvises fortsatt med `DeserializationError`.
     */
    data class VedStatus(val statuser: Set<Int>) : Nullregel {
        constructor(vararg statuser: Int) : this(statuser.toSet())

        init {
            krevGyldigeStatuser(this.statuser, "VedStatus")
        }
    }

    /**
     * JSON-verdien `null` på en status godtatt av [Statusregel] gir `null`-body.
     * Tom respons-body (for eksempel `204`) avvises fortsatt med `DeserializationError`.
     */
    data object VedJsonNull : Nullregel

    /**
     * Både statuskodene i [statuser] (uten deserialisering) og JSON-verdien `null` på en status godtatt av [Statusregel] gir `null`-body.
     */
    data class VedStatusEllerJsonNull(val statuser: Set<Int>) : Nullregel {
        constructor(vararg statuser: Int) : this(statuser.toSet())

        init {
            krevGyldigeStatuser(this.statuser, "VedStatusEllerJsonNull")
        }
    }
}

private fun krevGyldigeStatuser(statuser: Set<Int>, navn: String) {
    require(statuser.isNotEmpty()) { "$navn må ha minst én statuskode" }
    statuser.forEach {
        require(it in 100..999) { "Statuskode må være tresifret, var $it" }
    }
}
