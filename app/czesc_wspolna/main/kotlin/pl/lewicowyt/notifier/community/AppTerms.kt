package pl.lewicowyt.notifier.community

import android.content.Context

/**
 * Regulamin APLIKACJI pokazywany przy pierwszym uruchomieniu (zasłona na całym ekranie, jak przy zmianie regulaminu
 * serwera domyślnego). Do chwili akceptacji aplikacja NIE łączy się z serwerem domyślnym (ani nie rejestruje u niego
 * push). Zmiana treści = podniesienie [VERSION] → zgoda zostanie poproszona ponownie.
 * Wersja 2 (1.10): serwer domyślny przeniesiony z Google Cloud na t520 (usługa .onion, tylko przez Tor).
 */
object AppTerms {
    const val VERSION = "2"

    val TEXT: String = """
Regulamin aplikacji lewicowYT

1. Czym jest aplikacja
lewicowYT pokazuje powiadomienia o nowych filmach wybranych twórców YouTube, prowadzi lokalną historię i wyświetla treści z serwerów społeczności. Jest projektem niezależnym — nie jest związana z YouTube ani z Google. Aplikacja jest udostępniana bez gwarancji.

2. Twoje dane
Historia, ustawienia i wybory twórców zostają na Twoim telefonie. Autor aplikacji nie zbiera identyfikatorów urządzenia ani konta, a aplikacja nie zawiera analityki ani reklam od autora.

3. Serwer domyślny
Powiadomienia o nowych filmach dostarcza domyślnie serwer autora aplikacji (nazwa default.lewyt), działający na komputerze autora i dostępny wyłącznie jako usługa ukryta sieci Tor (adres .onion). Jest to serwer DOMYŚLNY — możesz go w każdej chwili zmienić na dowolny inny serwer społeczności w ustawieniach serwerów społeczności.
Akceptując ten regulamin ZEZWALASZ aplikacji na połączenia z serwerem domyślnym. Do czasu akceptacji aplikacja się z nim nie łączy.
Co widzi serwer domyślny: aplikacja łączy się z nim wyłącznie przez Tor, więc nie widzi on Twojego adresu IP. Powiadomienia o nowych filmach przychodzą z jednego, podpisanego kanału wspólnego dla wszystkich użytkowników — w trybie domyślnym serwer nie dostaje od telefonu adresu dostarczania ani klucza. Serwer nie zna wybranych przez Ciebie twórców.
Adres serwera domyślnego aplikacja sprawdza raz na dobę w publicznym, podpisanym rejestrze nazw (przez Tor). Gdy autor przeniesie serwer pod nowy adres, aplikacja zacznie z niego korzystać.
Serwer domyślny ma też własny regulamin; gdy się zmieni, aplikacja poprosi Cię o ponowną zgodę, a do czasu zgody nie będzie z nim współpracować.

4. Inne połączenia sieciowe
Aby działać, aplikacja łączy się z publicznymi stronami i kanałami RSS YouTube, ze szyfrowanym DNS (AdGuard) oraz z GitHubem, gdy sprawdza dostępność aktualizacji — każdy z tych podmiotów widzi Twój adres IP. Z rejestrem nazw .lewyt aplikacja łączy się zawsze przez Tor, a z serwerami społeczności, które dodasz — domyślnie przez Tor (możesz to zmienić w ustawieniach powiadomień); wtedy nie widzą one Twojego adresu IP.

5. Zmiana decyzji
Serwer domyślny możesz zastąpić własnym serwerem głównym w ustawieniach. Brak akceptacji tego regulaminu oznacza, że aplikacja nie będzie korzystać z serwera domyślnego.
""".trimIndent()

    private const val PREFS = "app_terms"
    private const val KEY_ACCEPTED_VERSION = "accepted_version"

    private fun p(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun accepted(c: Context): Boolean = p(c).getString(KEY_ACCEPTED_VERSION, null) == VERSION

    /** Czy użytkownik zaakceptował już WCZEŚNIEJSZĄ wersję (to zmiana regulaminu, a nie pierwsze uruchomienie). */
    fun acceptedEarlierVersion(c: Context): Boolean =
        p(c).getString(KEY_ACCEPTED_VERSION, null).let { it != null && it != VERSION }

    /**
     * W-04: czy użytkownik zaakceptował JAKĄKOLWIEK wersję regulaminu. Wystarcza do połączeń, które były już w wersji 1
     * (sprawdzanie aktualizacji na GitHubie) — zasłona z nową wersją nie pokazuje się komuś, kto ma własny serwer główny,
     * więc wymaganie bieżącej wersji odcinałoby go na stałe od automatycznych aktualizacji.
     */
    fun acceptedAnyVersion(c: Context): Boolean = p(c).getString(KEY_ACCEPTED_VERSION, null) != null

    fun accept(c: Context) {
        p(c).edit().putString(KEY_ACCEPTED_VERSION, VERSION).apply()
    }
}
