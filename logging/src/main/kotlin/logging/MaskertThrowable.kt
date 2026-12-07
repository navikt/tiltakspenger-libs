package no.nav.tiltakspenger.libs.logging

import java.util.Collections
import java.util.IdentityHashMap

/**
 * Throwable til vanlig logg: klassenavnet og stacktracen fra originalen, men ingen meldinger.
 * Meldinger fra JDK-en, Jackson og tokenprovidere kan sitere URI, request eller respons, og dermed personopplysninger.
 * Den fullstendige throwable-en hører kun hjemme i [Sikkerlogg].
 *
 * Lages med [maskert], som også maskerer årsakskjeden og undertrykte unntak.
 * Konstruktøren setter bare meldingen, og er `internal` slik at ingen kan lage en uten stacktrace og årsakskjede.
 */
class MaskertThrowable internal constructor(originalKlasse: String) : Throwable("$originalKlasse (melding maskert, se sikkerlogg)") {
    /** Stacktracen kopieres fra originalen i [maskert], så det er ingen grunn til å fange en ny. */
    override fun fillInStackTrace(): Throwable = this
}

/**
 * Masker throwable-en for vanlig logg, f.eks. `logger.error(throwable.maskert()) { "..." }`.
 * Årsakskjeden og undertrykte unntak maskeres på samme måte, slik at en `cause` lenger ned ikke lekker det toppnivået skjuler.
 * Stacktracen beholdes fordi den er trygg og er det som peker på feilstedet.
 * En throwable som allerede er maskert, returneres uendret.
 */
fun Throwable.maskert(): MaskertThrowable = maskert(Collections.newSetFromMap(IdentityHashMap()))

/** [besøkt] er en identitetsmengde som stopper sykluser i årsakskjeden, som JDK-en ellers bare skriver ut som `[CIRCULAR REFERENCE]`. */
private fun Throwable.maskert(besøkt: MutableSet<Throwable>): MaskertThrowable {
    if (this is MaskertThrowable) return this
    besøkt += this
    val maskert = MaskertThrowable(javaClass.name)
    maskert.stackTrace = stackTrace
    cause?.takeUnless { it in besøkt }?.let { maskert.initCause(it.maskert(besøkt)) }
    suppressed.filterNot { it in besøkt }.forEach { maskert.addSuppressed(it.maskert(besøkt)) }
    return maskert
}
