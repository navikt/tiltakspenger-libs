package no.nav.tiltakspenger.libs.httpklient

import java.util.Collections
import java.util.IdentityHashMap

/**
 * Throwable til vanlig logg: klassenavnet og stacktracen fra originalen, men ingen meldinger.
 * Meldinger fra JDK-en, Jackson og tokenprovidere kan sitere URI, request eller respons, og dermed personopplysninger.
 * Årsakskjeden og undertrykte unntak maskeres på samme måte, slik at en `cause` lenger ned ikke lekker det toppnivået skjuler.
 * Den fullstendige throwable-en hører kun hjemme i sikkerlogg.
 *
 * Stacktracen beholdes fordi den er trygg og er det som peker på feilstedet, særlig for feil som oppstår i konsumentens egen mapping ([tryMap]).
 */
internal class MaskertThrowable private constructor(
    original: Throwable,
    besøkt: MutableSet<Throwable>,
) : Throwable("${original.javaClass.name} (melding maskert, se sikkerlogg)") {
    init {
        besøkt += original
        stackTrace = original.stackTrace
        original.cause?.takeIf { it !in besøkt }?.let { initCause(MaskertThrowable(it, besøkt)) }
        original.suppressed.filter { it !in besøkt }.forEach { addSuppressed(MaskertThrowable(it, besøkt)) }
    }

    /** Stacktracen kopieres fra originalen, så det er ingen grunn til å fange en ny. */
    override fun fillInStackTrace(): Throwable = this

    companion object {
        /** Identitetsmengden stopper sykluser i årsakskjeden, som JDK-en ellers bare skriver ut som `[CIRCULAR REFERENCE]`. */
        fun av(original: Throwable): MaskertThrowable =
            MaskertThrowable(original, Collections.newSetFromMap(IdentityHashMap()))
    }
}
