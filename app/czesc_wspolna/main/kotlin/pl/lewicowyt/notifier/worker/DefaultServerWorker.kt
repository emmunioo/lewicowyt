package pl.lewicowyt.notifier.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import pl.lewicowyt.notifier.AppGraph
import pl.lewicowyt.notifier.community.CommunityDefaults
import pl.lewicowyt.notifier.community.push.CommunityPushManager
import pl.lewicowyt.notifier.community.registry.LewytRegistry
import pl.lewicowyt.notifier.bestEffort

/**
 * W-01: dodanie serwera domyślnego w tle, gdy nie udało się przy otwartej aplikacji (Tor jeszcze się uruchamiał, brak
 * zasięgu, serwer chwilowo niedostępny), a użytkownik ją zamknął. Bez serwera domyślnego nie przychodzi żadne
 * powiadomienie o filmie, więc próbę ponawiamy z narastającym odstępem, aż się uda. Przy otwartej aplikacji to samo
 * robi AppViewModel.ensureDefaultServer i po sukcesie anuluje tę pracę.
 *
 * Bramka zgody na regulamin aplikacji siedzi w CommunityRepository.ensureDefaultServer — bez zgody nie ma połączenia.
 */
class DefaultServerWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        AppGraph.initialize(context)
        val repository = AppGraph.communityRepository
        val present = try {
            repository.ensureDefaultServer()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!present) return if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
        LewytRegistry.rememberName(context, CommunityDefaults.ENDPOINT, CommunityDefaults.NAME)
        // odbiór powiadomień włączamy tylko, gdy serwer domyślny jest serwerem głównym (inaczej jest wyłączony)
        if (CommunityDefaults.isDefault(AppGraph.preferences.currentPrimaryServerId())) {
            bestEffort {
                val states = repository.storedServers().map { repository.restoredState(it) }
                CommunityPushManager.syncFromServers(context, states)
            }
        }
        return Result.success()
    }

    companion object {
        private const val NAME = "default-server-ensure"
        private const val MAX_ATTEMPTS = 20
        private const val INITIAL_DELAY_MINUTES = 2L

        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<DefaultServerWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(INITIAL_DELAY_MINUTES, TimeUnit.MINUTES)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build()
            bestEffort {
                WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, request)
            }
        }

        fun cancel(context: Context) {
            bestEffort { WorkManager.getInstance(context).cancelUniqueWork(NAME) }
        }
    }
}
