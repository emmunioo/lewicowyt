package pl.lewicowyt.notifier.network

import android.content.Context

/**
 * Ustawienia prywatności sieci czytane synchronicznie (SharedPreferences) z warstwy sieci i push — bez korutyn.
 *
 * - [strictDns]: awaria szyfrowanego DNS (AdGuard DoH) NIE przełącza już na jawny DNS systemu; kto blokuje dwa adresy
 *   IP resolvera, nie dowie się wtedy nazw hostów (audyt T-09). Domyślnie wyłączone — priorytetem jest łączność.
 * - [communityViaTor] (1.10, domyślnie WŁĄCZONE): CAŁY ruch do serwerów społeczności w zwykłym internecie — manifest,
 *   pliki treści, obrazy, audio, rejestracja push i odbiór budzików — idzie przez wbudowany Tor, tak jak do `.onion`.
 *   Operator serwera (i hostingu) nie widzi adresu IP i nie połączy starej i nowej tożsamości po adresie (dawne T-10
 *   „Rejestruj push przez Tor” obejmowało tylko rejestrację). Gdy Tor nie jest gotowy, połączenie czeka albo się nie
 *   odbywa (fail-closed) — nigdy nie idzie bezpośrednio. Sieć lokalna (serwer testowy w LAN) zawsze bezpośrednio.
 */
object PrivacySettings {
    private const val PREFS = "privacy_settings"
    private const val KEY_STRICT_DNS = "strict_dns"
    // 1.10: nowy klucz (dawne „register_via_tor” było domyślnie wyłączone i dotyczyło tylko rejestracji)
    private const val KEY_COMMUNITY_VIA_TOR = "community_via_tor"
    private const val KEY_TRUST_USER_CERTS = "trust_user_certificates"

    private fun p(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun strictDns(c: Context): Boolean = p(c).getBoolean(KEY_STRICT_DNS, false)
    fun setStrictDns(c: Context, v: Boolean) = p(c).edit().putBoolean(KEY_STRICT_DNS, v).apply()

    /**
     * UKRYTE (diagnostyka): zaufanie do certyfikatów CA zainstalowanych przez użytkownika, żeby aplikacja działała
     * przez proxy z inspekcją TLS (np. do debugowania własnym proxy). Domyślnie WYŁĄCZONE. Pełne uzasadnienie i zakres
     * — nota dla audytorów w [UserCertificateTrust.kt].
     */
    fun trustUserCertificates(c: Context): Boolean = p(c).getBoolean(KEY_TRUST_USER_CERTS, false)

    fun setTrustUserCertificates(c: Context, v: Boolean) = p(c).edit().putBoolean(KEY_TRUST_USER_CERTS, v).apply()

    fun communityViaTor(c: Context): Boolean = p(c).getBoolean(KEY_COMMUNITY_VIA_TOR, true)
    fun setCommunityViaTor(c: Context, v: Boolean) = p(c).edit().putBoolean(KEY_COMMUNITY_VIA_TOR, v).apply()
}
