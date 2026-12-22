package pl.lewicowyt.notifier.distribution

import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wersja Google Play: co robić automatycznie po odczycie informacji o aktualizacji z Google Play. */
class PlayUpdatesDecisionTest {
    private fun decide(
        availability: Int,
        status: Int = InstallStatus.UNKNOWN,
        priority: Int = 0,
        immediate: Boolean = true,
        immediateStarted: Boolean = false,
    ) = decidePlayAutoAction(availability, status, priority, immediate, immediateStarted)

    @Test
    fun `pobrana elastyczna aktualizacja czeka na restart — zawsze najpierw`() {
        assertEquals(PlayAutoAction.SHOW_DOWNLOADED, decide(UpdateAvailability.UPDATE_AVAILABLE, InstallStatus.DOWNLOADED, priority = 5))
        assertEquals(PlayAutoAction.SHOW_DOWNLOADED, decide(UpdateAvailability.UPDATE_NOT_AVAILABLE, InstallStatus.DOWNLOADED))
    }

    @Test
    fun `przerwana natychmiastowa aktualizacja jest wznawiana tylko gdy to my ją uruchomiliśmy`() {
        assertEquals(
            PlayAutoAction.RESUME_IMMEDIATE,
            decide(UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS, immediateStarted = true),
        )
    }

    @Test
    fun `elastyczna w toku (Play zwraca IN_PROGRESS dla każdego typu) to pobieranie, nie obowiązkowa natychmiastowa`() {
        for (status in listOf(InstallStatus.PENDING, InstallStatus.DOWNLOADING, InstallStatus.INSTALLING)) {
            assertEquals(
                PlayAutoAction.SHOW_DOWNLOADING,
                decide(UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS, status, priority = 5, immediateStarted = false),
            )
        }
    }

    @Test
    fun `priorytet 4+ (odpowiednik security-mandatory) — natychmiastowa, o ile Google Play na nią pozwala`() {
        assertEquals(PlayAutoAction.START_IMMEDIATE, decide(UpdateAvailability.UPDATE_AVAILABLE, priority = MANDATORY_PRIORITY))
        assertEquals(PlayAutoAction.START_IMMEDIATE, decide(UpdateAvailability.UPDATE_AVAILABLE, priority = 5))
        assertEquals(PlayAutoAction.SHOW_AVAILABLE, decide(UpdateAvailability.UPDATE_AVAILABLE, priority = 5, immediate = false))
    }

    @Test
    fun `zwykła aktualizacja — tylko informacja w ustawieniach, brak — nic`() {
        assertEquals(PlayAutoAction.SHOW_AVAILABLE, decide(UpdateAvailability.UPDATE_AVAILABLE, priority = 0))
        assertEquals(PlayAutoAction.SHOW_AVAILABLE, decide(UpdateAvailability.UPDATE_AVAILABLE, priority = 3))
        assertEquals(PlayAutoAction.NONE, decide(UpdateAvailability.UPDATE_NOT_AVAILABLE))
        assertEquals(PlayAutoAction.NONE, decide(UpdateAvailability.UNKNOWN))
    }

    @Test
    fun `Google Play aktualizuje tylko kopie zainstalowane przez Sklep Play`() {
        assertTrue(isPlayInstaller("com.android.vending"))
        // adb / instalator pakietów / inny sklep / brak informacji
        for (other in listOf(null, "", "com.google.android.packageinstaller", "com.android.shell", "org.fdroid.fdroid", "com.huawei.appmarket")) {
            assertFalse("instalator $other", isPlayInstaller(other))
        }
    }
}
