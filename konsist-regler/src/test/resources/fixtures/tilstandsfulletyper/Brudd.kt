package fixtures.tilstandsfulletyper

class SakService
class SakPostgresRepo
class ApplicationContext

fun hentSak(sakService: SakService): String = ""

fun SakPostgresRepo.lagre() = Unit

data class Aktør(val navn: String, val repo: SakPostgresRepo)

typealias LagTilgang = (ApplicationContext) -> String

class Ruter(private val lagTilgang: suspend (kontekst: ApplicationContext) -> String)

object Mapper {
    fun map(sakService: SakService): String = ""
}

class MedFabrikk {
    companion object {
        fun lag(repo: SakPostgresRepo): MedFabrikk = MedFabrikk()
    }
}

data class Samling(val repoer: List<SakPostgresRepo>)

fun opprett(): suspend (ApplicationContext) -> String = { "" }

class Bygger(private val oppsett: SakService.() -> Unit)

data class Par(val par: Pair<() -> Unit, SakPostgresRepo>)

class Nøstet(private val håndter: ((SakService) -> Unit) -> Unit)

class MedKommentar(
    private val behandle: (
        sak: SakService, // forklaring
    ) -> Unit,
)

fun ((SakService) -> Unit).kjør() = Unit
