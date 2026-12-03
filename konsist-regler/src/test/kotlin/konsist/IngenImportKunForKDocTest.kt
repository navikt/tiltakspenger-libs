package no.nav.tiltakspenger.libs.konsist

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

internal class IngenImportKunForKDocTest {
    private val scope = fixtureScope("importkunforkdoc")

    @Test
    fun `flagger importer som bare brukes i KDoc, også med alias`() {
        IngenImportKunForKDoc.brudd(scope).map { it.substringAfterLast("/") } shouldContainExactly listOf(
            "Brudd.kt: fixture.annet.BareIKDoc",
            "Brudd.kt: fixture.annet.Original as AliasBareIKDoc",
            "Brudd.kt: fixture.annet.MedHalekommentar",
        )
    }

    @Test
    fun `assert kaster med lesbar melding ved brudd`() {
        val feil = shouldThrow<AssertionError> { IngenImportKunForKDoc.assert(scope) }
        feil.message shouldContain "full sti"
        feil.message shouldContain "Fant 3 brudd"
    }
}
