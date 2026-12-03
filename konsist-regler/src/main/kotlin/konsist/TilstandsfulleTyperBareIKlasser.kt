package no.nav.tiltakspenger.libs.konsist

import com.lemonappdev.konsist.api.container.KoScope
import com.lemonappdev.konsist.api.declaration.KoParameterDeclaration
import com.lemonappdev.konsist.api.declaration.type.KoTypeDeclaration

/**
 * Tilstandsfulle typer (tjenester, repoer, klienter, jobber, sesjonsfabrikker og applikasjonskonteksten) lever bare som avhengigheter i klasser som eier dem: `*Service`, `*Repo`, `*Klient`, `*Jobb` og lignende.
 * Klassene kan sende lambdaer videre, men gir aldri selve typen til en fri funksjon, datatype eller funksjonstype.
 * En fri funksjon som tar en tjeneste, er en tjeneste uten navn og uten livssyklus, og en datatype eller lambda som bærer en tjeneste, gjør verdien tilstandsfull og vanskelig å teste.
 *
 * Regelen flagger:
 * - parametre og receiver av tilstandsfull type på frie funksjoner (toppnivå, lokale og i `object` og `companion object`),
 * - konstruktørparametre av tilstandsfull type i `data class` og `value class`,
 * - funksjonstyper som tar en tilstandsfull type, i parametre, receivere, properties, returtyper og typealiaser.
 *
 * Typeargumenter teller med, så `List<SakRepo>` og `Pair<() -> Unit, SakRepo>` er tilstandsfulle, mens nøstede typer som `SakService.Feil` ikke er det.
 * Typene tolkes som et tre, så en funksjonstype flagges bare når en av inndataene er tilstandsfull, også inne i en annen funksjonstype som `((SakService) -> Unit) -> Unit`.
 * Bare konstruktørene til `data class` og `value class` sjekkes; vanlige klasser kan eie tilstandsfulle typer.
 * Lambdaer uten deklarert type, for eksempel `{ kontekst: ApplicationContext -> … }`, fanges ikke.
 *
 * Frie funksjoner med receiver av type [standardReceivereSomEierRuter] er unntatt, fordi Ktor-ruter og -oppsett registreres som extension-funksjoner og regnes som rute-eiere.
 * En type er tilstandsfull når navnet ender på ett av [standardSuffikser] eller [ekstraSuffikser].
 * En lambda som bare leverer en tilstandsfull type, for eksempel `() -> SakService` eller `(() -> SakService) -> Unit`, er lov.
 * Kalleren velger scope, typisk `scopeFromProduction()`, siden testhjelpere gjerne tar en testkontekst.
 */
object TilstandsfulleTyperBareIKlasser {

    val standardSuffikser = setOf("Service", "Repo", "Repository", "Klient", "Client", "Jobb", "SessionFactory", "ApplicationContext")

    val standardReceivereSomEierRuter = setOf("Route", "Routing", "Application")

    fun brudd(
        scope: KoScope,
        unntatteFilstier: Set<String> = emptySet(),
        ekstraSuffikser: Set<String> = emptySet(),
    ): List<String> {
        val suffikser = standardSuffikser + ekstraSuffikser
        fun String.nevnerTilstandsfullType() = split('<', '>', ',', '?', '(', ')', ':', '.', ' ', '\n').any { navn -> suffikser.any { navn.trim().endsWith(it) } }
        fun Type.erTilstandsfull(): Boolean = when (this) {
            is Type.Navn -> suffikser.any { navn.endsWith(it) } || argumenter.any { it.erTilstandsfull() }
            is Type.Funksjon -> false
            is Type.Utolket -> !tekst.contains("->") && tekst.nevnerTilstandsfullType()
        }
        fun Type.harFunksjonstypeMedTilstand(): Boolean = when (this) {
            is Type.Navn -> argumenter.any { it.harFunksjonstypeMedTilstand() }
            is Type.Funksjon -> inn.any { it.erTilstandsfull() } || (inn + ut).any { it.harFunksjonstypeMedTilstand() }
            is Type.Utolket -> tekst.contains("->") && tekst.substringBeforeLast("->").nevnerTilstandsfullType()
        }
        fun KoTypeDeclaration.erTilstandsfull() = Type.fra(text).erTilstandsfull()
        fun String.erFunksjonstypeMedTilstand() = Type.fra(this).harFunksjonstypeMedTilstand()

        return scope.kildefiler()
            .filterNot { file -> unntatteFilstier.any { sti -> file.path.endsWith(sti) } }
            .flatMap { file ->
                val objektfunksjoner = file.objects(includeNested = true).flatMap { it.functions(includeNested = false, includeLocal = true) }
                val frieFunksjoner = (file.functions(includeNested = false, includeLocal = true) + objektfunksjoner)
                    .filterNot { funksjon -> funksjon.receiverType?.name?.removeSuffix("?") in standardReceivereSomEierRuter }
                val friFunksjonBrudd = frieFunksjoner.flatMap { funksjon ->
                    val receiver = funksjon.receiverType?.takeIf { it.erTilstandsfull() }
                        ?.let { "${funksjon.location}: den frie funksjonen `${funksjon.name}` har receiver av tilstandsfull type `${it.name}`" }
                    val parametre = funksjon.parameters.filter { it.type.erTilstandsfull() }
                        .map { "${it.location}: den frie funksjonen `${funksjon.name}` tar `${it.name}: ${it.type.name}`" }
                    listOfNotNull(receiver) + parametre
                }
                val datatypeBrudd = file.classes(includeNested = true, includeLocal = true)
                    .filter { klasse -> klasse.hasDataModifier || klasse.hasValueModifier }
                    .flatMap { klasse -> klasse.primaryConstructor?.parameters.orEmpty().filter { it.type.erTilstandsfull() }.map { klasse.name to it } }
                    .map { (klassenavn, parameter) -> "${parameter.location}: datatypen `$klassenavn` bærer `${parameter.name}: ${parameter.type.name}`" }
                val alleParametre: List<KoParameterDeclaration> =
                    file.functions(includeNested = true, includeLocal = true).flatMap { it.parameters } +
                        file.classes(includeNested = true, includeLocal = true).flatMap { klasse -> klasse.constructors.flatMap { it.parameters.orEmpty() } }
                val funksjonstypeBrudd = alleParametre.filter { it.type.text.erFunksjonstypeMedTilstand() }
                    .map { "${it.location}: funksjonstypen til `${it.name}` tar en tilstandsfull type: `${it.type.text}`" } +
                    file.properties(includeNested = true).filter { it.type?.text?.erFunksjonstypeMedTilstand() == true }
                        .map { "${it.location}: funksjonstypen til `${it.name}` tar en tilstandsfull type: `${it.type?.text}`" } +
                    file.functions(includeNested = true, includeLocal = true).filter { it.receiverType?.text?.erFunksjonstypeMedTilstand() == true }
                        .map { "${it.location}: receiveren til `${it.name}` tar en tilstandsfull type: `${it.receiverType?.text}`" } +
                    file.functions(includeNested = true, includeLocal = true).filter { it.returnType?.text?.erFunksjonstypeMedTilstand() == true }
                        .map { "${it.location}: returtypen til `${it.name}` tar en tilstandsfull type: `${it.returnType?.text}`" } +
                    file.typeAliases.filter { it.type.text.erFunksjonstypeMedTilstand() }
                        .map { "${it.location}: typealiaset `${it.name}` tar en tilstandsfull type: `${it.type.text}`" }
                friFunksjonBrudd + datatypeBrudd + funksjonstypeBrudd
            }
            .distinct()
    }

    fun assert(
        scope: KoScope,
        unntatteFilstier: Set<String> = emptySet(),
        ekstraSuffikser: Set<String> = emptySet(),
    ) = assertIngenBrudd(
        brudd(scope, unntatteFilstier, ekstraSuffikser),
        "Tjenester, repoer, klienter, jobber og applikasjonskonteksten gis bare til klassene som eier dem, aldri til frie funksjoner, datatyper eller funksjonstyper; send heller en lambda fra klassen.",
    )
}

/**
 * Et forenklet typetre: et navn med typeargumenter, eller en funksjonstype der receiver og parametre er inndata.
 * En tekst som ikke kan tolkes, blir [Utolket] og sjekkes grovt på navnene den inneholder, så et brudd ikke forsvinner i stillhet.
 */
private sealed interface Type {
    data class Navn(val navn: String, val argumenter: List<Type>) : Type
    data class Funksjon(val inn: List<Type>, val ut: Type) : Type
    data class Utolket(val tekst: String) : Type

    companion object {
        fun fra(tekst: String): Type = TypeTolker(tekst).tolk() ?: Utolket(tekst)
    }
}

private class TypeTolker(private val tekst: String) {
    private var i = 0

    fun tolk(): Type? = try {
        type().takeIf {
            hoppOverMellomrom()
            i == tekst.length
        }
    } catch (_: IllegalStateException) {
        null
    }

    private fun type(): Type {
        hoppOverModifikatorer()
        val grunntype = if (ser("(")) {
            val elementer = parenteser()
            if (ser("->")) {
                i += 2
                return Type.Funksjon(elementer, type())
            }
            elementer.singleOrNull() ?: error("Tom parentes i $tekst")
        } else {
            navn()
        }
        while (ser("?")) i++
        if (ser(".(")) {
            i++
            val parametre = parenteser()
            check(ser("->")) { "Mangler -> etter receiver i $tekst" }
            i += 2
            return Type.Funksjon(listOf(grunntype) + parametre, type())
        }
        return grunntype
    }

    private fun parenteser(): List<Type> {
        check(ser("(")) { "Mangler ( i $tekst" }
        i++
        val elementer = mutableListOf<Type>()
        while (!ser(")")) {
            hoppOverParameternavn()
            elementer += type()
            if (ser(",")) i++
        }
        i++
        return elementer
    }

    private fun navn(): Type.Navn {
        val ledd = mutableListOf<String>()
        val argumenter = mutableListOf<Type>()
        do {
            if (ledd.isNotEmpty()) i++
            ledd += identifikator()
            if (ser("<")) argumenter += typeargumenter()
        } while (ser(".") && !ser(".("))
        return Type.Navn(ledd.joinToString("."), argumenter)
    }

    private fun typeargumenter(): List<Type> {
        i++
        val argumenter = mutableListOf<Type>()
        while (!ser(">")) {
            if (ser("*")) {
                i++
            } else {
                hoppOverVarians()
                argumenter += type()
            }
            if (ser(",")) i++
        }
        i++
        return argumenter
    }

    private fun hoppOverModifikatorer() {
        while (true) {
            hoppOverMellomrom()
            when {
                ser("@") -> {
                    i++
                    identifikator()
                    while (ser(".")) {
                        i++
                        identifikator()
                    }
                    if (tekst.startsWith("(", i)) hoppOverBalansertParentes()
                }

                ordFølger("suspend") -> i += "suspend".length

                else -> return
            }
        }
    }

    private fun hoppOverVarians() {
        hoppOverMellomrom()
        val ord = listOf("in", "out").firstOrNull { ordFølger(it) } ?: return
        val lagret = i
        i += ord.length
        if (ser(",") || ser(">") || ser("?") || ser(".") || ser("<")) i = lagret
    }

    private fun hoppOverParameternavn() {
        val lagret = i
        hoppOverMellomrom()
        if (i < tekst.length && tekst[i].erIdentifikatortegn()) {
            identifikator()
            if (ser(":") && !ser("::")) {
                i++
                return
            }
        }
        i = lagret
    }

    private fun hoppOverBalansertParentes() {
        var dybde = 0
        do {
            when (tekst.getOrNull(i) ?: error("Ubalansert parentes i $tekst")) {
                '(' -> dybde++
                ')' -> dybde--
            }
            i++
        } while (dybde > 0)
    }

    private fun identifikator(): String {
        hoppOverMellomrom()
        val start = i
        while (i < tekst.length && tekst[i].erIdentifikatortegn()) i++
        check(i > start) { "Forventet et navn på posisjon $start i $tekst" }
        return tekst.substring(start, i)
    }

    private fun ordFølger(ord: String): Boolean =
        tekst.startsWith(ord, i) && tekst.getOrNull(i + ord.length)?.erIdentifikatortegn() != true

    private fun ser(tegn: String): Boolean {
        hoppOverMellomrom()
        return tekst.startsWith(tegn, i)
    }

    private fun hoppOverMellomrom() {
        while (i < tekst.length) {
            i = when {
                tekst[i].isWhitespace() -> i + 1
                tekst.startsWith("//", i) -> tekst.indexOf('\n', i).let { if (it == -1) tekst.length else it }
                tekst.startsWith("/*", i) -> tekst.indexOf("*/", i + 2).let { if (it == -1) error("Uavsluttet kommentar i $tekst") else it + 2 }
                else -> return
            }
        }
    }

    private fun Char.erIdentifikatortegn() = isLetterOrDigit() || this == '_' || this == '`'
}
