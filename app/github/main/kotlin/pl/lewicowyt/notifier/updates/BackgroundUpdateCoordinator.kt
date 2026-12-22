package pl.lewicowyt.notifier.updates

import android.content.Context
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import pl.lewicowyt.notifier.BuildConfig
import pl.lewicowyt.notifier.data.AppSettings
import pl.lewicowyt.notifier.data.PreferencesRepository
import pl.lewicowyt.notifier.AppGraph
import pl.lewicowyt.notifier.community.AppTerms
import pl.lewicowyt.notifier.worker.allowsSync
import pl.lewicowyt.notifier.worker.currentSyncNetworkAccess

/**
 * W-03: sprawdzenie aktualizacji w tle — przy starcie procesu, po synchronizacji Historii i przy powrocie na ekran.
 * Usługa odbioru powiadomień trzyma proces przy życiu całymi dniami, więc sam start procesu nie wystarcza, żeby
 * obowiązkowa poprawka bezpieczeństwa dotarła na czas. Częstość ogranicza rezerwacja w koordynatorze (2 h), brana
 * dopiero po przejściu bramek — pominięte sprawdzenie (brak sieci, brak zgody) jej nie zużywa.
 * Audyt WYS-01: żadnego ruchu do GitHuba przed akceptacją regulaminu aplikacji i z poszanowaniem ustawienia danych
 * komórkowych. W-04: wystarcza zgoda na dowolną wersję regulaminu ([AppTerms.acceptedAnyVersion]).
 */
suspend fun runBackgroundUpdateCheckIfAllowed(context: Context) {
    val app = context.applicationContext
    if (!AppTerms.acceptedAnyVersion(app)) return
    val settings = AppGraph.preferences.current()
    if (!currentSyncNetworkAccess(app).allowsSync(settings.allowMobileData)) return
    pl.lewicowyt.notifier.distribution.Distribution.backgroundUpdateCoordinator.checkAfterYouTubeSync(settings)
}

class BackgroundUpdateCoordinator(
    private val preferences: PreferencesRepository,
    private val checker: GitHubUpdateChecker,
    private val manager: AppUpdateManager,
) {
    suspend fun checkAfterYouTubeSync(settings: AppSettings) {
        if (!preferences.reserveBackgroundUpdateCheck(MIN_BACKGROUND_CHECK_INTERVAL_MILLIS)) {
            return
        }

        try {
            when (val result = checker.check(BuildConfig.VERSION_NAME)) {
                UpdateCheckResult.NotConfigured,
                is UpdateCheckResult.UpToDate,
                -> Unit

                is UpdateCheckResult.Available -> {
                    val mandatory = result.update.policy != UpdatePolicy.OPTIONAL
                    if (settings.automaticUpdatesEnabled || mandatory) {
                        try {
                            val prepared = manager.prepare(result.update)
                            manager.notifyReady(prepared)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            if (mandatory) {
                                manager.notifyMandatoryFailure(
                                    error.message ?: error.javaClass.simpleName,
                                )
                            }
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // wywrotka GitHuba nie może uchodzić za awarię syncu YT ani generować
            // dodatkowych alarmów i zjadać baterii
        }
    }

    private companion object {
        val MIN_BACKGROUND_CHECK_INTERVAL_MILLIS = TimeUnit.HOURS.toMillis(2)
    }
}
