package no.nav.tiltakspenger.libs.common.personopplysning

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowWithMessage
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import no.nav.tiltakspenger.libs.common.FnrGenerator
import org.junit.jupiter.api.Test

internal class PersonopplysningTest {
    @Test
    fun `virksomhetsnavn maskerer seg selv`() {
        val navn = Virksomhetsnavn("Arrangør AS avd Strandveien")

        navn.toString() shouldBe "*****"
        navn.toString() shouldNotContain "Strandveien"
        navn.verdi shouldBe "Arrangør AS avd Strandveien"
    }

    /**
     * Maskeringen arves av alt som inneholder feltet.
     * Det er derfor typen er markeringen: en klasse som bærer stedsinformasjon trenger ikke huske å overstyre noe.
     */
    @Test
    fun `maskeringen arves av data-klasser som inneholder verdien`() {
        data class Tilknytning(val virksomhet: Virksomhetsnavn?)

        Tilknytning(Virksomhetsnavn("Arrangør AS avd Strandveien")).toString() shouldBe "Tilknytning(virksomhet=*****)"
        Tilknytning(null).toString() shouldBe "Tilknytning(virksomhet=null)"
    }

    @Test
    fun `ugyldig fnr holdes ikke i unntaket`() {
        val ugyldig = "1234567890X"

        val unntak = shouldThrow<UgyldigFnrException> { Fnr.fromString(ugyldig) }

        generateSequence<Class<*>>(unntak.javaClass) { it.superclass }
            .takeWhile { it != RuntimeException::class.java }
            .flatMap { it.declaredFields.asSequence() }
            .filter { it.type == String::class.java }
            .map {
                it.trySetAccessible()
                it.get(unntak)
            }
            .toList() shouldNotContain ugyldig
    }

    @Test
    fun `tomt virksomhetsnavn avvises - fravær uttrykkes med null`() {
        shouldThrowWithMessage<IllegalArgumentException>("Virksomhetsnavn kan ikke være tomt") {
            Virksomhetsnavn("")
        }
        shouldThrowWithMessage<IllegalArgumentException>("Virksomhetsnavn kan ikke være tomt") {
            Virksomhetsnavn("   ")
        }
    }

    /**
     * Kildene garanterer ikke mot tomme strenger, og en adapter skal aldri kunne kaste på kildedata.
     * Inngangen er total: fravær og blank gir null, verdi gir typen.
     */
    @Test
    fun `inngangen fra fritekst gjør blank til fravær`() {
        virksomhetsnavn(null) shouldBe null
        virksomhetsnavn("") shouldBe null
        virksomhetsnavn("   ") shouldBe null
        virksomhetsnavn("Arrangør AS") shouldBe Virksomhetsnavn("Arrangør AS")

        tilknytningstittel(null) shouldBe null
        tilknytningstittel("") shouldBe null
        tilknytningstittel("   ") shouldBe null
        tilknytningstittel("Oppfølging hos Arrangør AS") shouldBe Tilknytningstittel("Oppfølging hos Arrangør AS")
    }

    @Test
    fun `tilknytningstittel maskerer seg selv`() {
        val tittel = Tilknytningstittel("Oppfølging hos Arrangør AS avd Strandveien")

        tittel.toString() shouldBe "*****"
        tittel.toString() shouldNotContain "Strandveien"
        tittel.verdi shouldBe "Oppfølging hos Arrangør AS avd Strandveien"
    }

    @Test
    fun `tom tilknytningstittel avvises - fravær uttrykkes med null`() {
        shouldThrowWithMessage<IllegalArgumentException>("Tilknytningstittel kan ikke være tom") {
            Tilknytningstittel("")
        }
        shouldThrowWithMessage<IllegalArgumentException>("Tilknytningstittel kan ikke være tom") {
            Tilknytningstittel("   ")
        }
    }

    @Test
    fun `gjennomføringsnavn maskerer seg selv`() {
        val navn = Gjennomføringsnavn("AMO-kurs i sveis, Strandveien")

        navn.toString() shouldBe "*****"
        navn.toString() shouldNotContain "Strandveien"
        navn.verdi shouldBe "AMO-kurs i sveis, Strandveien"
    }

    @Test
    fun `tomt gjennomføringsnavn avvises - fravær uttrykkes med null`() {
        shouldThrowWithMessage<IllegalArgumentException>("Gjennomføringsnavn kan ikke være tomt") {
            Gjennomføringsnavn("   ")
        }
        gjennomføringsnavn(null) shouldBe null
        gjennomføringsnavn("") shouldBe null
        gjennomføringsnavn("   ") shouldBe null
        gjennomføringsnavn("AMO-kurs i sveis") shouldBe Gjennomføringsnavn("AMO-kurs i sveis")
    }

    /**
     * Begrunnelsen er grunnlaget for å avstemme typene mot PVK-ene, og må stå på hver type.
     */
    @Test
    fun `hver personopplysningstype begrunner hva den utleverer`() {
        val opplysninger: List<Personopplysning> = listOf(
            FnrGenerator().generer(),
            Virksomhetsnavn("Arrangør AS"),
            Tilknytningstittel("Oppfølging hos Arrangør AS"),
            Organisasjonsnummer("000000000"),
            Samhandlerident("alle nitall"),
            Gjennomføringsnavn("AMO-kurs i sveis"),
            Navkontor(kontornummer = "0220", kontornavn = "Nav Asker"),
        )

        opplysninger.forEach { opplysning ->
            opplysning.begrunnelse().isNotBlank() shouldBe true
        }
    }

    @Test
    fun `navkontor maskerer seg selv og kan formateres for sikkerlogg`() {
        val kontor = Navkontor(kontornummer = "0220", kontornavn = "Nav Asker")

        kontor.toString() shouldBe "Navkontor(********)"
        kontor.toString() shouldNotContain "0220"
        kontor.toString() shouldNotContain "Asker"
        kontor.toStringForSikkerlogg() shouldBe "Navkontor(kontornummer=0220, kontornavn=Nav Asker)"

        data class Oppfølging(val kontor: Navkontor)

        Oppfølging(kontor).toString() shouldBe "Oppfølging(kontor=Navkontor(********))"
    }

    @Test
    fun `stedsinformasjon kan brukes der kategorien kreves`() {
        fun stedsinformasjonen(sted: Stedsinformasjon): String = sted.begrunnelse()

        stedsinformasjonen(Virksomhetsnavn("Arrangør AS")).isNotBlank() shouldBe true
        stedsinformasjonen(Navkontor(kontornummer = "0220", kontornavn = null)).isNotBlank() shouldBe true
    }
}
