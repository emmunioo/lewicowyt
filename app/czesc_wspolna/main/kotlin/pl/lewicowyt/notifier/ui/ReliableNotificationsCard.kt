package pl.lewicowyt.notifier.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.PowerManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import pl.lewicowyt.notifier.community.push.PushSettings
import pl.lewicowyt.notifier.distribution.Distribution
import pl.lewicowyt.notifier.bestEffort
import pl.lewicowyt.notifier.power.PhoneVendor
import pl.lewicowyt.notifier.power.VendorBatteryGuide

/**
 * Ustawienia → Powiadomienia: stan optymalizacji baterii i wskazówki dla producenta telefonu (Samsung — listy usypiania,
 * Xiaomi — autostart, pozostali — „Bez ograniczeń" + dontkillmyapp.com). Karta jest widoczna zawsze, bo np. Samsung
 * potrafi uśpić aplikację nawet przy wyłączonej optymalizacji baterii.
 */
@Composable
internal fun ReliableNotificationsCard() {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val uriHandler = LocalUriHandler.current
    var ignoringOptimizations by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }
    // powrót z ustawień systemu → odśwież stan
    LifecycleResumeEffect(Unit) {
        ignoringOptimizations = isIgnoringBatteryOptimizations(context)
        onPauseOrDispose { }
    }
    val vendor = remember { VendorBatteryGuide.currentVendor() }
    val externalDistributor = remember { PushSettings.mode(context) == PushSettings.Mode.EXTERNAL }
    // opis zależny od trybu odbioru (natychmiastowy / oszczędny / zewnętrzny dystrybutor)
    val deliveryModeDescription = remember(externalDistributor) {
        when {
            externalDistributor ->
                "Odbiór obsługuje zewnętrzny dystrybutor UnifiedPush (np. ntfy) — jego też dotyczą powyższe ustawienia baterii."
            PushSettings.embedded(context) == PushSettings.Embedded.INSTANT ->
                "Tryb natychmiastowy: usługa pierwszoplanowa trzyma połączenie przez Tor (long-poll, ponowne zapytanie " +
                    "mniej więcej co minutę); po zmianie sieci aplikacja łączy się od razu ponownie."
            else ->
                "Tryb oszczędny: aplikacja sprawdza serwery mniej więcej co 15 minut, bez usługi pierwszoplanowej."
        }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SettingsCardTitle("Niezawodne powiadomienia na tym telefonie")
            Text(
                if (ignoringOptimizations) {
                    "Optymalizacja baterii: wyłączona — aplikacja może odbierać powiadomienia w tle bez ograniczeń."
                } else {
                    "Optymalizacja baterii: włączona — Android może opóźniać powiadomienia albo zatrzymać ich odbiór " +
                        "po zamknięciu aplikacji."
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (ignoringOptimizations) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
            )
            if (!ignoringOptimizations) {
                Button(onClick = { activity?.let(Distribution::openBatteryOptimizationExemption) }) {
                    Text(if (Distribution.DIRECT_BATTERY_EXEMPTION) "Zezwól na działanie w tle" else "Otwórz ustawienia baterii aplikacji")
                }
            }
            if (vendor != PhoneVendor.OTHER) Text("Telefon: ${vendor.displayName}", fontWeight = FontWeight.SemiBold)
            VendorBatteryGuide.steps(vendor, externalDistributor).forEach { step ->
                Row {
                    Text("–  ", style = MaterialTheme.typography.bodySmall)
                    Text(step, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (VendorBatteryGuide.hasAutostartScreen(vendor)) {
                OutlinedButton(onClick = { activity?.let(VendorBatteryGuide::openAutostart) }) {
                    Text("Otwórz ustawienia autostartu")
                }
            }
            OutlinedButton(onClick = { activity?.let(VendorBatteryGuide::openAppDetails) }) {
                Text("Otwórz ustawienia aplikacji")
            }
            // bez przeglądarki openUri rzuca IllegalArgumentException — nie może wywrócić aplikacji
            TextButton(onClick = { bestEffort { uriHandler.openUri(vendor.dontKillMyAppUrl) } }) {
                Text(
                    if (vendor == PhoneVendor.OTHER) {
                        "dontkillmyapp.com — wybierz producenta (po angielsku)"
                    } else {
                        "Instrukcja dla: ${vendor.displayName} (dontkillmyapp.com, po angielsku)"
                    },
                )
            }
            Text(deliveryModeDescription, style = MaterialTheme.typography.bodySmall)
        }
    }
}

internal fun isIgnoringBatteryOptimizations(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
