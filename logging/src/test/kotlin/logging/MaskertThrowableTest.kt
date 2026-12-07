package no.nav.tiltakspenger.libs.logging

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

internal class MaskertThrowableTest {
    private val hemmelig = "hemmelig-verdi"

    @Test
    fun `beholder klassenavn og stacktrace, men ingen meldinger i kjeden`() {
        val årsak = IllegalArgumentException("ugyldig ident $hemmelig")
        val original = IllegalStateException("parsefeil for $hemmelig", årsak).apply {
            addSuppressed(RuntimeException("undertrykt $hemmelig"))
        }
        // Syklus i årsakskjeden skal ikke gi evig løkke.
        årsak.initCause(original)

        val maskert = original.maskert()

        maskert.stackTraceToString() shouldNotContain hemmelig
        maskert.message shouldContain "java.lang.IllegalStateException"
        maskert.stackTrace shouldBe original.stackTrace
        maskert.cause!!.message shouldContain "java.lang.IllegalArgumentException"
        maskert.cause!!.cause.shouldBeNull()
        maskert.suppressed.single().message shouldContain "java.lang.RuntimeException"
    }

    @Test
    fun `en maskert throwable maskeres ikke på nytt`() {
        val maskert = IllegalStateException(hemmelig).maskert()

        (maskert.maskert() === maskert) shouldBe true
    }
}
