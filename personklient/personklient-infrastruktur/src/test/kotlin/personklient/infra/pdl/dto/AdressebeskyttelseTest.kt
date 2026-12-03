package no.nav.tiltakspenger.libs.personklient.infra.pdl.dto

import arrow.core.left
import arrow.core.right
import io.kotest.matchers.shouldBe
import no.nav.tiltakspenger.libs.common.fixedClock
import no.nav.tiltakspenger.libs.common.nå
import no.nav.tiltakspenger.libs.personklient.infra.pdl.FellesPersonklientError
import org.junit.jupiter.api.Test

internal class AdressebeskyttelseTest {
    private val nå = nå(fixedClock)

    private fun adressebeskyttelse(
        gradering: AdressebeskyttelseGradering,
        master: String,
        kilde: String = Kilde.FREG,
        registrert: java.time.LocalDateTime? = nå,
        ajourholdstidspunkt: java.time.LocalDateTime? = nå,
    ) = Adressebeskyttelse(
        gradering = gradering,
        metadata = EndringsMetadata(
            master = master,
            endringer = listOf(
                Endring(
                    kilde = kilde,
                    registrert = registrert,
                    systemkilde = "systemkilde",
                    registrertAv = "registrertAv",
                    type = "OPPRETT",
                ),
            ),
        ),
        folkeregistermetadata = FolkeregisterMetadata(ajourholdstidspunkt = ajourholdstidspunkt),
    )

    @Test
    fun `tom liste er ugradert`() {
        avklarGradering(emptyList()) shouldBe AdressebeskyttelseGradering.UGRADERT.right()
    }

    @Test
    fun `strengeste dokumenterte gradering vinner uansett hvilken som er nyest`() {
        val eldstOgStrengest = adressebeskyttelse(
            gradering = AdressebeskyttelseGradering.STRENGT_FORTROLIG,
            master = Kilde.FREG,
            ajourholdstidspunkt = nå.minusDays(1),
        )
        val nyest = adressebeskyttelse(
            gradering = AdressebeskyttelseGradering.FORTROLIG,
            master = Kilde.FREG,
            ajourholdstidspunkt = nå,
        )

        avklarGradering(listOf(eldstOgStrengest, nyest)) shouldBe AdressebeskyttelseGradering.STRENGT_FORTROLIG.right()
        avklarGradering(listOf(nyest, eldstOgStrengest)) shouldBe AdressebeskyttelseGradering.STRENGT_FORTROLIG.right()
    }

    @Test
    fun `strengt fortrolig utland går foran strengt fortrolig`() {
        val strengtFortrolig = adressebeskyttelse(gradering = AdressebeskyttelseGradering.STRENGT_FORTROLIG, master = Kilde.FREG)
        val utland = adressebeskyttelse(gradering = AdressebeskyttelseGradering.STRENGT_FORTROLIG_UTLAND, master = Kilde.PDL)

        avklarGradering(listOf(strengtFortrolig, utland)) shouldBe AdressebeskyttelseGradering.STRENGT_FORTROLIG_UTLAND.right()
    }

    @Test
    fun `graderinger brukeren selv har meldt inn teller ikke`() {
        val fraBrukerSelv = adressebeskyttelse(
            gradering = AdressebeskyttelseGradering.STRENGT_FORTROLIG,
            master = Kilde.PDL,
            kilde = Kilde.BRUKER_SELV,
        )
        val dokumentert = adressebeskyttelse(
            gradering = AdressebeskyttelseGradering.FORTROLIG,
            master = Kilde.FREG,
        )

        avklarGradering(listOf(fraBrukerSelv, dokumentert)) shouldBe AdressebeskyttelseGradering.FORTROLIG.right()
        avklarGradering(listOf(fraBrukerSelv)) shouldBe FellesPersonklientError.AdressebeskyttelseKunneIkkeAvklares.left()
    }

    @Test
    fun `graderingene svarer på hva de er`() {
        AdressebeskyttelseGradering.FORTROLIG.erFortrolig() shouldBe true
        AdressebeskyttelseGradering.STRENGT_FORTROLIG.erFortrolig() shouldBe false
        AdressebeskyttelseGradering.STRENGT_FORTROLIG.erStrengtFortrolig() shouldBe true
        AdressebeskyttelseGradering.UGRADERT.erStrengtFortrolig() shouldBe false
        AdressebeskyttelseGradering.STRENGT_FORTROLIG_UTLAND.erStrengtFortroligUtland() shouldBe true
        AdressebeskyttelseGradering.UGRADERT.erStrengtFortroligUtland() shouldBe false
    }
}
