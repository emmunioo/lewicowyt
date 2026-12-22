package pl.lewicowyt.notifier.distribution

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import pl.lewicowyt.notifier.BuildConfig
import pl.lewicowyt.notifier.data.PreferencesRepository
import pl.lewicowyt.notifier.network.HttpTextClient
import pl.lewicowyt.notifier.ui.SettingsCardTitle
import pl.lewicowyt.notifier.ui.SwitchSetting
import pl.lewicowyt.notifier.updates.AppUpdateManager
import pl.lewicowyt.notifier.updates.AvailableUpdate
import pl.lewicowyt.notifier.updates.BackgroundUpdateCoordinator
import pl.lewicowyt.notifier.updates.GitHubUpdateChecker
import pl.lewicowyt.notifier.updates.UpdateCheckResult
import pl.lewicowyt.notifier.updates.UpdatePolicy
import pl.lewicowyt.notifier.updates.runBackgroundUpdateCheckIfAllowed
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Punkt rozdziału WERSJI GITHUB (app/github). Ta sama klasa (nazwa i API) istnieje w app/google — kod wspólny
 * (app/czesc_wspolna) woła wyłącznie to API, a Gradle wkompilowuje implementację właściwej wersji.
 *
 * Wersja GitHub: samoaktualizacja z GitHub Releases (sprawdzenie, pobranie, weryfikacja SHA-256/podpisu, systemowy
 * instalator) oraz bezpośrednia prośba o wyłączenie optymalizacji baterii (jedno dotknięcie).
 */
// StaticFieldLeak: menedżer aktualizacji trzyma wyłącznie kontekst APLIKACJI (jak dawniej AppGraph), nie aktywności.
@SuppressLint("StaticFieldLeak")
object Distribution {
    /** nazwa wersji do diagnostyki */
    const val NAME = "github"

    /** Wersja GitHub może poprosić o wyłączenie optymalizacji baterii systemowym oknem (jedno dotknięcie). */
    const val DIRECT_BATTERY_EXEMPTION = true

    /** Wersja GitHub ma samoaktualizację z GitHub Releases (opisy w „Co nowego"). */
    const val SELF_UPDATE = true

    /** Wersja GitHub: pobrana aktualizacja od razu otwiera systemowy instalator — paska na głównym ekranie nie ma. */
    @Composable
    fun UpdateReadyBanner() = Unit

    lateinit var updateChecker: GitHubUpdateChecker
        private set
    lateinit var updateManager: AppUpdateManager
        private set
    lateinit var backgroundUpdateCoordinator: BackgroundUpdateCoordinator
        private set

    /** Wołane z AppGraph.initialize (raz, w procesie aplikacji). */
    fun initialize(appContext: Context, http: HttpTextClient, okHttp: OkHttpClient, preferences: PreferencesRepository) {
        updateChecker = GitHubUpdateChecker(http, BuildConfig.UPDATE_REPOSITORY)
        updateManager = AppUpdateManager(appContext, okHttp)
        backgroundUpdateCoordinator = BackgroundUpdateCoordinator(
            preferences = preferences,
            checker = updateChecker,
            manager = updateManager,
        )
    }

    /** Zadanie startowe procesu (LewicowYTApplication): sprzątanie porzuconego, przygotowanego APK. */
    suspend fun onProcessStart(app: Application) {
        updateManager.removeStalePreparedUpdate()
    }

    /** W-03: kontrola aktualizacji w tle (start procesu, po synchronizacji Historii, po powrocie na ekran). */
    suspend fun checkInBackground(context: Context) {
        runBackgroundUpdateCheckIfAllowed(context)
    }

    /** Wersja GitHub nie potrzebuje niczego przy tworzeniu aktywności (Google Play: rejestracja przepływu aktualizacji). */
    fun onActivityCreated(activity: ComponentActivity) = Unit

    /** Wersja GitHub nie potrzebuje niczego przy powrocie na ekran (Google Play: dokończenie pobranej aktualizacji). */
    fun onActivityResumed(activity: ComponentActivity) = Unit

    /**
     * Zwolnienie z optymalizacji baterii JEDNYM dotknięciem: systemowe okno „Zezwolić na działanie w tle bez
     * ograniczeń?" (ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, uprawnienie w app/github/main/AndroidManifest.xml).
     * Gdy system go nie ma (część nakładek producentów) — ekran ustawień aplikacji, jak w wersji Google Play.
     */
    // BatteryLife: świadomie — tylko wersja GitHub (poza Google Play); uzasadnienie w app/github/main/AndroidManifest.xml
    @SuppressLint("BatteryLife")
    fun openBatteryOptimizationExemption(activity: Activity) {
        val packageUri = "package:${activity.packageName}".toUri()
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri)
        try {
            activity.startActivity(direct)
            return
        } catch (_: ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
        try {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
        } catch (_: ActivityNotFoundException) {
            // brak ekranu ustawień aplikacji — nic więcej nie zrobimy
        }
    }

    /** Karta „Wersja aplikacji" w Ustawieniach → Aktualizacje. */
    @Composable
    fun UpdatesSettingsCard(
        automaticUpdatesEnabled: Boolean,
        onAutomaticUpdatesChange: (Boolean) -> Unit,
    ) {
        val updateState by GitHubUpdates.state.collectAsStateWithLifecycle()
        val uriHandler = LocalUriHandler.current
        Card(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SettingsCardTitle("Wersja aplikacji")
                Text(
                    "Zainstalowana wersja: ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodySmall,
                )
                SwitchSetting(
                    title = "Automatyczne aktualizacje",
                    checked = automaticUpdatesEnabled,
                    onCheckedChange = onAutomaticUpdatesChange,
                )
                Text(
                    "Po włączeniu aplikacja pobiera nowe APK w tle (sprawdza przy starcie, " +
                        "najwyżej co 2 godziny). Instalacja nie otwiera przeglądarki, ale " +
                        "Android wymaga jej potwierdzenia.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(
                    onClick = GitHubUpdates::check,
                    enabled = updateState != UpdateUiState.Checking &&
                        updateState !is UpdateUiState.Downloading,
                ) {
                    if (updateState == UpdateUiState.Checking) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .size(18.dp)
                                .semantics {
                                    contentDescription = "Sprawdzanie aktualizacji"
                                },
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Sprawdzam…")
                    } else {
                        Text("Sprawdź aktualizacje")
                    }
                }
                when (val current = updateState) {
                    UpdateUiState.Idle, UpdateUiState.Checking -> Unit
                    // A-51: bez instrukcji dla dewelopera (użytkownik nic tu nie zmieni)
                    UpdateUiState.NotConfigured -> Text(
                        "Ta kompilacja aplikacji nie ma włączonego sprawdzania aktualizacji.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    is UpdateUiState.UpToDate -> Text(
                        "Masz najnowszą wersję (${current.latestVersion}).",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    is UpdateUiState.Error -> {
                        Text(
                            if (current.update == null) {
                                "Nie udało się sprawdzić aktualizacji: " +
                                    current.message
                            } else {
                                "Nie udało się pobrać aktualizacji: " +
                                    current.message
                            },
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        current.update?.let { update ->
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        GitHubUpdates.downloadAndInstall(update)
                                    },
                                ) {
                                    Text("Spróbuj ponownie")
                                }
                                TextButton(
                                    onClick = {
                                        uriHandler.openUri(update.releasePageUrl)
                                    },
                                ) {
                                    Text("Otwórz stronę wydania")
                                }
                            }
                        }
                    }
                    is UpdateUiState.Available -> {
                        Text(
                            "Dostępna aktualizacja",
                            modifier = Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            "${BuildConfig.VERSION_NAME} → ${current.update.version}",
                            fontWeight = FontWeight.SemiBold,
                        )
                        current.update.apkSizeBytes?.let { size ->
                            Text(
                                "Rozmiar APK: ${formatApkSize(size)}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        when (current.update.policy) {
                            UpdatePolicy.OPTIONAL -> Unit
                            UpdatePolicy.MANDATORY_SECURITY_UPDATE -> Text(
                                "Autor oznaczył to wydanie jako poprawkę bezpieczeństwa — " +
                                    "ta aktualizacja jest obowiązkowa.",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (current.update.releaseNotes.isNotBlank()) {
                            Text("Co nowego", fontWeight = FontWeight.SemiBold)
                            Text(
                                current.update.releaseNotes,
                                maxLines = 5,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        current.update.sha256Digest?.let { digest ->
                            Text(
                                "SHA-256 APK: $digest",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                GitHubUpdates.downloadAndInstall(current.update)
                            },
                        ) {
                            Text("Pobierz aktualizację")
                        }
                        TextButton(
                            onClick = {
                                uriHandler.openUri(current.update.releasePageUrl)
                            },
                        ) {
                            Text("Szczegóły wydania na GitHubie")
                        }
                    }
                    is UpdateUiState.Downloading -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .size(18.dp)
                                    .semantics {
                                        contentDescription = "Pobieranie aktualizacji"
                                    },
                                strokeWidth = 2.dp,
                            )
                            Text("Pobieranie i sprawdzanie APK…")
                        }
                    }
                    is UpdateUiState.ReadyToInstall -> {
                        Text(
                            "APK zostało pobrane i sprawdzone. Potwierdź instalację " +
                                "w systemie Android.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedButton(onClick = GitHubUpdates::openInstaller) {
                            Text("Otwórz instalator ponownie")
                        }
                    }
                }
                Text(
                    "Kontrola aktualizacji w tle odbywa się najwyżej raz na 2 godziny, po akceptacji regulaminu " +
                        "i z poszanowaniem ustawienia danych komórkowych — także przy wyłączonych automatycznych " +
                        "aktualizacjach (sprawdzenie listy wydań na GitHubie, bez pobierania), żeby nie przegapić " +
                        "obowiązkowej poprawki bezpieczeństwa. Przed instalacją aplikacja sprawdza SHA-256 " +
                        "(wydanie bez sumy jest odrzucane), identyfikator, podpis i techniczny numer wersji APK.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    // A-57: tekst zgodny z kodem (M-11) — usunięcie wydania z GitHuba NICZEGO nie wymusza;
                    // obowiązkowa jest tylko aktualizacja z jawnym markerem w opisie wydania.
                    "Aktualizacja jest obowiązkowa tylko wtedy, gdy autor oznaczy nowe wydanie " +
                        "jako poprawkę bezpieczeństwa (znacznik [security-mandatory] w opisie " +
                        "wydania) — wtedy aplikacja pobierze je niezależnie od ustawienia " +
                        "automatycznych aktualizacji i poprosi o instalację. Usunięcie wydania " +
                        "z GitHuba niczego nie wymusza. Każda aktualizacja musi być podpisana " +
                        "tym samym kluczem i mieć wyższy versionCode.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data object NotConfigured : UpdateUiState
    data class UpToDate(val latestVersion: String) : UpdateUiState
    data class Available(val update: AvailableUpdate) : UpdateUiState
    data class Downloading(val update: AvailableUpdate) : UpdateUiState
    data class ReadyToInstall(val update: AvailableUpdate) : UpdateUiState
    data class Error(
        val message: String,
        val update: AvailableUpdate? = null,
    ) : UpdateUiState
}

/**
 * Stan ręcznego sprawdzania i instalacji aktualizacji z GitHub Releases (dawniej w AppViewModel). Żyje tyle co proces
 * — sprawdzenie albo pobieranie nie przerywa się przy obrocie ekranu ani przejściu do innej zakładki.
 */
object GitHubUpdates {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = mutableState.asStateFlow()
    private var lastManualCheckAtMillis = 0L

    fun check() {
        val current = mutableState.value
        if (current == UpdateUiState.Checking || current is UpdateUiState.Downloading) return
        val now = System.currentTimeMillis()
        if (now - lastManualCheckAtMillis < MANUAL_UPDATE_CHECK_INTERVAL_MILLIS) {
            // częste klikanie: krótki wskaźnik i poprzedni wynik (bez kolejnego zapytania do GitHuba)
            mutableState.value = UpdateUiState.Checking
            scope.launch {
                delay(CACHED_CHECK_INDICATOR_MILLIS)
                if (mutableState.value == UpdateUiState.Checking) mutableState.value = current
            }
            return
        }
        lastManualCheckAtMillis = now
        mutableState.value = UpdateUiState.Checking
        scope.launch {
            mutableState.value = try {
                when (val result = withContext(Dispatchers.IO) { Distribution.updateChecker.check(BuildConfig.VERSION_NAME) }) {
                    UpdateCheckResult.NotConfigured -> UpdateUiState.NotConfigured
                    is UpdateCheckResult.UpToDate -> UpdateUiState.UpToDate(result.latestVersion)
                    is UpdateCheckResult.Available -> UpdateUiState.Available(result.update)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                UpdateUiState.Error(error.displayMessage())
            }
        }
    }

    fun downloadAndInstall(update: AvailableUpdate) {
        if (mutableState.value is UpdateUiState.Downloading) return
        mutableState.value = UpdateUiState.Downloading(update)
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Distribution.updateManager.prepare(update) }
                mutableState.value = UpdateUiState.ReadyToInstall(update)
                Distribution.updateManager.launchInstaller()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableState.value = UpdateUiState.Error(message = error.displayMessage(), update = update)
            }
        }
    }

    fun openInstaller() {
        Distribution.updateManager.launchInstaller()
    }
}

private fun Throwable.displayMessage(): String = (message ?: javaClass.simpleName).take(MAX_VISIBLE_ERROR_CHARS)

private fun formatApkSize(bytes: Long): String =
    String.format(Locale.forLanguageTag("pl"), "%.1f MB", bytes / (1024.0 * 1024.0))

private val MANUAL_UPDATE_CHECK_INTERVAL_MILLIS = TimeUnit.MINUTES.toMillis(15)
private const val CACHED_CHECK_INDICATOR_MILLIS = 550L
private const val MAX_VISIBLE_ERROR_CHARS = 500
