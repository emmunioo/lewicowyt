package pl.lewicowyt.notifier.updates

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File

class UpdateInstallActivity : ComponentActivity() {
    private val unknownSourcesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        if (packageManager.canRequestPackageInstalls()) {
            launchSystemInstaller()
        } else {
            Toast.makeText(
                this,
                "Android nie zezwolił aplikacji na instalowanie aktualizacji.",
                Toast.LENGTH_LONG,
            ).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (packageManager.canRequestPackageInstalls()) {
            launchSystemInstaller()
        } else {
            try {
                unknownSourcesLauncher.launch(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        "package:$packageName".toUri(),
                    ),
                )
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(
                    this,
                    "Otwórz ustawienia aplikacji i zezwól na instalowanie nieznanych aplikacji.",
                    Toast.LENGTH_LONG,
                ).show()
                finish()
            }
        }
    }

    private fun launchSystemInstaller() {
        val apk = File(
            File(cacheDir, AppUpdateManager.UPDATE_CACHE_DIRECTORY),
            AppUpdateManager.PENDING_APK_NAME,
        )
        if (!apk.isFile) {
            Toast.makeText(this, "Pobrany plik aktualizacji już nie istnieje.", Toast.LENGTH_LONG)
                .show()
            finish()
            return
        }

        // Audyt WYS-08: plik mógł leżeć w cache od pobrania w tle — przed przekazaniem instalatorowi sprawdzamy, że to wciąż
        // dokładnie ten zweryfikowany APK (suma zapamiętana przy weryfikacji).
        val expected = AppUpdateManager.verifiedApkSha256(this)
        val actual = runCatching { AppUpdateManager.sha256Of(apk) }.getOrNull()
        if (expected == null || actual != expected) {
            apk.delete()
            Toast.makeText(this, "Plik aktualizacji nie przeszedł ponownej weryfikacji — pobierz go jeszcze raz.", Toast.LENGTH_LONG)
                .show()
            finish()
            return
        }

        val uri = FileProvider.getUriForFile(
            this,
            "$packageName.update-files",
            apk,
        )
        val install = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME_TYPE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Audyt: niejawną intencję mogła przejąć dowolna aplikacja deklarująca obsługę plików APK (okno wyboru) i podszyć
        // się pod instalator. Kierujemy ją wprost do instalatora SYSTEMOWEGO; dopiero gdy system żadnego nie wskaże
        // (nietypowe urządzenie), zostaje dawne zachowanie.
        systemInstallerPackage(install)?.let(install::setPackage)
        try {
            startActivity(install)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Na urządzeniu nie znaleziono instalatora APK.", Toast.LENGTH_LONG)
                .show()
        } finally {
            finish()
        }
    }

    /** Pakiet systemowej aplikacji obsługującej instalację APK (tylko aplikacje z obrazu systemu) albo null. */
    @Suppress("DEPRECATION")
    private fun systemInstallerPackage(intent: Intent): String? = runCatching {
        packageManager
            .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY)
            .firstOrNull()?.activityInfo?.packageName
    }.getOrNull()

    private companion object {
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    }
}
