package fixtures.tilstandsfulletyper.ren

class Route
class SakService {
    class Feil
}
class TilgangskontrollService(private val sakService: SakService) {
    fun sjekk(lagSvar: (String) -> String): String = lagSvar(sakService.toString())
}

fun Route.hentSakRoute(sakService: SakService) = Unit

data class Aktør(val navn: String, val krevTilgang: suspend (String) -> Unit)

fun beregn(tall: Int): Int = tall

fun (() -> SakService).tasks(): List<String> = emptyList()

fun lagTasks(lagService: () -> SakService): List<String> = emptyList()

fun behandle(håndter: (SakService.Feil) -> Unit, oppslag: (List<SakService.Feil>) -> Unit) = Unit

fun medLeverandør(bruk: (() -> SakService) -> Unit) = Unit

fun lagParMedLambda(lag: () -> Pair<SakService, (String) -> Unit>) = Unit
