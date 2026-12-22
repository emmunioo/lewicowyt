package pl.lewicowyt.notifier.community

import android.content.Context
import pl.lewicowyt.notifier.BuildConfig
import pl.lewicowyt.notifier.community.registry.LewytRegistry

/**
 * WBUDOWANY serwer domyślny lewicowYT (powiadomienia o nowych filmach YouTube). Jest ZAWSZE obecny i NIEUSUWALNY; można
 * go zastąpić serwerem społeczności jako „główny", ale nie da się go usunąć. Auto-dodawany przy starcie, regulamin
 * akceptowany automatycznie (wbudowany, nic nie trzeba robić).
 *
 * 1.10: serwer domyślny to usługa `.onion` na t520 (nazwa [NAME] w rejestrze `.lewyt`) — aplikacja łączy się z nim
 * wyłącznie przez Tor, a filmy odbiera ze wspólnego, podpisanego kanału (relay `.onion`). Dawny serwer w Google Cloud Run
 * ([LEGACY_ENDPOINTS]) jest przy pierwszym starcie 1.10 wyrejestrowywany i usuwany od razu (AppViewModel.retireOldDefaultServers),
 * jeszcze przed dodaniem nowego — dodanie nowego jest ponawiane do skutku (AppViewModel.ensureDefaultServer, DefaultServerWorker).
 *
 * Przeniesienie bez aktualizacji aplikacji: raz na dobę aplikacja rozwiązuje [NAME] w podpisanym rejestrze (przez Tor).
 * Gdy wpis wskazuje inny poprawny adres, zapisuje go ([saveRegistryEndpoint]) i od NASTĘPNEGO uruchomienia procesu
 * ([init]) to on jest serwerem domyślnym — w trakcie działania [SERVER_ID] się nie zmienia. Poprzedni adres trafia na
 * listę wycofanych i jest sprzątany tak samo jak dawny serwer GCP.
 */
object CommunityDefaults {
    /** Pseudodomena serwera domyślnego w rejestrze `.lewyt`. */
    const val NAME = "default.lewyt"

    /** Wbudowany adres serwera domyślnego (t520, usługa ukryta Tor) — gdy rejestr jeszcze nic innego nie podał. */
    const val BUILT_IN_ENDPOINT = "http://3gdvyg6vj4zgshojwfvuvduxn3nd4pfctqbtxnykwg22fl5gtkhq7xyd.onion:2137/manifest.json"

    /** Dawne adresy serwera domyślnego (do 1.9.x: Google Cloud Run). */
    val LEGACY_ENDPOINTS: List<String> = listOf("https://api-zxsxrppk7a-lm.a.run.app/manifest.json")

    private const val PREFS = "community_defaults"
    private const val KEY_REGISTRY_ENDPOINT = "registry_endpoint"
    private const val KEY_ACTIVE_ENDPOINT = "active_endpoint"
    private const val KEY_RETIRED = "retired_endpoints"

    @Volatile private var registryEndpoint: String? = null
    @Volatile private var appContext: Context? = null
    private const val KEY_CHANNEL_KEYS = "channel_keys"

    /**
     * W-16: ciągłość klucza kanału. Rejestr nazw może przenieść serwer domyślny pod nowy adres bez pytania użytkownika,
     * więc sam klucz rejestru wystarczałby do podstawienia wszystkim obcego serwera. Regulamin serwera domyślnego
     * akceptujemy automatycznie tylko wtedy, gdy nie znamy jeszcze żadnego klucza kanału (pierwsze dodanie) albo gdy
     * serwer podaje w `delivery.keys` choć jeden klucz znany z poprzedniego serwera domyślnego. W przeciwnym razie
     * decyzję podejmuje użytkownik (zasłona z regulaminem), a jego zgoda zatwierdza nowe klucze.
     * Bez [init] (testy JVM) — zawsze true.
     */
    fun trustsChannelKeys(keys: Collection<String>): Boolean {
        val context = appContext ?: return true
        val known = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY_CHANNEL_KEYS, emptySet()).orEmpty()
        return known.isEmpty() || keys.any { it in known }
    }

    /** Dopisuje klucze kanału serwera domyślnego do znanych (rotacja z zakładką zachowuje ciągłość). */
    fun rememberChannelKeys(keys: Collection<String>) {
        val context = appContext ?: return
        if (keys.isEmpty()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val known = prefs.getStringSet(KEY_CHANNEL_KEYS, emptySet()).orEmpty()
        if (!known.containsAll(keys)) prefs.edit().putStringSet(KEY_CHANNEL_KEYS, known + keys).apply()
    }
    @Volatile private var retiredEndpoints: Set<String> = emptySet()

    /**
     * Wołane raz, na starcie procesu (Application.onCreate), zanim cokolwiek sięgnie po [ENDPOINT]: wczytuje adres
     * z rejestru (jeśli rejestr przeniósł serwer) i listę wycofanych adresów.
     */
    fun init(context: Context) {
        appContext = context.applicationContext
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        registryEndpoint = prefs.getString(KEY_REGISTRY_ENDPOINT, null)?.takeIf(::isAcceptableDefault)
        val retired = prefs.getStringSet(KEY_RETIRED, emptySet()).orEmpty().toMutableSet()
        val active = prefs.getString(KEY_ACTIVE_ENDPOINT, null)
        val current = ENDPOINT
        if (active != null && active != current) retired += active // serwer domyślny zmienił adres od poprzedniego startu
        retired -= current
        prefs.edit().putString(KEY_ACTIVE_ENDPOINT, current).putStringSet(KEY_RETIRED, retired).apply()
        retiredEndpoints = retired
    }

    /**
     * Manifest serwera domyślnego. Tylko build debug może wskazać lokalny serwer testowy:
     * `-Plewicowyt.localTestServer=http://10.0.2.2:2140/manifest.json` (BuildConfig.LOCAL_TEST_DEFAULT_ENDPOINT).
     */
    val ENDPOINT: String
        get() = BuildConfig.LOCAL_TEST_DEFAULT_ENDPOINT.ifBlank { registryEndpoint ?: BUILT_IN_ENDPOINT }

    /** Id wbudowanego serwera domyślnego (z endpointu) — stałe przez cały czas życia procesu. */
    val SERVER_ID: String
        get() {
            val endpoint = ENDPOINT
            val cached = idCache
            if (cached.first == endpoint) return cached.second
            return communityServerId(endpoint).also { idCache = endpoint to it }
        }

    @Volatile private var idCache: Pair<String, String> = "" to ""

    fun isDefault(serverId: String): Boolean = serverId == SERVER_ID

    /** Czy to dawny serwer domyślny (GCP albo poprzedni adres z rejestru) — do wyrejestrowania i usunięcia. */
    fun isRetiredDefault(serverId: String): Boolean =
        !isDefault(serverId) && (LEGACY_ENDPOINTS + retiredEndpoints).any { communityServerId(it) == serverId }

    /**
     * Rejestr podał (przez Tor, z poprawnym podpisem) adres [NAME] różny od bieżącego — zapamiętujemy go na następny start.
     * Zwraca true, gdy coś się zmieniło.
     */
    fun saveRegistryEndpoint(context: Context, endpoint: String): Boolean {
        if (!isAcceptableDefault(endpoint) || endpoint == ENDPOINT) return false
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_REGISTRY_ENDPOINT, endpoint).apply()
        return true
    }

    /** Serwer domyślny tylko jako usługa `.onion` albo publiczny HTTPS (z tymi samymi regułami co wpisy rejestru). */
    internal fun isAcceptableDefault(endpoint: String): Boolean =
        normalizeCommunityEndpoint(endpoint) == endpoint &&
            (LewytRegistry.isValidOnionEndpoint(endpoint) || LewytRegistry.isValidPublicHttpsEndpoint(endpoint))
}
