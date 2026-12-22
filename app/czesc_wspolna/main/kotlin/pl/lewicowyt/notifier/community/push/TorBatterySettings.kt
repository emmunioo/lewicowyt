package pl.lewicowyt.notifier.community.push

import android.content.Context
import androidx.core.content.edit

/**
 * Przełącznik „Oszczędny Tor" (1.10, domyślnie WŁĄCZONY).
 *
 * Ustawia w wbudowanym Torze opcję klienta `ReducedConnectionPadding 1`. Podręcznik Tora: „Tor will not hold OR
 * connections open for very long, and will send less padding on these connections" i „This option should be offered
 * via the UI to mobile users for use where bandwidth may be expensive" — węzeł wejściowy przestaje wysyłać do telefonu
 * ruch maskujący, więc radio rzadziej się budzi przy stale otwartym połączeniu z relayem .onion.
 * Koszt: nieco słabsza ochrona przed analizą ruchu na połączeniu z węzłem wejściowym. `ReducedCircuitPadding` celowo
 * NIE jest ustawiany (wyłączałby padding ukrywający obwody .onion, prawie bez zysku dla baterii).
 * Zmiana obejmuje nowe połączenia Tora (padding negocjowany przy otwarciu połączenia) — w pełni po zmianie sieci albo
 * ponownym uruchomieniu aplikacji.
 *
 * SharedPreferences (synchronicznie), bo czyta to konfiguracja Tora przy starcie demona, bez korutyn.
 */
object TorBatterySettings {
    private const val PREFS = "push_settings"
    private const val KEY = "tor_reduced_padding"

    fun isEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY, enabled) }
    }
}
