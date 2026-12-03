package no.nav.tiltakspenger.libs.konsist

import com.lemonappdev.konsist.api.container.KoScope

/**
 * En import som bare brukes i KDoc, skal ut.
 * Skriv heller lenken med full sti: `[no.nav.tiltakspenger.libs.periode.Periode]`.
 * ktlint fanger ikke dette, fordi `no-unused-imports` regner en KDoc-lenke som bruk.
 *
 * Regelen flagger en import når navnet (eller aliaset) står i en kommentar, men ikke i koden.
 * ktlint fanger importer som ikke nevnes noe sted.
 * Importer av operatorer som `getValue` og `plus` flagges aldri, fordi de kan brukes implisitt uten at navnet står i koden.
 * Importene leses fra koden etter at kommentarene er skilt ut, så `import a.B // forklaring` sjekkes, mens en utkommentert import ignoreres.
 * Navnet matches også etter punktum, så extensions som `5.seconds` teller som bruk.
 * Innhold i strenger teller som bruk, slik at `"$navn"` og `"${Navn.verdi}"` ikke gir falske brudd, også når malen inneholder en nøstet streng.
 * Kommentarer skilles fra kode tegn for tegn, ikke linje for linje, så en linje som starter med spread-operatoren `*` er kode.
 */
object IngenImportKunForKDoc {

    fun brudd(scope: KoScope): List<String> {
        return scope.kildefiler().flatMap { file ->
            val (kodeMedImporter, kommentarer) = file.text.delIKodeOgKommentarer()
            val importer = kodeMedImporter.lines().mapNotNull { linje -> importRegex.matchEntire(linje.trim()) }
            val kode = kodeMedImporter.utenImportlinjer()
            importer
                .filterNot { import -> import.groupValues[1].endsWith(".*") }
                .filter { import ->
                    val navn = import.groupValues[2].ifEmpty { import.groupValues[1].substringAfterLast('.') }.trim('`')
                    if (navn in operatornavn || navn.matches(komponentRegex)) return@filter false
                    val navnRegex = Regex("""(?<![\p{L}\p{N}_])${Regex.escape(navn)}(?![\p{L}\p{N}_])""")
                    !navnRegex.containsMatchIn(kode) && navnRegex.containsMatchIn(kommentarer)
                }
                .map { import -> "${file.path}: ${import.value.removePrefix("import").trim()}" }
        }
    }

    fun assert(scope: KoScope) = assertIngenBrudd(
        brudd(scope),
        "Ikke importer bare for KDoc. Skriv lenken med full sti, for eksempel [no.nav.tiltakspenger.libs.periode.Periode]. Følgende importer brukes bare i KDoc eller kommentarer.",
    )

    private val operatornavn = setOf(
        "getValue", "setValue", "provideDelegate", "invoke", "get", "set", "contains", "iterator", "next", "hasNext",
        "plus", "minus", "times", "div", "rem", "rangeTo", "rangeUntil", "unaryPlus", "unaryMinus", "not", "inc", "dec",
        "plusAssign", "minusAssign", "timesAssign", "divAssign", "remAssign", "compareTo", "equals",
    )

    private val komponentRegex = Regex("""component\d+""")

    private val importRegex = Regex("""import\s+([\p{L}\p{N}_.`*]+)(?:\s+as\s+([\p{L}\p{N}_`]+))?\s*;?""")

    private fun String.utenImportlinjer(): String =
        lines().filterNot { linje -> linje.trimStart().startsWith("import ") }.joinToString("\n")

    /**
     * Deler teksten i kode og kommentarer.
     * Strenger og tegnliteraler regnes som kode, slik at `//` i en URL eller `'"'` ikke forstyrrer.
     * Blokkommentarer kan nøstes, slik Kotlin tillater.
     */
    private fun String.delIKodeOgKommentarer(): Pair<String, String> {
        val kode = StringBuilder()
        val kommentarer = StringBuilder()
        var i = 0
        while (i < length) {
            val erKommentar = startsWith("//", i) || startsWith("/*", i)
            val slutt = when {
                startsWith("//", i) -> indexOf('\n', i).let { if (it == -1) length else it }
                startsWith("/*", i) -> sluttPåBlokkommentar(i)
                this[i] == '"' || this[i] == '\'' -> sluttPåLiteral(i)
                else -> i + 1
            }
            if (erKommentar) kommentarer.append(this, i, slutt).append('\n') else kode.append(this, i, slutt)
            i = slutt
        }
        return kode.toString() to kommentarer.toString()
    }

    private fun String.sluttPåBlokkommentar(start: Int): Int {
        var dybde = 0
        var i = start
        do {
            when {
                startsWith("/*", i) -> {
                    dybde++
                    i += 2
                }

                startsWith("*/", i) -> {
                    dybde--
                    i += 2
                }

                else -> i++
            }
        } while (dybde > 0 && i < length)
        return i
    }

    /** Finner slutten på en streng, rå streng eller tegnliteral som starter på [start], og hopper over maler som `${"a".b()}`. */
    private fun String.sluttPåLiteral(start: Int): Int {
        val råStreng = startsWith("\"\"\"", start)
        val tegn = this[start] == '\''
        var i = start + if (råStreng) 3 else 1
        while (i < length) {
            i = when {
                råStreng && startsWith("\"\"\"", i) -> return i + 3
                !råStreng && (this[i] == this[start] || this[i] == '\n') -> return i + 1
                !råStreng && this[i] == '\\' -> i + 2
                !tegn && startsWith("\${", i) -> sluttPåMal(i + 2)
                else -> i + 1
            }
        }
        return length
    }

    private fun String.sluttPåMal(start: Int): Int {
        var dybde = 1
        var i = start
        while (i < length) {
            when (this[i]) {
                '"', '\'' -> i = sluttPåLiteral(i)

                '{' -> {
                    dybde++
                    i++
                }

                '}' -> {
                    dybde--
                    i++
                    if (dybde == 0) return i
                }

                else -> i++
            }
        }
        return length
    }
}
