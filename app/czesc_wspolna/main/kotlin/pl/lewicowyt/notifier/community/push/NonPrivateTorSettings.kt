package pl.lewicowyt.notifier.community.push

import android.content.Context

/**
 * JEDNO źródło prawdy dla przełącznika „Nieprywatny Tor" (1.10).
 *
 * Domyślnie WYŁĄCZONY: cały odbiór powiadomień idzie przez Tor (wbudowany dystrybutor LEP, wspólny kanał przez relay
 * `.onion`). Dopiero po świadomym włączeniu użytkownik może wybrać ścieżki, które Tora omijają:
 *  - ZEWNĘTRZNY dystrybutor UnifiedPush (np. ntfy) — łączy się z własnym serwerem z prawdziwego adresu IP,
 *  - awaryjny push przez Google (FCM) — Google widzi adres IP i to, że urządzenie subskrybuje dany serwer; serwer
 *    `.onion` dostaje FCM tylko wtedy, gdy sam tego wymaga (`push.requiresNonPrivateTor`, opisane w regulaminie).
 * Przy wyłączonym trybie [PushSettings.mode] zawsze zwraca tryb wbudowany, a [PushSettings.fcmFallbackEnabled] — false,
 * niezależnie od zapisanych wcześniej wyborów.
 *
 * Migracja z 1.9.x: kto miał już ustawiony zewnętrzny dystrybutor albo włączony FCM (świadomy wybór), dostaje tryb
 * włączony, żeby powiadomienia nie zniknęły po aktualizacji. Pozostali — wyłączony.
 *
 * SharedPreferences (synchronicznie), bo czyta to warstwa push z workerów/tła, bez korutyn.
 */
object NonPrivateTorSettings {
    private const val PREFS = "push_settings"
    // 1.10: nowy klucz. Dawny „nonprivate_tor_enabled" był domyślnie WŁĄCZONY i dotyczył tylko FCM dla .onion.
    private const val KEY = "nonprivate_tor_v2"

    fun isEnabled(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY)) {
            val migrated = PushSettings.storedModeIsExternal(context) || PushSettings.storedFcmFallback(context)
            prefs.edit().putBoolean(KEY, migrated).apply()
            return migrated
        }
        return prefs.getBoolean(KEY, false)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY, enabled).apply()
    }
}
