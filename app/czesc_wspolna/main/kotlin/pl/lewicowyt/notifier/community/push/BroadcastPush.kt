package pl.lewicowyt.notifier.community.push

import android.content.Context
import android.os.PowerManager
import android.util.Log
import java.io.IOException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject
import pl.lewicowyt.notifier.AppGraph
import pl.lewicowyt.notifier.community.COMMUNITY_USER_AGENT
import pl.lewicowyt.notifier.community.CommunityDelivery
import pl.lewicowyt.notifier.messaging.NewVideoWorker
import pl.lewicowyt.notifier.messaging.ServerNotificationHandler
import pl.lewicowyt.notifier.bestEffort

/**
 * Wspólny kanał (1.9.1, protokół LEP v2): JEDNA podpisana wiadomość o nowym filmie dla wszystkich, odbierana PRZEZ TOR od relaya .onion.
 *  - relay i serwer nie znają aplikacji (brak rejestracji, adresu, klucza użytkownika),
 *  - wiadomość przyjmujemy tylko z poprawnym podpisem Ed25519 klucza serwera z manifestu ([Ed25519Verify]),
 *  - kursor (`seq`) nadaje serwer, więc jest ważny na każdym relayu z listy; relay wybieramy losowo i trzymamy się go do awarii,
 *  - `resync` (długa przerwa): aplikacja sama sprawdza YouTube, a kursor bierze WYŁĄCZNIE z podpisanego `tip` i zapisuje go dopiero
 *    po udanym sprawdzeniu (złośliwy relay nie przestawi kursora w przyszłość). Cofnięcie kursora (serwer odtworzony z kopii, kursor
 *    „zatruty") przyjmujemy tylko z tipa NOWSZEGO niż ostatnia przyjęta wiadomość — stary tip nie cofnie kursora ([cursorAfterTip]),
 *  - nieudana obsługa wiadomości kończy bieżące połączenie: kolejna wiadomość nie może przesunąć kursora ponad nieobsłużoną,
 *  - luka w numeracji (relay pominął wiadomość) uruchamia własne sprawdzenie YouTube i serwera, zanim kursor pójdzie dalej.
 * Stan w SharedPreferences `broadcast_push`.
 */
object BroadcastPush {
    private const val TAG = "BroadcastPush"
    private const val PREFS = "broadcast_push"
    private const val DOMAIN = "lewicowyt/broadcast/v1\n"
    internal const val MAX_LINE = 16 * 1024
    private const val POLL_TIMEOUT_S = 90L
    private const val FAILOVER_AFTER = 3
    private const val WAKE_LOCK_MAX_MS = 10L * 60 * 1000
    private const val ONION_CONNECT_TIMEOUT_S = 60L
    internal const val SILENT_SYNC_MIN_INTERVAL_MS = 10L * 60 * 1000
    /** Zapas na różnicę zegarów serwera i telefonu przy ocenie, czy wcześniejsze odświeżenie objęło daną wiadomość. */
    internal const val SILENT_SYNC_CLOCK_MARGIN_MS = 60_000L
    private val JITTER = java.security.SecureRandom()
    /** Strumień, który działał co najmniej tyle, a potem się zerwał, to zwykłe zerwanie (zasięg, przebudowa obwodu) — nie awaria relaya. */
    private const val HEALTHY_STREAM_MS = 60_000L
    /** Ile podpisany czas wiadomości może wyprzedzać zegar telefonu (różnice zegarów), zanim wiadomość odrzucimy. */
    private const val MAX_CLOCK_SKEW_MS = 10L * 60 * 1000
    /** Starsze wiadomości (np. zaległe po przerwie) nie dają powiadomień — trafiają do Historii cichym odświeżeniem. */
    internal const val MAX_NOTIFY_AGE_MS = 6L * 60 * 60 * 1000

    data class Config(
        val serverId: String,
        val relays: List<String>,
        val streamPath: String,
        val pollPath: String,
        val keys: Map<String, String>,
        val heartbeatSec: Int,
    )

    /**
     * Zweryfikowana wiadomość: nowy film (channelId + videoId) albo — gdy [content] — „nowa treść serwera” (`k:"content"`,
     * np. ogłoszenie operatora; bez filmu, channelId/videoId puste): aplikacja odświeża serwer i pokazuje powiadomienia o nowościach.
     */
    data class Message(val seq: Long, val ts: Long, val channelId: String, val videoId: String, val content: Boolean = false)

    private fun p(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // --- konfiguracja ------------------------------------------------------------------------------------------------
    fun configure(c: Context, serverId: String, d: CommunityDelivery) {
        val json = JSONObject()
            .put("relays", JSONArray(d.relays))
            .put("stream", d.streamPath)
            .put("poll", d.pollPath)
            .put("keys", JSONObject(d.keys as Map<*, *>))
            .put("hb", d.heartbeatSec)
        val previousKeys = config(c, serverId)?.keys?.values?.toSet().orEmpty()
        p(c).edit().apply {
            putString("cfg_$serverId", json.toString())
            // Całkowicie nowy zestaw kluczy: numeracja starego klucza nic już nie znaczy, zaczynamy od podpisanego resync.
            if (signingKeysReplaced(previousKeys, d.keys.values.toSet())) {
                remove("cursor_$serverId")
                remove("cursor_ts_$serverId")
            }
        }.apply()
    }

    fun config(c: Context, serverId: String): Config? {
        val raw = p(c).getString("cfg_$serverId", null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            val relays = o.getJSONArray("relays").let { a -> (0 until a.length()).map { a.getString(it) } }
            val keysObj = o.getJSONObject("keys")
            val keys = keysObj.keys().asSequence().associateWith { keysObj.getString(it) }
            if (relays.isEmpty() || keys.isEmpty()) null
            else Config(serverId, relays, o.getString("stream"), o.getString("poll"), keys, o.optInt("hb", 210))
        }.getOrNull()
    }

    fun servers(c: Context): List<Config> =
        p(c).all.keys.filter { it.startsWith("cfg_") }.mapNotNull { config(c, it.removePrefix("cfg_")) }

    fun hasAny(c: Context): Boolean = p(c).all.keys.any { it.startsWith("cfg_") }

    /** Zostawia konfigurację tylko dla podanych serwerów (kursor też kasujemy — powrót do kanału zaczyna od resync). */
    fun retainOnly(c: Context, serverIds: Set<String>) {
        val prefs = p(c)
        val drop = prefs.all.keys.filter { it.startsWith("cfg_") }.map { it.removePrefix("cfg_") }.filter { it !in serverIds }
        if (drop.isEmpty()) return
        prefs.edit().apply { drop.forEach { remove("cfg_$it"); remove("cursor_$it"); remove("cursor_ts_$it"); remove("relay_$it") } }.apply()
    }

    fun clearAll(c: Context) { cancelAll(); p(c).edit().clear().apply() }

    /** Serwer wyłączony / zdjęty (unregisterServer): konfiguracja, kursor i wybór relaya znikają, strumień jest przerywany. */
    fun forget(c: Context, serverId: String) {
        p(c).edit().remove("cfg_$serverId").remove("cursor_$serverId").remove("cursor_ts_$serverId").remove("relay_$serverId").apply()
        activeCalls[serverId]?.cancel()
        failures.remove(serverId)
    }

    /** „Nowa tożsamość Tor": nowe obwody dla strumieni (SIGNAL NEWNYM nie zamyka otwartych) i ponowne losowanie relaya. */
    fun newIdentity(c: Context) {
        val prefs = p(c)
        prefs.edit().apply { prefs.all.keys.filter { it.startsWith("relay_") }.forEach { remove(it) } }.apply()
        cancelAll()
    }

    fun cursor(c: Context, serverId: String): Long = p(c).getLong("cursor_$serverId", 0L)
    private fun cursorTs(c: Context, serverId: String): Long = p(c).getLong("cursor_ts_$serverId", 0L)

    /**
     * Zapisuje kursor i podpisany czas jego wiadomości. Audyt WYS-03: czas zapisujemy BEZ przycinania do zegara telefonu —
     * tip porównujemy z nim w tym samym (serwerowym) zegarze, więc spóźniony zegar telefonu nie pozwoli relayowi cofnąć
     * kursora starszym tipem. Wiadomości z czasem z dalekiej przyszłości odrzuca verifyEnvelope.
     */
    private fun setCursor(c: Context, serverId: String, value: Long, signedTs: Long) {
        p(c).edit().apply {
            putLong("cursor_$serverId", value)
            if (signedTs > 0) putLong("cursor_ts_$serverId", signedTs)
        }.apply()
    }

    /** Relay tego urządzenia: wylosowany raz z listy i trzymany do awarii (ruch rozkłada się po równo między relaye). */
    fun relayFor(c: Context, cfg: Config): String {
        val saved = p(c).getString("relay_${cfg.serverId}", null)
        if (saved != null && saved in cfg.relays) return saved
        val pick = cfg.relays.random()
        p(c).edit().putString("relay_${cfg.serverId}", pick).apply()
        return pick
    }

    private val failures = ConcurrentHashMap<String, Int>()

    /** Po FAILOVER_AFTER kolejnych porażkach przechodzimy na inny relay z listy (jeśli jest). */
    fun noteResult(c: Context, cfg: Config, ok: Boolean) {
        if (ok) { failures.remove(cfg.serverId); return }
        val n = (failures[cfg.serverId] ?: 0) + 1
        failures[cfg.serverId] = n
        if (n >= FAILOVER_AFTER && cfg.relays.size > 1) {
            val current = relayFor(c, cfg)
            val next = cfg.relays.filter { it != current }.random()
            p(c).edit().putString("relay_${cfg.serverId}", next).apply()
            failures.remove(cfg.serverId)
        }
    }

    // --- weryfikacja (czysta logika, testowana jednostkowo) -----------------------------------------------------------
    /** Koperta { m, k, s } -> zweryfikowana wiadomość albo null (zły podpis, nieznany klucz, złe pola). */
    fun verifyEnvelope(json: String, keys: Map<String, String>): Message? = runCatching {
        val env = JSONObject(json)
        val m = env.getString("m")
        if (m.length > 2048) return null
        val pub = keys[env.getString("k")] ?: return null
        val sig = Base64.getDecoder().decode(env.getString("s"))
        val ok = Ed25519Verify.verify(Base64.getDecoder().decode(pub), (DOMAIN + m).toByteArray(Charsets.UTF_8), sig)
        if (!ok) return null
        val o = JSONObject(m)
        val seq = o.getLong("seq")
        // czas z dalekiej przyszłości (zły zegar serwera albo zatruta wiadomość) zablokowałby późniejsze tipy
        if (o.optLong("ts", 0L) > System.currentTimeMillis() + MAX_CLOCK_SKEW_MS) return null
        if (o.optString("k") == "content") return if (seq > 0) Message(seq, o.optLong("ts", 0L), "", "", content = true) else null
        val c = o.getString("c")
        val v = o.getString("vid")
        if (seq <= 0 || !CHANNEL_RE.matches(c) || !VIDEO_RE.matches(v)) return null
        Message(seq, o.optLong("ts", 0L), c, v)
    }.getOrNull()

    /** Zdarzenie SSE złożone z linii (`event:`, `id:`, `data:`), puste linie kończą zdarzenie; komentarze (`:`) pomijamy. */
    data class SseEvent(val type: String, val id: String?, val data: String)

    /** Relay przekroczył limit rozmiaru linii albo zdarzenia SSE — połączenie jest przerywane jako awaria relaya. */
    internal class SseLimitExceededException(message: String) : IOException(message)

    /**
     * Czyta jedną linię SSE, buforując co najwyżej [maxBytes] + 1 bajtów. `readUtf8Line()` trzymałoby w pamięci całą linię,
     * zanim dałoby się sprawdzić jej długość. null = koniec strumienia.
     */
    internal fun readBoundedLine(source: BufferedSource, maxBytes: Int): String? {
        if (source.exhausted()) return null
        val limit = maxBytes.toLong()
        val newline = source.indexOf('\n'.code.toByte(), 0L, limit + 1)
        val line = when {
            newline >= 0 -> source.readUtf8(newline).also { source.skip(1) }
            source.request(limit + 1) -> throw SseLimitExceededException("linia SSE przekracza limit")
            else -> source.readUtf8() // ostatnia linia bez znaku końca
        }
        return line.removeSuffix("\r")
    }

    class SseParser(private val maxDataChars: Int = MAX_LINE) {
        private var type = "message"
        private var id: String? = null
        private val data = StringBuilder()

        /** Podaj linię bez znaku końca; zwraca kompletne zdarzenie przy pustej linii. */
        fun feed(line: String): SseEvent? {
            if (line.isEmpty()) {
                if (data.isEmpty()) { type = "message"; id = null; return null }
                val ev = SseEvent(type, id, data.toString())
                type = "message"; id = null; data.setLength(0)
                return ev
            }
            if (line.startsWith(":")) return null
            val colon = line.indexOf(':')
            val field = if (colon < 0) line else line.substring(0, colon)
            val value = if (colon < 0) "" else line.substring(colon + 1).removePrefix(" ")
            when (field) {
                "event" -> type = value
                "id" -> id = value
                "data" -> {
                    if (data.length + value.length + 1 > maxDataChars) throw SseLimitExceededException("zdarzenie SSE przekracza limit")
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(value)
                }
            }
            return null
        }
    }

    // --- odbiór -------------------------------------------------------------------------------------------------------
    private val activeCalls = ConcurrentHashMap<String, Call>()
    // W-13: blokada per serwer — długie ciche odświeżenie jednego serwera nie wstrzymuje wiadomości pozostałych
    private val handling = ConcurrentHashMap<String, Mutex>()

    /** Przerywa wszystkie strumienie (zmiana sieci) — pętla usługi połączy się od nowa. */
    fun cancelAll() { activeCalls.values.forEach { it.cancel() } }

    // Klienty pochodne budujemy raz na klienta bazowego (jak T-11 / EmbeddedPush.clientFor) — dzielą pulę połączeń i dispatcher.
    private val derivedClients = ConcurrentHashMap<String, Pair<OkHttpClient, OkHttpClient>>()
    private fun derived(base: OkHttpClient, key: String, tune: (OkHttpClient.Builder) -> OkHttpClient.Builder): OkHttpClient {
        derivedClients[key]?.let { (b, cl) -> if (b === base) return cl }
        val cl = tune(base.newBuilder()).build()
        derivedClients[key] = base to cl
        return cl
    }

    private suspend fun torClient(c: Context): OkHttpClient? =
        CommunityTorClient.get(c) ?: if (CommunityTorClient.prepare(c)) CommunityTorClient.get(c) else null

    /**
     * Strumień SSE (tryb natychmiastowy). Trwa, dopóki relay go trzyma; kończy się na zerwaniu albo przerwaniu.
     * Zwraca [EmbeddedPush.Poll] — pętla usługi używa tej samej polityki ponowień co dla LEP v1.
     */
    suspend fun stream(c: Context, cfg: Config): EmbeddedPush.Poll {
        val base = torClient(c) ?: return EmbeddedPush.Poll.Failed // Tor obowiązkowy: bez niego nie łączymy się wcale
        val client = derived(base, "s${cfg.heartbeatSec}") {
            it.connectTimeout(ONION_CONNECT_TIMEOUT_S, TimeUnit.SECONDS) // .onion: deskryptor + rendezvous w trakcie SOCKS CONNECT
                .readTimeout(cfg.heartbeatSec + 50L, TimeUnit.SECONDS) // brak nawet sygnału :ka = martwe połączenie
                .callTimeout(0, TimeUnit.SECONDS)
        }
        val relay = relayFor(c, cfg)
        val req = Request.Builder()
            .url("$relay${cfg.streamPath}?after=${cursor(c, cfg.serverId)}")
            .header("User-Agent", COMMUNITY_USER_AGENT)
            .header("Accept", "text/event-stream")
            .build()
        val call = client.newCall(req)
        activeCalls[cfg.serverId] = call
        var received = 0
        var connectedAt = 0L
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) return EmbeddedPush.Poll.Failed
                connectedAt = System.currentTimeMillis()
                // Audyt WYS-03: sam nagłówek 200 nie świadczy o zdrowym relayu — relay, który od razu zamyka strumień
                // (albo zrywa go błędem), zerowałby licznik porażek i nigdy nie dopuścił do przełączenia na inny relay.
                // Licznik zerujemy dopiero po poprawnym zdarzeniu albo po dłuższym, zdrowym strumieniu.
                var healthyNoted = false
                val source = resp.body.source()
                val parser = SseParser()
                while (true) {
                    val line = readBoundedLine(source, MAX_LINE) ?: break
                    val ev = parser.feed(line) ?: continue
                    val handled = handleEvent(c, cfg, ev)
                    received += handled.accepted
                    if (!healthyNoted && handled.accepted > 0) { noteResult(c, cfg, true); healthyNoted = true }
                    // kursor stoi na nieobsłużonej wiadomości — łączymy się od niego ponownie, zanim przyjdzie kolejna
                    if (handled.retry) return EmbeddedPush.Poll.Deferred
                }
            }
            // koniec strumienia: krótki strumień bez żadnej wiadomości to awaria relaya, nie zwykła przerwa
            if (received == 0 && System.currentTimeMillis() - connectedAt < HEALTHY_STREAM_MS) return EmbeddedPush.Poll.Failed
            noteResult(c, cfg, true)
            return EmbeddedPush.Poll.Ok(cursor(c, cfg.serverId), received)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SseLimitExceededException) {
            return EmbeddedPush.Poll.Failed
        } catch (e: Exception) {
            if (call.isCanceled()) return EmbeddedPush.Poll.Interrupted
            // zerwanie po dłuższym działaniu = zwykła przerwa, wznawiamy od razu bez kary i bez zmiany relaya
            if (connectedAt > 0 && System.currentTimeMillis() - connectedAt >= HEALTHY_STREAM_MS) {
                noteResult(c, cfg, true)
                return EmbeddedPush.Poll.Ok(cursor(c, cfg.serverId), received)
            }
            return EmbeddedPush.Poll.Failed
        } finally {
            activeCalls.remove(cfg.serverId, call)
        }
    }

    /** Jednorazowe pobranie (tryb oszczędny / siatka bezpieczeństwa). */
    suspend fun poll(c: Context, cfg: Config): EmbeddedPush.Poll {
        val base = torClient(c) ?: return EmbeddedPush.Poll.Failed
        val client = derived(base, "p") {
            it.connectTimeout(ONION_CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
                .readTimeout(POLL_TIMEOUT_S, TimeUnit.SECONDS).callTimeout(POLL_TIMEOUT_S + ONION_CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
        }
        val relay = relayFor(c, cfg)
        val req = Request.Builder()
            .url("$relay${cfg.pollPath}?after=${cursor(c, cfg.serverId)}")
            .header("User-Agent", COMMUNITY_USER_AGENT)
            .header("Accept", "application/json")
            .build()
        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return EmbeddedPush.Poll.Failed
                val body = resp.body.source().apply { request(1024L * 1024L + 1) }
                if (body.buffer.size > 1024L * 1024L) return EmbeddedPush.Poll.Failed
                val o = JSONObject(body.readUtf8())
                var received = 0
                val events = if (o.optBoolean("resync", false)) {
                    listOfNotNull(o.optJSONObject("tip")?.let { SseEvent("resync", null, JSONObject().put("tip", it).toString()) })
                } else {
                    val msgs = o.optJSONArray("msgs") ?: JSONArray()
                    (0 until msgs.length()).mapNotNull { i ->
                        msgs.optJSONObject(i)?.optString("data")?.takeIf { it.isNotEmpty() }?.let { SseEvent("message", null, it) }
                    }
                }
                for (event in events) {
                    val handled = handleEvent(c, cfg, event)
                    received += handled.accepted
                    if (handled.retry) {
                        noteResult(c, cfg, true) // relay odpowiedział; nie udała się obsługa po naszej stronie
                        return EmbeddedPush.Poll.Deferred
                    }
                }
                noteResult(c, cfg, true)
                EmbeddedPush.Poll.Ok(cursor(c, cfg.serverId), received)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            noteResult(c, cfg, false)
            EmbeddedPush.Poll.Failed
        }
    }

    /** Wynik obsługi zdarzenia: [accepted] nowych wiadomości; [retry] = kursor stoi, trzeba połączyć się od niego ponownie. */
    private data class Handled(val accepted: Int = 0, val retry: Boolean = false)

    private suspend fun handleEvent(c: Context, cfg: Config, ev: SseEvent): Handled = handling.getOrPut(cfg.serverId) { Mutex() }.withLock {
        when (ev.type) {
            "message" -> {
                val msg = verifyEnvelope(ev.data, cfg.keys) ?: run { Log.w(TAG, "odrzucona wiadomość (podpis/pola)"); return@withLock Handled() }
                val current = cursor(c, cfg.serverId)
                if (msg.seq <= current) return@withLock Handled() // już obsłużona
                // Kursor przesuwamy TYLKO po udanej obsłudze. Najpierw bieżąca wiadomość (ciche odświeżenie przy luce oznaczyłoby jej
                // film jako znany i powiadomienie by nie wyszło), potem nadrobienie tego, co relay pominął.
                val ok = withWakeLock(c) {
                    deliver(c, cfg, msg) && (!hasSeqGap(current, msg.seq) || recoverGap(c, cfg, msg))
                }
                if (!ok) return@withLock Handled(retry = true)
                setCursor(c, cfg.serverId, msg.seq, msg.ts)
                Handled(accepted = 1)
            }
            "resync" -> {
                val tipJson = runCatching { JSONObject(ev.data).getJSONObject("tip").toString() }.getOrNull() ?: return@withLock Handled()
                val tip = verifyEnvelope(tipJson, cfg.keys) ?: run { Log.w(TAG, "resync bez poprawnego podpisu — ignoruję"); return@withLock Handled() }
                val next = cursorAfterTip(cursor(c, cfg.serverId), cursorTs(c, cfg.serverId), tip.seq, tip.ts)
                    ?: run { Log.w(TAG, "resync ze starym tipem — ignoruję"); return@withLock Handled() }
                // kursor tylko z PODPISANEGO tip i dopiero po udanym sprawdzeniu YouTube
                if (!withWakeLock(c) { silentSync(c, tip.ts) }) return@withLock Handled(retry = true)
                setCursor(c, cfg.serverId, next, tip.ts)
                Handled()
            }
            else -> Handled()
        }
    }

    /** true = obsłużona (także świadomie pominięta); false = błąd, kursora nie przesuwamy. */
    private suspend fun deliver(c: Context, cfg: Config, msg: Message): Boolean {
        AppGraph.initialize(c)
        // ogłoszenie / nowa treść: dotyczy KAŻDEGO serwera z tym kanałem, także dodanego jako zwykły serwer społeczności.
        // Zaległą (po długiej przerwie) pomijamy — treść i tak dotrze przy zwykłym odświeżeniu.
        if (msg.content) {
            if (msg.ts > 0 && System.currentTimeMillis() - msg.ts > MAX_NOTIFY_AGE_MS) return true
            return CommunityWakeProcessor.refreshAndNotify(c, cfg.serverId)
        }
        // tak jak w CommunityWakeProcessor: filmy z serwera przyjmujemy tylko od serwera wskazanego jako GŁÓWNY
        if (AppGraph.preferences.currentPrimaryServerId() != cfg.serverId) return true
        if (msg.ts > 0 && System.currentTimeMillis() - msg.ts > MAX_NOTIFY_AGE_MS) {
            return silentSync(c, msg.ts) // zaległy film: do Historii, bez powiadomienia (seria zaległości = jedno odświeżenie)
        }
        // Losowe opóźnienie przed ruchem do YouTube (metadane i miniatura idą poza Torem): obserwator sieci nie skoreluje
        // pobrania z YouTube z chwilą nadejścia komórki Tora (jak jitter w CommunityWakeProcessor).
        delay(JITTER.nextInt(7_001).toLong() + 1_000L)
        val result = try {
            ServerNotificationHandler.handle(msg.channelId, msg.videoId, playlistAttempt = 0, fromActivePrimary = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        }
        if (result == ServerNotificationHandler.HandleResult.RETRY_PLAYLIST) {
            NewVideoWorker.enqueue(c, msg.channelId, msg.videoId, attempt = 1, delayMinutes = 1L, fromActivePrimary = true)
        }
        return true
    }

    /**
     * Relay pominął numery między kursorem a [msg]. Treści pominiętych wiadomości nie znamy, więc nadrabiamy je ze źródeł:
     * filmy (tylko serwer główny) z YouTube do Historii, ogłoszenia przez odświeżenie serwera. false = kursor zostaje.
     */
    private suspend fun recoverGap(c: Context, cfg: Config, msg: Message): Boolean {
        Log.w(TAG, "luka w numeracji wiadomości — nadrabiam ze źródeł")
        val isPrimary = AppGraph.preferences.currentPrimaryServerId() == cfg.serverId
        if (isPrimary && !silentSync(c, msg.ts)) return false
        // przy wiadomości `content` serwer odświeżył już deliver
        return msg.content || CommunityWakeProcessor.refreshAndNotify(c, cfg.serverId)
    }

    /** Początek ostatniego UDANEGO cichego odświeżenia — tylko ono może objąć wiadomości wysłane przed nim. */
    @Volatile private var lastSilentSyncStartedAt = 0L

    /**
     * Ciche odświeżenie z YouTube (do Historii, bez powiadomień systemowych). true = udało się sprawdzić YouTube po czasie [coversUpTo]
     * (seria zaległych wiadomości po przerwie uruchamia JEDNO odświeżenie). Pełna awaria źródeł to false — kursor wtedy stoi;
     * pojedyncze niedziałające źródło go nie blokuje, bo nadrobi je kolejne zwykłe odświeżenie. Z losowym opóźnieniem (jak wyżej).
     */
    private suspend fun silentSync(c: Context, coversUpTo: Long): Boolean {
        if (isSilentSyncFresh(lastSilentSyncStartedAt, coversUpTo, System.currentTimeMillis())) return true
        delay(JITTER.nextInt(13_001).toLong() + 2_000L)
        val startedAt = System.currentTimeMillis()
        return try {
            AppGraph.initialize(c)
            val outcome = AppGraph.syncEngine.sync(deliverSystemNotifications = false)
            val ok = outcome.errors.isEmpty() || outcome.checkedSources > 0
            if (ok) lastSilentSyncStartedAt = startedAt
            ok
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun <T> withWakeLock(c: Context, block: suspend () -> T): T {
        val wl = runCatching {
            c.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lewicowyt:broadcast")
                // W-13: ciche odświeżenie z YouTube trwa dłużej niż minutę; blokada i tak jest zwalniana w finally
                .apply { setReferenceCounted(false); acquire(WAKE_LOCK_MAX_MS) }
        }.getOrNull()
        try { return block() } finally { bestEffort { if (wl?.isHeld == true) wl.release() } }
    }

    private val CHANNEL_RE = Regex("^UC[A-Za-z0-9_-]{22}$")
    private val VIDEO_RE = Regex("^[A-Za-z0-9_-]{11}$")

    /** Czy żaden z dotychczasowych kluczy podpisu nie został w nowej konfiguracji (rotacja z zakładką zachowuje kursor). */
    internal fun signingKeysReplaced(previous: Set<String>, current: Set<String>): Boolean =
        previous.isNotEmpty() && current.isNotEmpty() && previous.none { it in current }

    /**
     * Nowy kursor po podpisanym `tip` albo null, gdy tip trzeba zignorować. Relay celowo cofa kursor, który jest daleko przed serwerem
     * (zatruty albo po odtworzeniu serwera z kopii), więc niższy numer przyjmujemy — ale tylko z tipa NOWSZEGO niż ostatnia przyjęta
     * wiadomość. Stary, poprawnie podpisany tip odtworzony przez relay niczego nie cofnie.
     */
    internal fun cursorAfterTip(cursor: Long, cursorTs: Long, tipSeq: Long, tipTs: Long): Long? = when {
        // Audyt WYS-02: tip RÓWNY kursorowi nic nie zmienia — nie ma czego nadrabiać. Dawniej (>=) relay mógł powtarzać
        // bieżący tip i co 10 minut wymuszać ciche odświeżenie z YouTube w clearnecie (korelacja z ruchem Tora).
        tipSeq == cursor -> null
        tipSeq > cursor -> tipSeq
        tipTs > cursorTs -> tipSeq
        else -> null
    }

    /** Czy między kursorem a wiadomością brakuje numerów. Kursor 0 = pierwsze połączenie, luki nie ma z czym porównać. */
    internal fun hasSeqGap(cursor: Long, seq: Long): Boolean = cursor > 0 && seq > cursor + 1

    /** Czy ostatnie udane odświeżenie zaczęło się niedawno i na tyle późno, by objąć wiadomość z czasu [coversUpTo]. */
    internal fun isSilentSyncFresh(lastStartedAt: Long, coversUpTo: Long, now: Long): Boolean =
        lastStartedAt > 0 && now - lastStartedAt < SILENT_SYNC_MIN_INTERVAL_MS &&
            lastStartedAt >= coversUpTo + SILENT_SYNC_CLOCK_MARGIN_MS
}
