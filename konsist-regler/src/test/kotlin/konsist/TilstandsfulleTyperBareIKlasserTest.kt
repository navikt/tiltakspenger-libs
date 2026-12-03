package no.nav.tiltakspenger.libs.konsist

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

internal class TilstandsfulleTyperBareIKlasserTest {
    private val scope = fixtureScope("tilstandsfulletyper")

    @Test
    fun `flagger fri funksjon, objektfunksjon, receiver, datatype, typeargument, typealias, returtype og funksjonstype med tilstandsfull type`() {
        val brudd = TilstandsfulleTyperBareIKlasser.brudd(scope)

        brudd shouldHaveSize 14
        brudd.single { "hentSak" in it } shouldContain "sakService: SakService"
        brudd.single { "lagre" in it } shouldContain "receiver"
        brudd.single { "Aktør" in it } shouldContain "repo: SakPostgresRepo"
        brudd.single { "LagTilgang" in it } shouldContain "ApplicationContext"
        brudd.single { "lagTilgang" in it } shouldContain "ApplicationContext"
        brudd.single { "`map`" in it } shouldContain "sakService: SakService"
        brudd.single { "`lag`" in it } shouldContain "repo: SakPostgresRepo"
        brudd.single { "Samling" in it } shouldContain "List<SakPostgresRepo>"
        brudd.single { "returtypen til `opprett`" in it } shouldContain "ApplicationContext"
        brudd.single { "`oppsett`" in it } shouldContain "SakService.() -> Unit"
        brudd.single { "`Par`" in it } shouldContain "Pair<() -> Unit, SakPostgresRepo>"
        brudd.single { "`behandle`" in it } shouldContain "SakService"
        brudd.single { "`kjør`" in it } shouldContain "(SakService) -> Unit"
        brudd.single { "`håndter`" in it } shouldContain "((SakService) -> Unit) -> Unit"
    }

    @Test
    fun `flagger ikke ruter, klasser som eier tjenester, lambdaer uten tilstandsfulle typer eller nøstede typer i tjenester`() {
        val brudd = TilstandsfulleTyperBareIKlasser.brudd(scope).filter { it.contains("Ren.kt") }

        brudd.shouldBeEmpty()
    }

    @Test
    fun `flagger ikke unntatte filstier`() {
        val brudd = TilstandsfulleTyperBareIKlasser.brudd(scope, unntatteFilstier = setOf("tilstandsfulletyper/Brudd.kt"))

        brudd.shouldBeEmpty()
    }
}
