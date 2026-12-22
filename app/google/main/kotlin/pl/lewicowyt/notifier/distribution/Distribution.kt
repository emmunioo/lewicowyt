package pl.lewicowyt.notifier.distribution

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallException
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallErrorCode
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import com.google.android.play.core.ktx.requestAppUpdateInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import pl.lewicowyt.notifier.AppLog
import pl.lewicowyt.notifier.BuildConfig
import pl.lewicowyt.notifier.community.AppTerms
import pl.lewicowyt.notifier.data.PreferencesRepository
import pl.lewicowyt.notifier.network.HttpTextClient
import pl.lewicowyt.notifier.ui.SettingsCardTitle

/**
 * Punkt rozdziału WERSJI GOOGLE PLAY (app/google). Ta sama klasa (nazwa i API) istnieje w app/github — kod wspólny
 * (app/czesc_wspolna) woła wyłącznie to API, a Gradle wkompilowuje implementację właściwej wersji.
 *
 * Wersja Google Play aktualizuje się WYŁĄCZNIE przez Google Play: Play In-App Updates (oficjalna biblioteka
 * com.google.android.play:app-update). Bez samoaktualizacji, REQUEST_INSTALL_PACKAGES i
 * REQUEST_IGNORE_BATTERY_OPTIMIZATIONS (zasady Google Play).
 */
object Distribution {
    /** nazwa wersji do diagnostyki */
    const val NAME = "google"

    /** Google Play: bez bezpośredniej prośby o zwolnienie z optymalizacji baterii — prowadzimy do ustawień aplikacji. */
    const val DIRECT_BATTERY_EXEMPTION = false

    /** Google Play: bez samoaktualizacji (opisy samoaktualizacji w „Co nowego" są tylko w wersji GitHub). */
    const val SELF_UPDATE = false

    /** Google Play nie potrzebuje niczego budować przy starcie grafu aplikacji (aktualizacje obsługuje Google Play). */
    @Suppress("UNUSED_PARAMETER")
    fun initialize(appContext: Context, http: HttpTextClient, okHttp: OkHttpClient, preferences: PreferencesRepository) {
        PlayUpdates.init(appContext)
    }

    /** Nic do sprzątania przy starcie procesu (brak pobranych przez aplikację plików APK). */
    @Suppress("UNUSED_PARAMETER")
    suspend fun onProcessStart(app: Application) = Unit

    /** Kontrola w tle nie jest potrzebna — Google Play sam aktualizuje aplikacje; sprawdzamy przy powrocie na ekran. */
    @Suppress("UNUSED_PARAMETER")
    suspend fun checkInBackground(context: Context) = Unit

    /** Rejestracja przepływu aktualizacji (musi nastąpić przed onStart aktywności). */
    fun onActivityCreated(activity: ComponentActivity) {
        PlayUpdates.attach(activity)
    }

    /** Powrót na ekran: dokończenie pobranej aktualizacji / wznowienie natychmiastowej, okresowe sprawdzenie. */
    fun onActivityResumed(activity: ComponentActivity) {
        PlayUpdates.onResume(activity)
    }

    /** Google Play: ekran ustawień aplikacji (Bateria → „Bez ograniczeń"), bez REQUEST_IGNORE_BATTERY_OPTIMIZATIONS. */
    fun openBatteryOptimizationExemption(activity: Activity) {
        try {
            activity.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${activity.packageName}".toUri()),
            )
        } catch (_: ActivityNotFoundException) {
            // brak ekranu ustawień aplikacji — nic więcej nie zrobimy
        }
    }

    /**
     * Pasek na głównym ekranie, gdy aktualizacja z Google Play jest pobrana i czeka na instalację (zalecenie Google:
     * poprosić o restart przy powrocie do aplikacji, inaczej pobrany pakiet zajmuje miejsce bez końca).
     */
    @Composable
    fun UpdateReadyBanner() {
        val state by PlayUpdates.state.collectAsStateWithLifecycle()
        if (state != PlayUpdateState.Downloaded) return
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Aktualizacja z Google Play jest pobrana.",
                    modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = PlayUpdates::completeUpdate) { Text("Uruchom ponownie") }
            }
        }
    }

    /** Karta „Wersja aplikacji" w Ustawieniach → Aktualizacje. */
    @Composable
    @Suppress("UNUSED_PARAMETER") // przełącznik automatycznych aktualizacji dotyczy tylko wersji GitHub (Play ma własny)
    fun UpdatesSettingsCard(
        automaticUpdatesEnabled: Boolean,
        onAutomaticUpdatesChange: (Boolean) -> Unit,
    ) {
        val state by PlayUpdates.state.collectAsStateWithLifecycle()
        val context = LocalContext.current
        Card(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SettingsCardTitle("Wersja aplikacji")
                Text(
                    "Zainstalowana wersja: ${BuildConfig.VERSION_NAME}. Aktualizacje dostarcza Google Play.",
                    style = MaterialTheme.typography.bodySmall,
                )
                when (val current = state) {
                    PlayUpdateState.Idle, PlayUpdateState.UpToDate, is PlayUpdateState.Failed, PlayUpdateState.NotFromPlay ->
                        OutlinedButton(onClick = { PlayUpdates.checkNow(context) }) { Text("Sprawdź aktualizacje w Google Play") }
                    PlayUpdateState.Checking -> Text("Sprawdzam w Google Play…", style = MaterialTheme.typography.bodySmall)
                    is PlayUpdateState.Available -> {
                        Text(
                            if (current.mandatory) {
                                "Dostępna jest obowiązkowa aktualizacja bezpieczeństwa."
                            } else {
                                "Dostępna jest nowa wersja w Google Play."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (current.mandatory) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        )
                        Button(onClick = { PlayUpdates.startUpdate(context) }) { Text("Zaktualizuj") }
                    }
                    is PlayUpdateState.Downloading -> {
                        Text("Pobieranie aktualizacji z Google Play…", style = MaterialTheme.typography.bodySmall)
                        current.progress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
                            ?: LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    PlayUpdateState.Downloaded -> {
                        Text(
                            "Aktualizacja jest pobrana. Uruchom aplikację ponownie, aby ją zainstalować.",
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(onClick = PlayUpdates::completeUpdate) { Text("Uruchom ponownie i zainstaluj") }
                    }
                }
                when (val current = state) {
                    PlayUpdateState.UpToDate -> Text("Masz najnowszą wersję z Google Play.", style = MaterialTheme.typography.bodySmall)
                    PlayUpdateState.NotFromPlay -> Text(
                        "Ta kopia nie została zainstalowana z Google Play, więc Google Play jej nie aktualizuje.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    is PlayUpdateState.Failed -> Text(
                        "Nie udało się sprawdzić aktualizacji w Google Play: ${current.message}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    else -> Unit
                }
                Text(
                    "Wydania oznaczone przez autora jako poprawka bezpieczeństwa (wysoki priorytet w Google Play) " +
                        "instalują się od razu po otwarciu aplikacji. Pozostałe możesz pobrać tutaj w tle albo poczekać " +
                        "na automatyczną aktualizację Google Play.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/** Stan aktualizacji z Google Play widoczny w Ustawieniach. */
sealed interface PlayUpdateState {
    data object Idle : PlayUpdateState
    data object Checking : PlayUpdateState
    data object UpToDate : PlayUpdateState
    data class Available(val mandatory: Boolean) : PlayUpdateState
    data class Downloading(val progress: Float?) : PlayUpdateState
    data object Downloaded : PlayUpdateState
    /** zainstalowana spoza Google Play (np. APK z GitHuba, wgrana ręcznie) albo brak Sklepu Play */
    data object NotFromPlay : PlayUpdateState
    data class Failed(val message: String) : PlayUpdateState
}

/** Co zrobić automatycznie po odczycie informacji o aktualizacji (czysta funkcja — testy jednostkowe). */
internal enum class PlayAutoAction { NONE, SHOW_DOWNLOADED, SHOW_DOWNLOADING, RESUME_IMMEDIATE, START_IMMEDIATE, SHOW_AVAILABLE }

/**
 * Decyzja po odczycie AppUpdateInfo:
 *  - pobrana elastyczna aktualizacja czeka → pokaż „Uruchom ponownie i zainstaluj" (także na głównym ekranie),
 *  - aktualizacja w toku: Google Play zwraca DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS dla KAŻDEGO typu — wznawiamy
 *    natychmiastową tylko wtedy, gdy to MY ją uruchomiliśmy ([immediateStarted]); elastyczna w toku = pobieranie w tle,
 *  - dostępna i wydanie ma priorytet ≥ [MANDATORY_PRIORITY] (odpowiednik [security-mandatory] z GitHuba) → natychmiastowa,
 *  - dostępna zwykła → informacja w Ustawieniach (bez natrętnych okien; Google Play i tak aktualizuje w tle).
 */
internal fun decidePlayAutoAction(
    availability: Int,
    installStatus: Int,
    priority: Int,
    immediateAllowed: Boolean,
    immediateStarted: Boolean = false,
): PlayAutoAction = when {
    installStatus == InstallStatus.DOWNLOADED -> PlayAutoAction.SHOW_DOWNLOADED
    availability == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS && immediateStarted -> PlayAutoAction.RESUME_IMMEDIATE
    availability == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS -> PlayAutoAction.SHOW_DOWNLOADING
    availability == UpdateAvailability.UPDATE_AVAILABLE && priority >= MANDATORY_PRIORITY && immediateAllowed ->
        PlayAutoAction.START_IMMEDIATE
    availability == UpdateAvailability.UPDATE_AVAILABLE -> PlayAutoAction.SHOW_AVAILABLE
    else -> PlayAutoAction.NONE
}

/** Pakiet Sklepu Google Play — instalator kopii, które Google Play potrafi aktualizować. */
internal const val PLAY_STORE_PACKAGE = "com.android.vending"

/**
 * Google Play aktualizuje tylko kopie, które sam zainstalował (także z testów wewnętrznych i „Udostępniania
 * aplikacji wewnętrznie"). APK wgrany ręcznie albo z innego sklepu → API zwraca APP_NOT_OWNED albo w ogóle nie
 * łączy się ze Sklepem („Failed to bind to the service.") — wtedy od razu NotFromPlay, bez pytania Google Play.
 */
internal fun isPlayInstaller(installer: String?): Boolean = installer == PLAY_STORE_PACKAGE

private fun installerOf(context: Context): String? = runCatching {
    val pm = context.packageManager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        pm.getInstallSourceInfo(context.packageName).installingPackageName
    } else {
        @Suppress("DEPRECATION")
        pm.getInstallerPackageName(context.packageName)
    }
}.getOrNull()

/** Priorytet wydania w Google Play (0–5, ustawiany przez API publikacji), od którego aktualizacja jest obowiązkowa. */
internal const val MANDATORY_PRIORITY = 4

/**
 * Najkrótszy odstęp między automatycznymi sprawdzeniami przy powrocie na ekran. requestAppUpdateInfo to lokalne
 * zapytanie do Sklepu Play (zalecenie Google: sprawdzać przy każdym powrocie) — odstęp chroni tylko przed seriami.
 */
private const val AUTO_CHECK_MIN_GAP_MILLIS = 60_000L

/** Obsługa Play In-App Updates — jeden menedżer na proces, przepływ przypięty do bieżącej aktywności. */
internal object PlayUpdates {
    private const val TAG = "PlayUpdates"
    private const val PREFS = "play_updates"
    private const val KEY_IMMEDIATE_STARTED = "immediate_started"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow<PlayUpdateState>(PlayUpdateState.Idle)
    val state: StateFlow<PlayUpdateState> = mutableState.asStateFlow()

    private var appContext: Context? = null
    private var manager: AppUpdateManager? = null
    // SILNA referencja (rejestr aktywności nie trzyma launchera — słaba znikałaby przy pierwszym GC);
    // zwalniana w onDestroy aktywności, która ją zarejestrowała
    private var launcher: ActivityResultLauncher<IntentSenderRequest>? = null
    private var lastAutoCheckAtElapsed = Long.MIN_VALUE

    private val installListener = InstallStateUpdatedListener { st ->
        when (st.installStatus()) {
            InstallStatus.PENDING -> mutableState.value = PlayUpdateState.Downloading(null)
            InstallStatus.DOWNLOADING -> {
                val total = st.totalBytesToDownload()
                mutableState.value = PlayUpdateState.Downloading(if (total > 0) st.bytesDownloaded().toFloat() / total else null)
            }
            InstallStatus.DOWNLOADED -> mutableState.value = PlayUpdateState.Downloaded
            InstallStatus.INSTALLED -> { setImmediateStarted(false); mutableState.value = PlayUpdateState.UpToDate }
            InstallStatus.FAILED -> { setImmediateStarted(false); mutableState.value = PlayUpdateState.Failed("kod błędu ${st.installErrorCode()}") }
            InstallStatus.CANCELED -> { setImmediateStarted(false); mutableState.value = PlayUpdateState.Idle }
            else -> Unit
        }
    }

    fun init(context: Context) {
        if (manager != null) return
        appContext = context.applicationContext
        manager = runCatching { AppUpdateManagerFactory.create(context.applicationContext) }
            .onFailure { AppLog.warning(TAG, "Play In-App Updates niedostępne", it) }
            .getOrNull()
            ?.also { it.registerListener(installListener) }
    }

    fun attach(activity: ComponentActivity) {
        init(activity)
        val l = activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            // anulowanie przez użytkownika nie jest błędem — sprawdzamy ponownie (świeże AppUpdateInfo do kolejnej próby)
            if (result.resultCode != Activity.RESULT_OK) {
                setImmediateStarted(false)
                appContext?.let { refresh(it, automatic = true) }
            }
        }
        launcher = l
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                if (launcher === l) launcher = null
            }
        })
    }

    fun onResume(activity: ComponentActivity) {
        val now = SystemClock.elapsedRealtime()
        // przy KAŻDYM powrocie (zalecenie Google): pobrana do instalacji / natychmiastowa w toku; reszta — bez serii
        val pending = mutableState.value == PlayUpdateState.Downloaded ||
            mutableState.value is PlayUpdateState.Downloading || immediateStarted()
        if (!pending && lastAutoCheckAtElapsed != Long.MIN_VALUE && now - lastAutoCheckAtElapsed < AUTO_CHECK_MIN_GAP_MILLIS) return
        if (!AppTerms.acceptedAnyVersion(activity)) return
        refresh(activity, automatic = true)
    }

    fun checkNow(context: Context) {
        refresh(context, automatic = false)
    }

    private fun refresh(context: Context, automatic: Boolean, then: ((AppUpdateInfo) -> Unit)? = null) {
        if (!isPlayInstaller(installerOf(context))) {
            mutableState.value = PlayUpdateState.NotFromPlay
            return
        }
        val m = manager ?: run { init(context); manager } ?: run {
            mutableState.value = PlayUpdateState.NotFromPlay
            return
        }
        if (!automatic) mutableState.value = PlayUpdateState.Checking
        scope.launch {
            try {
                val info = m.requestAppUpdateInfo()
                if (automatic) lastAutoCheckAtElapsed = SystemClock.elapsedRealtime() // dopiero po udanym zapytaniu
                if (then != null) { then(info); return@launch }
                when (
                    decidePlayAutoAction(
                        availability = info.updateAvailability(),
                        installStatus = info.installStatus(),
                        priority = info.updatePriority(),
                        immediateAllowed = info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE),
                        immediateStarted = immediateStarted(),
                    )
                ) {
                    PlayAutoAction.SHOW_DOWNLOADED -> mutableState.value = PlayUpdateState.Downloaded
                    PlayAutoAction.SHOW_DOWNLOADING -> {
                        val total = info.totalBytesToDownload()
                        mutableState.value = PlayUpdateState.Downloading(if (total > 0) info.bytesDownloaded().toFloat() / total else null)
                    }
                    PlayAutoAction.RESUME_IMMEDIATE, PlayAutoAction.START_IMMEDIATE -> {
                        mutableState.value = PlayUpdateState.Available(mandatory = true)
                        launch(info, AppUpdateType.IMMEDIATE)
                    }
                    PlayAutoAction.SHOW_AVAILABLE ->
                        mutableState.value = PlayUpdateState.Available(mandatory = info.updatePriority() >= MANDATORY_PRIORITY)
                    PlayAutoAction.NONE -> {
                        setImmediateStarted(false)
                        if (!automatic || mutableState.value == PlayUpdateState.Checking || mutableState.value is PlayUpdateState.Available) {
                            mutableState.value = PlayUpdateState.UpToDate
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: InstallException) {
                when (e.errorCode) {
                    InstallErrorCode.ERROR_APP_NOT_OWNED,
                    InstallErrorCode.ERROR_PLAY_STORE_NOT_FOUND,
                    InstallErrorCode.ERROR_API_NOT_AVAILABLE,
                    -> mutableState.value = PlayUpdateState.NotFromPlay
                    else -> if (!automatic) mutableState.value = PlayUpdateState.Failed("kod błędu ${e.errorCode}")
                }
            } catch (e: Exception) {
                AppLog.warning(TAG, "Sprawdzenie aktualizacji w Google Play nie powiodło się", e)
                // np. Sklep Play wyłączony / w trakcie aktualizacji („Failed to bind to the service.") — szczegóły w dzienniku
                if (!automatic) mutableState.value = PlayUpdateState.Failed("Sklep Google Play nie odpowiada — spróbuj ponownie później")
            }
        }
    }

    /**
     * „Zaktualizuj" w Ustawieniach. Każde AppUpdateInfo może uruchomić aktualizację tylko RAZ (Google), więc zawsze
     * pobieramy świeże: obowiązkowa (priorytet ≥ 4) — natychmiastowa, inna — elastyczna (pobieranie w tle).
     */
    fun startUpdate(context: Context) {
        refresh(context, automatic = false) { info ->
            if (info.updateAvailability() != UpdateAvailability.UPDATE_AVAILABLE) {
                mutableState.value = if (info.installStatus() == InstallStatus.DOWNLOADED) PlayUpdateState.Downloaded else PlayUpdateState.UpToDate
                return@refresh
            }
            val mandatory = info.updatePriority() >= MANDATORY_PRIORITY
            val type = when {
                mandatory && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE) -> AppUpdateType.IMMEDIATE
                info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) -> AppUpdateType.FLEXIBLE
                info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE) -> AppUpdateType.IMMEDIATE
                else -> null
            }
            mutableState.value = PlayUpdateState.Available(mandatory)
            if (type == null) {
                mutableState.value = PlayUpdateState.Failed("Google Play nie pozwala teraz na aktualizację z aplikacji")
            } else {
                launch(info, type)
            }
        }
    }

    private fun launch(info: AppUpdateInfo, type: Int) {
        val m = manager ?: return
        val l = launcher ?: run {
            // aktywność jeszcze nie gotowa / już zamknięta — spróbujemy przy następnym powrocie na ekran
            AppLog.warning(TAG, "Brak aktywności do otwarcia aktualizacji Google Play", IllegalStateException("brak launchera"))
            return
        }
        val started = runCatching {
            m.startUpdateFlowForResult(info, l, AppUpdateOptions.newBuilder(type).build())
        }.onFailure { AppLog.warning(TAG, "Nie udało się otworzyć aktualizacji Google Play", it) }.getOrDefault(false)
        if (started) {
            setImmediateStarted(type == AppUpdateType.IMMEDIATE)
        } else {
            mutableState.value = PlayUpdateState.Failed("Google Play nie otworzył aktualizacji — spróbuj ponownie później")
        }
    }

    /** Instalacja pobranej elastycznej aktualizacji (Google Play restartuje aplikację). */
    fun completeUpdate() {
        val m = manager ?: return
        m.completeUpdate().addOnFailureListener { e ->
            AppLog.warning(TAG, "Instalacja aktualizacji z Google Play nie powiodła się", e)
            mutableState.value = PlayUpdateState.Failed(
                "instalacja nie powiodła się" + ((e as? InstallException)?.errorCode?.let { " (kod błędu $it)" } ?: ""),
            )
        }
    }

    private fun immediateStarted(): Boolean =
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.getBoolean(KEY_IMMEDIATE_STARTED, false) == true

    private fun setImmediateStarted(value: Boolean) {
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit { putBoolean(KEY_IMMEDIATE_STARTED, value) }
    }
}
