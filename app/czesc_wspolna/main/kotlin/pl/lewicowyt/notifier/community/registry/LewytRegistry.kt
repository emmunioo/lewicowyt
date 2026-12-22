package pl.lewicowyt.notifier.community.registry

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import pl.lewicowyt.notifier.community.push.CommunityTorClient
import pl.lewicowyt.notifier.community.push.Ed25519Verify
import pl.lewicowyt.notifier.community.isPrivateHost
import pl.lewicowyt.notifier.community.normalizeCommunityEndpoint
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import pl.lewicowyt.notifier.network.HttpStatusException
import pl.lewicowyt.notifier.network.HttpTextClient
import pl.lewicowyt.notifier.network.PrivacySettings
import java.security.MessageDigest
import java.util.Base64

/**
 * Rejestr pseudodomen `.lewyt` (pseudo-DNS) — https://github.com/emmunioo/pseudo-dns.
 *
 * Format v2: podpisany Ed25519 indeks `rejestr/indeks.json` (wersja, ważność, SHA-256 każdego pliku litery) i pliki
 * `rejestr/<znak>.<16 hex sha>.json` z wpisami nazw zaczynających się od danego znaku (a–z, 0–9). Aplikacja pobiera
 * przez Tora tylko indeks i plik pierwszej litery, więc GitHub nie poznaje całej nazwy. Plik litery nie ma własnego podpisu —
 * wiąże go SHA-256 z podpisanego indeksu. Logika jest lustrzanym odbiciem `src/rejestr.js` i `src/klient.js` z serwera rejestru.
 */
object LewytRegistry {
    const val SUFFIX = ".lewyt"
    private const val BASE_URL = "https://raw.githubusercontent.com/emmunioo/pseudo-dns/main/"
    private const val INDEX_PATH = "rejestr/indeks.json"
    private const val DOMAIN = "lewicowyt/registry-index/v2\n"
    private const val FORMAT = 2
    private const val MAX_INDEX = 16 * 1024
    private const val MAX_FRAGMENT = 512 * 1024
    private const val MAX_FRAGMENT_ENTRIES = 2_000
    private const val MAX_ENTRIES = 5_000
    private const val PREFS = "lewyt_registry"
    private const val KEY_MAX_VERSION = "max_version"

    /** Przypięte klucze publiczne rejestru (identyfikator → Ed25519, base64url). */
    val PINNED_KEYS: Map<String, String> = mapOf("r1" to "uwZDmrQGXk86ihi7RO_97XlwJCD58inCIvER1271LeU")

    val FRAGMENTS: List<Char> = ('a'..'z') + ('0'..'9')
    private val LABEL = Regex("^[a-z0-9][a-z0-9-]{1,38}[a-z0-9]$")
    private val SHA256_HEX = Regex("^[0-9a-f]{64}$")
    private val OWNER = Regex("^github:[1-9][0-9]{0,18}$")
    private val ENTRY_KEYS = setOf("name", "onion", "https", "owner", "added", "updated")

    class RegistryException(val code: String) : Exception(code)

    data class Index(val version: Long, val generatedAt: Long, val validUntil: Long, val fragments: Map<Char, Fragment>)
    data class Fragment(val sha256: String, val count: Int)
    data class Entry(val name: String, val onion: String?, val https: String?, val owner: String, val added: Long, val updated: Long)

    sealed interface Resolution {
        data class Found(val entry: Entry, val endpoint: String, val registryVersion: Long) : Resolution
        data class NotFound(val name: String) : Resolution
        data class Failure(val message: String) : Resolution
    }

    /**
     * W-15: pamięć jednego przebiegu sprawdzania wielu nazw — zweryfikowany indeks i pobrane pliki liter. Żyje tylko w
     * obrębie przebiegu (kilka sekund–minut), więc nie zastępuje sprawdzenia wersji i ważności przy kolejnym przebiegu.
     */
    class Session {
        internal var index: Index? = null
        internal val fragments = HashMap<Char, List<Entry>>()
    }

    /** Czy użytkownik wpisał pseudodomenę (z końcówką .lewyt), a nie zwykły adres. */
    fun looksLikeLewytName(raw: String): Boolean = raw.trim().lowercase().endsWith(SUFFIX)

    /** `Default.LEWYT` → `default.lewyt`; null, gdy to nie jest poprawna pseudodomena. */
    fun normalizeName(raw: String): String? {
        val text = raw.trim().lowercase()
        val label = if (text.endsWith(SUFFIX)) text.dropLast(SUFFIX.length) else text
        if (!LABEL.matches(label) || label.contains("--")) return null
        return label + SUFFIX
    }

    private const val KEY_NAME_PREFIX = "nazwa:"

    /** Zapamiętuje, że adres serwera pochodzi z pseudodomeny — lista pokazuje wtedy nazwę zamiast adresu .onion. */
    fun rememberName(context: Context, endpoint: String, name: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Audyt ŚR-02: nazwa raz przypisana do adresu nie jest nadpisywana — inna domena .lewyt wskazująca TEN SAM
        // serwer (np. podróbka zarejestrowana przez kogoś innego) nie zmieni etykiety już dodanego serwera.
        if (prefs.contains(KEY_NAME_PREFIX + endpoint)) return
        prefs.edit().putString(KEY_NAME_PREFIX + endpoint, name).apply()
    }

    /** Usuwa nazwę przypisaną do adresu (przy usunięciu serwera). */
    fun forgetName(context: Context, endpoint: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_NAME_PREFIX + endpoint).remove(KEY_MOVED_PREFIX + endpoint).apply()
    }

    // --- 1.10: okresowe ponowne sprawdzanie nazw (serwer może zmienić adres w rejestrze bez aktualizacji aplikacji) ---
    private const val KEY_MOVED_PREFIX = "przeniesiony:"
    private const val KEY_LAST_RECHECK = "ostatnie_sprawdzenie"
    private const val RECHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

    /**
     * Adres serwera, który wolno przyjąć z wpisu rejestru: `.onion`, a sam HTTPS tylko wtedy, gdy ruch do serwerów
     * w zwykłym internecie idzie przez Tora (opcja „Serwery społeczności przez Tor”) — inaczej nazwa rozwiązana przez
     * Tora prowadziłaby po cichu do połączenia z prawdziwego adresu IP (audyt KRYT-01). Postać znormalizowana albo null.
     */
    fun acceptableEndpoint(context: Context, entry: Entry): String? =
        acceptableEndpoint(entry, communityViaTor = PrivacySettings.communityViaTor(context))

    /** Ta sama decyzja co wyżej, bez Context — dla testów. */
    internal fun acceptableEndpoint(entry: Entry, communityViaTor: Boolean): String? {
        val raw = entry.onion ?: entry.https?.takeIf { communityViaTor } ?: return null
        return normalizeCommunityEndpoint(raw)
    }

    /** Zapamiętane pary adres serwera → pseudodomena (serwery dodane z rejestru). */
    fun rememberedNames(context: Context): Map<String, String> =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
            .filterKeys { it.startsWith(KEY_NAME_PREFIX) }
            .mapNotNull { (key, value) ->
                val name = (value as? String)?.takeIf { normalizeName(it) == it } ?: return@mapNotNull null
                key.removePrefix(KEY_NAME_PREFIX) to name
            }.toMap()

    /** Nowy adres, który wskazuje teraz nazwa serwera dodanego spod [endpoint], albo null (bez zmian). */
    fun movedTo(context: Context, endpoint: String): String? =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MOVED_PREFIX + endpoint, null)

    /** Wszystkie wykryte zmiany adresu: stary adres → nowy. */
    fun moves(context: Context): Map<String, String> =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
            .filterKeys { it.startsWith(KEY_MOVED_PREFIX) }
            .mapNotNull { (key, value) -> (value as? String)?.let { key.removePrefix(KEY_MOVED_PREFIX) to it } }
            .toMap()

    fun clearMoved(context: Context, endpoint: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_MOVED_PREFIX + endpoint).apply()
    }

    /**
     * Raz na [RECHECK_INTERVAL_MS] (albo od razu przy [force]) rozwiązuje ponownie nazwy dodanych serwerów — przez Tora,
     * z tym samym sprawdzeniem podpisu i wersji rejestru co przy dodawaniu. Gdy nazwa wskazuje inny adres, zapisuje go
     * jako „przeniesiony" — aplikacja NIE podmienia serwera sama (nowy adres to nowy regulamin i nowa zgoda), tylko
     * proponuje przeniesienie na karcie serwera. Wpis, który wrócił do starego adresu, kasuje propozycję. Błąd sieci
     * albo rejestru przerywa sprawdzanie bez zapisu czasu (ponowienie przy następnej okazji). Zwraca liczbę zmian.
     */
    suspend fun recheckNames(context: Context, force: Boolean = false, now: Long = System.currentTimeMillis()): Int {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!force && now - prefs.getLong(KEY_LAST_RECHECK, 0L) in 0 until RECHECK_INTERVAL_MS) return 0
        val names = rememberedNames(app)
        var changed = 0
        val session = Session() // W-15: jeden indeks i każdy plik litery pobierane raz na cały przebieg
        for ((endpoint, name) in names) {
            when (val found = resolve(app, name, session)) {
                is Resolution.Found -> {
                    val target = acceptableEndpoint(app, found.entry)
                    if (target != null && target != endpoint) {
                        if (movedTo(app, endpoint) != target) changed += 1
                        prefs.edit().putString(KEY_MOVED_PREFIX + endpoint, target).apply()
                    } else {
                        clearMoved(app, endpoint)
                    }
                }
                is Resolution.NotFound -> clearMoved(app, endpoint) // nazwa wygasła — serwer zostaje pod dotychczasowym adresem
                is Resolution.Failure -> return changed
            }
        }
        // propozycje dla adresów, których już nie ma na liście serwerów, są bez znaczenia
        moves(app).keys.filter { it !in names }.forEach { clearMoved(app, it) }
        prefs.edit().putLong(KEY_LAST_RECHECK, now).apply()
        return changed
    }

    /** Pseudodomena, pod którą dodano serwer o tym adresie, albo null. */
    fun nameFor(context: Context, endpoint: String): String? =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_NAME_PREFIX + endpoint, null)
            ?.takeIf { normalizeName(it) == it }

    fun fragmentPath(letter: Char, sha256: String): String = "rejestr/$letter.${sha256.take(16)}.json"

    internal fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /** Rozmiar, koperta, podpis przypiętym kluczem, dopiero potem treść, wersja (bez cofania) i ważność. */
    fun parseIndex(text: String, keys: Map<String, String>, minVersion: Long, nowMillis: Long): Index {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_INDEX) throw RegistryException("indeks-rozmiar")
        val envelope = runCatching { JSONObject(text) }.getOrElse { throw RegistryException("indeks-json") }
        val m = envelope.optString("m", "")
        val keyId = envelope.optString("k", "")
        val signatureText = envelope.optString("s", "")
        if (m.isEmpty() || keyId.isEmpty() || signatureText.isEmpty()) throw RegistryException("indeks-koperta")
        val publicKey = keys[keyId]?.let { decodeBase64Url(it) } ?: throw RegistryException("indeks-nieznany-klucz")
        val signature = decodeBase64Url(signatureText)
        if (signature == null || signature.size != 64) throw RegistryException("indeks-podpis")
        if (!Ed25519Verify.verify(publicKey, (DOMAIN + m).toByteArray(Charsets.UTF_8), signature)) throw RegistryException("indeks-podpis")

        val p = runCatching { JSONObject(m) }.getOrElse { throw RegistryException("indeks-json") }
        if (p.optInt("format", -1) != FORMAT) throw RegistryException("indeks-format")
        val version = p.optLong("version", 0)
        val generatedAt = p.optLong("generatedAt", 0)
        val validUntil = p.optLong("validUntil", 0)
        if (version < 1) throw RegistryException("indeks-wersja")
        if (generatedAt <= 0 || validUntil <= generatedAt) throw RegistryException("indeks-czas")
        val fragmentsJson = p.optJSONObject("fragments") ?: throw RegistryException("indeks-fragmenty")
        if (fragmentsJson.length() != FRAGMENTS.size) throw RegistryException("indeks-fragmenty")
        var total = 0
        val fragments = FRAGMENTS.associateWith { letter ->
            val f = fragmentsJson.optJSONObject(letter.toString()) ?: throw RegistryException("indeks-fragmenty")
            val sha = f.optString("sha256", "")
            val count = f.optInt("count", -1)
            if (f.length() != 2 || !SHA256_HEX.matches(sha)) throw RegistryException("indeks-sha")
            if (count !in 0..MAX_FRAGMENT_ENTRIES) throw RegistryException("indeks-liczba")
            total += count
            Fragment(sha, count)
        }
        if (total > MAX_ENTRIES) throw RegistryException("indeks-liczba")
        if (version < minVersion) throw RegistryException("indeks-cofniecie")
        if (nowMillis > validUntil) throw RegistryException("indeks-wygasl")
        return Index(version, generatedAt, validUntil, fragments)
    }

    /** Plik litery musi mieć dokładnie skrót i liczbę wpisów z podpisanego indeksu. */
    fun parseFragment(text: String, letter: Char, index: Index): List<Entry> {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_FRAGMENT) throw RegistryException("fragment-rozmiar")
        val expected = index.fragments[letter] ?: throw RegistryException("fragment-litera")
        if (sha256Hex(text) != expected.sha256) throw RegistryException("fragment-niezgodny")
        val p = runCatching { JSONObject(text) }.getOrElse { throw RegistryException("fragment-json") }
        if (p.length() != 3 || p.optInt("format", -1) != FORMAT || p.optString("fragment") != letter.toString()) {
            throw RegistryException("fragment-format")
        }
        val servers: JSONArray = p.optJSONArray("servers") ?: throw RegistryException("fragment-format")
        if (servers.length() != expected.count) throw RegistryException("fragment-liczba")
        var previous = ""
        return (0 until servers.length()).map { i ->
            val w = servers.optJSONObject(i) ?: throw RegistryException("wpis-typ")
            if (w.keys().asSequence().toSet() != ENTRY_KEYS) throw RegistryException("wpis-pola")
            val name = w.optString("name")
            if (normalizeName(name) != name || name.first() != letter || name <= previous) throw RegistryException("wpis-nazwa")
            previous = name
            val onion = if (w.isNull("onion")) null else w.optString("onion")
            val https = if (w.isNull("https")) null else w.optString("https")
            if (onion == null && https == null) throw RegistryException("wpis-brak-adresu")
            // Audyt KRYT-01: sprawdzamy strukturę adresu (host, schemat), a nie podciągi — „http://127.0.0.1/.onion:1/…”
            // zawierało „.onion:”, a przez isPrivateHost przechodziło jako jawny HTTP do LAN/telefonu z pominięciem Tora.
            if (onion != null && !isValidOnionEndpoint(onion)) throw RegistryException("wpis-onion")
            if (https != null && !isValidPublicHttpsEndpoint(https)) throw RegistryException("wpis-https")
            val owner = w.optString("owner")
            val added = w.optLong("added", -1)
            val updated = w.optLong("updated", -1)
            if (!OWNER.matches(owner) || added < 0 || updated < added) throw RegistryException("wpis-czas")
            Entry(name, onion, https, owner, added, updated)
        }
    }

    private val LOCAL_SUFFIXES = listOf(".local", ".lan", ".home", ".home.arpa", ".internal", ".localhost", ".localdomain", ".test", ".invalid")
    private val ONION_V3_HOST = Regex("^[a-z2-7]{56}\\.onion$")

    private fun plainUrl(raw: String): okhttp3.HttpUrl? {
        val url = raw.toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.encodedQuery != null || url.encodedFragment != null) return null
        return url
    }

    /** Adres .onion z rejestru: http, host Tor v3 (56 znaków), bez danych logowania, query i fragmentu. */
    internal fun isValidOnionEndpoint(raw: String): Boolean {
        val url = plainUrl(raw) ?: return false
        return url.scheme == "http" && ONION_V3_HOST.matches(url.host.lowercase())
    }

    /** Adres HTTPS z rejestru: publiczna domena (bez .onion, adresów IP i nazw lokalnych). */
    internal fun isValidPublicHttpsEndpoint(raw: String): Boolean {
        val url = plainUrl(raw) ?: return false
        val host = url.host.lowercase().trimEnd('.')
        if (url.scheme != "https" || host.endsWith(".onion") || isPrivateHost(host)) return false
        val ipLiteral = host.contains(':') || host.split('.').let { p -> p.size == 4 && p.all { o -> o.isNotEmpty() && o.all(Char::isDigit) } }
        return !ipLiteral && host.contains('.') && LOCAL_SUFFIXES.none { host.endsWith(it) }
    }

    /** Wybór adresu z wpisu: domyślnie .onion (aplikacja łączy się przez Tora), HTTPS tylko gdy .onion brak. */
    fun preferredEndpoint(entry: Entry): String = entry.onion ?: entry.https!!

    private fun decodeBase64Url(text: String): ByteArray? = runCatching { Base64.getUrlDecoder().decode(text) }.getOrNull()

    fun userMessage(code: String): String = when (code) {
        "tor" -> "Tor (wbudowany) jeszcze się uruchamia — spróbuj ponownie za chwilę."
        "nazwa-format" -> "Nieprawidłowa nazwa. Pseudodomena ma postać nazwa.lewyt (przed kropką 3–40 znaków: a-z, cyfry, myślniki)."
        "indeks-cofniecie" -> "Rejestr nazw podał starszą wersję niż już znana — odrzucono (możliwa podmiana)."
        "indeks-wygasl" -> "Rejestr nazw jest nieaktualny (minął termin ważności podpisu). Spróbuj później."
        "indeks-podpis", "indeks-nieznany-klucz", "fragment-niezgodny" ->
            "Dane rejestru nazw nie przeszły weryfikacji podpisu — odrzucono."
        "siec" -> "Nie udało się pobrać rejestru nazw przez Tora. Spróbuj ponownie."
        else -> "Rejestr nazw zwrócił nieprawidłowe dane ($code)."
    }

    /**
     * Rozwiązuje `nazwa.lewyt` na adres serwera. Ruch idzie wyłącznie przez wbudowanego Tora (fail-closed):
     * bez obwodu nie ma żadnego połączenia z GitHubem. Najwyższa widziana wersja rejestru jest zapamiętywana.
     */
    suspend fun resolve(context: Context, raw: String, session: Session? = null): Resolution = withContext(Dispatchers.IO) {
        val name = normalizeName(raw) ?: return@withContext Resolution.Failure(userMessage("nazwa-format"))
        val app = context.applicationContext
        val tor = CommunityTorClient.get(app)
            ?: (if (CommunityTorClient.prepare(app)) CommunityTorClient.get(app) else null)
            ?: return@withContext Resolution.Failure(userMessage("tor"))
        val http = HttpTextClient(tor)
        fun fetch(path: String, max: Int): String = http.getText(
            BASE_URL + path,
            maxChars = max,
            headers = mapOf("Accept" to "application/json, text/plain"),
            connectTimeoutMillis = 60_000,
            readTimeoutMillis = 60_000,
            callTimeoutMillis = 120_000,
        )
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        try {
            val index = session?.index
                ?: parseIndex(fetch(INDEX_PATH, MAX_INDEX), PINNED_KEYS, prefs.getLong(KEY_MAX_VERSION, 0L), System.currentTimeMillis())
                    .also { session?.index = it }
            if (index.version > prefs.getLong(KEY_MAX_VERSION, 0L)) prefs.edit().putLong(KEY_MAX_VERSION, index.version).apply()
            val letter = name.first()
            val fragment = index.fragments.getValue(letter)
            val entries = session?.fragments?.get(letter)
                ?: parseFragment(fetch(fragmentPath(letter, fragment.sha256), MAX_FRAGMENT), letter, index)
                    .also { session?.fragments?.put(letter, it) }
            val entry = entries.firstOrNull { it.name == name } ?: return@withContext Resolution.NotFound(name)
            Resolution.Found(entry, preferredEndpoint(entry), index.version)
        } catch (e: RegistryException) {
            Resolution.Failure(userMessage(e.code))
        } catch (e: HttpStatusException) {
            Resolution.Failure(userMessage("siec"))
        } catch (e: java.io.IOException) {
            Resolution.Failure(userMessage("siec"))
        }
    }
}
