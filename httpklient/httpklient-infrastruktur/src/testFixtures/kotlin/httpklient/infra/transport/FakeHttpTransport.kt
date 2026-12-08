package no.nav.tiltakspenger.libs.httpklient.infra.transport

import no.nav.tiltakspenger.libs.json.serialize
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpRequest
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Kø-basert [HttpTransport] for tester: svarer med responser og exceptions lagt i kø og tar opp kallene den mottar.
 *
 * Faken emulerer ingenting: den byttes inn som transport på en ekte [no.nav.tiltakspenger.libs.httpklient.infra.HttpKlient], slik at hele den reelle pipelinen kjører i test — auth-materialisering, retry-gates, statusregler, Jackson-deserialisering, metadata og maskering.
 * En 500-respons i køen gir derfor automatisk `Left(UventetStatus)` fordi produksjonens statusregel evalueres, og en DTO med ødelagte annotasjoner feiler i test akkurat som i produksjon.
 *
 * Kontrakt: ren FIFO — svarene konsumeres i rekkefølgen de ble lagt i kø uavhengig av URI (bevisst; parallelle kall mot samme fake gir nondeterministisk tildeling og skal heller bruke én klient/fake per mål).
 * Tom kø kaster [AssertionError] med metode og URI, slik at et manglende testoppsett feiler høylytt i stedet for å gi en tilfeldig defaultverdi.
 * Merk at retry/skip-cache-retry konsumerer ett svar fra køen per forsøk — en test med `Retry.Fast(maksForsøk = 2)` må legge to svar i køen for å teste begge forsøkene.
 * Trådsikker: kø og opptak beskyttes av [lock], så faken kan deles mellom coroutines i en test (jf. at [no.nav.tiltakspenger.libs.httpklient.infra.HttpKlient] selv kan brukes parallelt).
 *
 * Simulér transportfeil med [leggIKøException] og JDK-exceptions (`HttpTimeoutException` → [no.nav.tiltakspenger.libs.httpklient.HttpKlientError.Timeout], `IOException` → [no.nav.tiltakspenger.libs.httpklient.HttpKlientError.NetworkError]).
 * Ikke bruk `CancellationException` til dette — den fanges bevisst ikke av pipelinen (se kontrakten på [HttpTransport]).
 */
class FakeHttpTransport(
    private val leseTimeout: Duration = 5.seconds,
) : HttpTransport {
    /** Faken kobler ikke opp noe, så det finnes ingen oppkoblings-grense å rapportere. */
    override val connectTimeout: Duration? = null

    private val lock = Any()
    private val kø = ArrayDeque<KøSvar>()
    private val mutableMottatteKall = mutableListOf<MottattKall>()

    /** Kallene transporten har mottatt, i mottatt rekkefølge, med ferdig materialiserte headere (inkl. `Authorization` fra pipelinen). */
    val mottatteKall: List<MottattKall> get() = synchronized(lock) { mutableMottatteKall.toList() }

    fun reset() {
        synchronized(lock) {
            kø.clear()
            mutableMottatteKall.clear()
        }
    }

    override fun close() = Unit

    /**
     * Ett mottatt kall: den ferdig bygde [request]en fra pipelinen, pluss request-bodyen lest til bytes ved mottak.
     * [bodyBytes] er tom for kall uten body (GET).
     */
    class MottattKall(
        val request: HttpRequest,
        val bodyBytes: ByteArray,
    ) {
        val metode: String get() = request.method()
        val uri: URI get() = request.uri()
        val bodyTekst: String get() = bodyBytes.toString(Charsets.UTF_8)
    }

    /**
     * Legger en JSON-respons i kø ved å serialisere [dto] med felles objectMapper til ekte bytes.
     * Responsen går gjennom produksjonens Jackson-deserialisering i testen — annotasjonsfeil og form-avvik fanges dermed for ekte.
     */
    fun leggIKøJson(dto: Any, statusCode: Int = 200) {
        require(dto !is String) { "Bruk leggIKøJson(json: String) for ferdig JSON — denne overloaden serialiserer DTO-er." }
        leggIKøBytes(serialize(dto).toByteArray(), contentType = "application/json", statusCode = statusCode)
    }

    /** Legger en ferdig JSON-streng i kø som sendes verbatim som respons-body. */
    fun leggIKøJson(json: String, statusCode: Int = 200) {
        leggIKøBytes(json.toByteArray(), contentType = "application/json", statusCode = statusCode)
    }

    /** Legger en respons med gitt status og tekst-body i kø — typisk feilstatuser (`500`, `403` med feil-body osv.). */
    fun leggIKøStatus(statusCode: Int, body: String = "", contentType: String = "application/json") {
        leggIKøBytes(body.toByteArray(), contentType = contentType, statusCode = statusCode)
    }

    /** Legger en binær respons (f.eks. en PDF) i kø. */
    fun leggIKøBytes(bytes: ByteArray, contentType: String, statusCode: Int = 200) {
        leggIKø(
            TransportRespons(
                statusCode = statusCode,
                headere = mapOf("Content-Type" to listOf(contentType)),
                body = bytes,
            ),
        )
    }

    /** Legger en respons uten body og uten `Content-Type` (typisk `204`) i kø. */
    fun leggIKøTomRespons(statusCode: Int = 204) {
        leggIKø(TransportRespons(statusCode = statusCode, headere = emptyMap(), body = ByteArray(0)))
    }

    /** Legger en vilkårlig [TransportRespons] i kø for full kontroll over status, headere og bytes. */
    fun leggIKø(respons: TransportRespons) {
        synchronized(lock) { kø += KøSvar.Respons(respons) }
    }

    /** Legger en exception i kø som kastes fra transporten — pipelinen mapper den til [no.nav.tiltakspenger.libs.httpklient.HttpKlientError.Timeout]/[no.nav.tiltakspenger.libs.httpklient.HttpKlientError.NetworkError]. */
    fun leggIKøException(throwable: Throwable) {
        synchronized(lock) { kø += KøSvar.Exception(throwable) }
    }

    /**
     * Legger samme feilstatus i kø for hvert forsøk klienten kommer til å gjøre.
     * En klient med `Retry.Fast(maksForsøk = 4)` henter sitt eget svar fra køen per forsøk, så én feilstatus i køen ville gitt «mangler svar i køen» på forsøk to.
     * [maksForsøk] må matche klientens egen retry-konfigurasjon.
     */
    fun leggIKøStatusForAlleForsøk(statusCode: Int, body: String = "", contentType: String = "application/json", maksForsøk: Int = 4) {
        repeat(maksForsøk) { leggIKøStatus(statusCode, body, contentType) }
    }

    /** Legger samme transport-exception i kø for hvert forsøk, av samme grunn som [leggIKøStatusForAlleForsøk]. */
    fun leggIKøExceptionForAlleForsøk(throwable: Throwable, maksForsøk: Int = 4) {
        repeat(maksForsøk) { leggIKøException(throwable) }
    }

    override suspend fun send(request: HttpRequest): TransportRespons {
        // Bodyen leses utenfor låsen (kan blokkere kort), men opptak + uttak av svar skjer atomisk under låsen.
        val bodyBytes = lesBodyBytes(request)
        val svar = synchronized(lock) {
            mutableMottatteKall += MottattKall(request, bodyBytes)
            kø.removeFirstOrNull()
        } ?: throw AssertionError("FakeHttpTransport mangler svar i køen for ${request.method()} ${request.uri()}")
        return when (svar) {
            is KøSvar.Respons -> svar.respons
            is KøSvar.Exception -> throw svar.throwable
        }
    }

    private sealed interface KøSvar {
        data class Respons(val respons: TransportRespons) : KøSvar

        data class Exception(val throwable: Throwable) : KøSvar
    }

    /**
     * Leser requestens `BodyPublisher` til bytes via en [Flow.Subscriber] som samler ByteBuffers.
     * JDK-ens publishers (`ofByteArray`/`noBody`) leverer synkront ved subscribe, men vi venter med timeout for å være robuste mot andre implementasjoner.
     */
    private fun lesBodyBytes(request: HttpRequest): ByteArray {
        val publisher = request.bodyPublisher().orElse(null) ?: return ByteArray(0)
        if (publisher.contentLength() == 0L) return ByteArray(0)
        val buffer = ByteArrayOutputStream()
        val ferdig = CountDownLatch(1)
        var feil: Throwable? = null
        publisher.subscribe(
            object : Flow.Subscriber<ByteBuffer> {
                override fun onSubscribe(subscription: Flow.Subscription) = subscription.request(Long.MAX_VALUE)

                override fun onNext(item: ByteBuffer) {
                    val bytes = ByteArray(item.remaining())
                    item.get(bytes)
                    buffer.write(bytes)
                }

                override fun onError(throwable: Throwable) {
                    feil = throwable
                    ferdig.countDown()
                }

                override fun onComplete() = ferdig.countDown()
            },
        )
        if (!ferdig.await(leseTimeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)) {
            throw AssertionError("Timeout ved lesing av request-body i FakeHttpTransport for ${request.method()} ${request.uri()}")
        }
        val feilUnderLesing = feil
        if (feilUnderLesing != null) {
            throw AssertionError("Klarte ikke å lese request-body i FakeHttpTransport for ${request.method()} ${request.uri()}", feilUnderLesing)
        }
        return buffer.toByteArray()
    }
}
