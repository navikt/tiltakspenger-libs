package no.nav.tiltakspenger.libs.konsist

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

internal class LoggmaskertDeklarererToStringTest {
    private val scope = fixtureScope("loggmaskert")

    @Test
    fun `flagger data class som lener seg på generert toString`() {
        val brudd = LoggmaskertDeklarererToString.brudd(scope)

        brudd shouldHaveSize 4
        val samlet = brudd.joinToString("\n")
        samlet shouldContain "LekkerPayload"
        samlet shouldContain "LekkerFødselsnummer"
        samlet shouldContain "LekkerArrangørnavn"
        samlet shouldContain "LekkerDiagnose"
    }

    /**
     * Value class-en fanges allerede av kompilatoren, og data class-en med egen toString er mønsteret Fnr bruker.
     * En klasse uten markering er ikke regelens bord.
     */
    @Test
    fun `flagger ikke typer som maskerer selv eller ikke markerer seg`() {
        LoggmaskertDeklarererToString.brudd(scope).joinToString("\n") shouldNotContain "Ren.kt"
    }

    /** En markør et repo definerer selv arver ikke fra rot-interfacet, og fanges først når repoet legger den til. */
    @Test
    fun `ekstra markører utvider standardsettet`() {
        LoggmaskertDeklarererToString.brudd(scope).joinToString("\n") shouldNotContain "LekkerTelefonnummer"

        val brudd = LoggmaskertDeklarererToString.brudd(scope, ekstraMarkører = setOf("Kontaktopplysning"))

        brudd shouldHaveSize 5
        brudd.joinToString("\n") shouldContain "LekkerTelefonnummer"
    }

    @Test
    fun `assert kaster med lesbar melding ved brudd`() {
        val feil = shouldThrow<AssertionError> { LoggmaskertDeklarererToString.assert(scope) }
        feil.message shouldContain "må deklarere sin egen toString()"
    }
}
