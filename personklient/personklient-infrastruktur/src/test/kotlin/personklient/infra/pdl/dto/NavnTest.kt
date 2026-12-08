package no.nav.tiltakspenger.libs.personklient.infra.pdl.dto

import arrow.core.left
import arrow.core.right
import io.kotest.matchers.shouldBe
import no.nav.tiltakspenger.libs.common.fixedClock
import no.nav.tiltakspenger.libs.common.nå
import no.nav.tiltakspenger.libs.personklient.infra.pdl.FellesPersonklientError
import org.junit.jupiter.api.Test

internal class NavnTest {
    private val nå = nå(fixedClock)

    @Test
    fun `skal ikke kunne avklare navn når det kommer fra bruker selv`() {
        val avklartNavn = avklarNavn(
            listOf(
                Navn(
                    fornavn = "asdsa",
                    etternavn = "adssa",
                    metadata = EndringsMetadata(
                        master = Kilde.PDL,
                        endringer = listOf(
                            Endring(
                                kilde = Kilde.BRUKER_SELV,
                                registrert = nå,
                                systemkilde = "lol",
                                registrertAv = "qwe",
                                type = "OPPRETT",
                            ),
                        ),
                    ),
                    folkeregistermetadata = FolkeregisterMetadata(
                        kilde = Kilde.PDL,
                        sekvens = 1,
                        gyldighetstidspunkt = nå,
                        ajourholdstidspunkt = nå,
                        aarsak = null,
                        opphoerstidspunkt = null,
                    ),
                ),
            ),
        )
        avklartNavn.isLeft() shouldBe true
        avklartNavn shouldBe FellesPersonklientError.NavnKunneIkkeAvklares.left()
    }

    @Test
    fun `skal kunne avklare navn når det kommer fra freg`() {
        val navn = Navn(
            fornavn = "asdsa",
            etternavn = "adssa",
            metadata = EndringsMetadata(
                master = Kilde.PDL,
                endringer = listOf(
                    Endring(
                        kilde = Kilde.FREG,
                        registrert = nå,
                        systemkilde = "lol",
                        registrertAv = "qwe",
                        type = "OPPRETT",
                    ),
                ),
            ),
            folkeregistermetadata = FolkeregisterMetadata(
                kilde = Kilde.FREG,
                sekvens = 1,
                gyldighetstidspunkt = nå,
                ajourholdstidspunkt = nå,
                aarsak = null,
                opphoerstidspunkt = null,
            ),
        )
        val avklartNavn = avklarNavn(
            listOf(navn),
        )
        avklartNavn shouldBe navn.right()
    }

    @Test
    fun `skal si fra når det ikke finnes noe navn`() {
        avklarNavn(emptyList()) shouldBe FellesPersonklientError.IngenNavnFunnet.left()
    }

    @Test
    fun `skal håndtere manglende endringer og manglende folkeregistermetadata`() {
        val pdlUtenEndringer = Navn(
            fornavn = "Ola",
            etternavn = "Nordmann",
            metadata = EndringsMetadata(master = Kilde.PDL, endringer = emptyList()),
            folkeregistermetadata = null,
        )
        val fregUtenFolkeregistermetadata = Navn(
            fornavn = "Kari",
            etternavn = "Nordmann",
            metadata = EndringsMetadata(master = Kilde.FREG, endringer = emptyList()),
            folkeregistermetadata = null,
        )

        avklarNavn(listOf(pdlUtenEndringer, fregUtenFolkeregistermetadata)) shouldBe pdlUtenEndringer.right()
    }

    @Test
    fun `ignorerer endringer uten registreringstidspunkt ved valg av nyeste endring`() {
        val navn = Navn(
            fornavn = "Ola",
            etternavn = "Nordmann",
            metadata = EndringsMetadata(
                master = Kilde.PDL,
                endringer = listOf(
                    Endring(
                        kilde = Kilde.FREG,
                        registrert = null,
                        systemkilde = "lol",
                        registrertAv = "qwe",
                        type = "OPPRETT",
                    ),
                    Endring(
                        kilde = Kilde.FREG,
                        registrert = nå.minusDays(1),
                        systemkilde = "lol",
                        registrertAv = "qwe",
                        type = "OPPRETT",
                    ),
                    Endring(
                        kilde = Kilde.BRUKER_SELV,
                        registrert = nå,
                        systemkilde = "lol",
                        registrertAv = "qwe",
                        type = "OPPDATER",
                    ),
                ),
            ),
        )

        avklarNavn(listOf(navn)) shouldBe FellesPersonklientError.NavnKunneIkkeAvklares.left()
    }
}
