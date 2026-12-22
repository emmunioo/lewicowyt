package pl.lewicowyt.notifier.power

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.net.toUri
import java.util.Locale

/**
 * Wskazówki „niezawodne powiadomienia" zależne od producenta telefonu (badanie 20.12.2026, tylko twierdzenia, które
 * przeszły weryfikację w źródłach):
 *  - Samsung (One UI): listy „Aplikacje uśpione" (po ok. 3 dniach — ograniczenia zadań, alarmów i usług pierwszoplanowych)
 *    i „Aplikacje w głębokim uśpieniu" (po 16 dniach — aplikacja nie działa w tle, łącznie z powiadomieniami).
 *    Źródło: developer.samsung.com/mobile/app-management.html, samsung.com ANS00088422.
 *  - Xiaomi / Redmi / POCO (MIUI, HyperOS): ekran „Autostart" (com.miui.securitycenter /
 *    com.miui.permcenter.autostart.AutoStartManagementActivity — działa na HyperOS 2) z zapasowymi ścieżkami.
 *    Intencja jest nieudokumentowana, więc każda próba jest w try/catch, a na końcu — ekran ustawień aplikacji.
 *  - Pozostali producenci: dla żadnego nie potwierdziliśmy konkretnych ekranów (twierdzenia o komponentach Huawei, Honor,
 *    vivo i zapasowych Samsunga zostały obalone) — tylko „Bez ograniczeń" i strona dontkillmyapp.com dla marki.
 */
enum class PhoneVendor(val displayName: String, val dontKillMyAppSlug: String?) {
    SAMSUNG("Samsung", "samsung"),
    XIAOMI("Xiaomi / Redmi / POCO", "xiaomi"),
    HUAWEI("Huawei", "huawei"),
    HONOR("Honor", "huawei"),
    OPPO("OPPO", "oppo"),
    REALME("realme", "realme"),
    ONEPLUS("OnePlus", "oneplus"),
    VIVO("vivo", "vivo"),
    MOTOROLA("Motorola", "motorola"),
    SONY("Sony", "sony"),
    ASUS("Asus", "asus"),
    NOKIA("Nokia", "hmd-global"),
    GOOGLE("Google Pixel", "google"),
    OTHER("inny producent", null),
    ;

    /** Strona dontkillmyapp.com z instrukcją dla marki (albo strona główna). */
    val dontKillMyAppUrl: String get() = "https://dontkillmyapp.com/" + (dontKillMyAppSlug ?: "")
}

object VendorBatteryGuide {

    /** Producent z Build.MANUFACTURER / Build.BRAND (Redmi i POCO to marki Xiaomi, Honor — dawniej Huawei). */
    fun vendorOf(manufacturer: String?, brand: String?): PhoneVendor {
        val m = manufacturer.orEmpty().lowercase(Locale.ROOT)
        val b = brand.orEmpty().lowercase(Locale.ROOT)
        fun any(vararg names: String) = names.any { m.contains(it) || b.contains(it) }
        return when {
            any("samsung") -> PhoneVendor.SAMSUNG
            any("xiaomi", "redmi", "poco") -> PhoneVendor.XIAOMI
            any("honor") -> PhoneVendor.HONOR
            any("huawei") -> PhoneVendor.HUAWEI
            any("oneplus") -> PhoneVendor.ONEPLUS
            any("realme") -> PhoneVendor.REALME
            any("oppo") -> PhoneVendor.OPPO
            any("vivo", "iqoo") -> PhoneVendor.VIVO
            any("motorola", "moto") -> PhoneVendor.MOTOROLA
            any("sony") -> PhoneVendor.SONY
            any("asus") -> PhoneVendor.ASUS
            any("hmd", "nokia") -> PhoneVendor.NOKIA
            any("google") -> PhoneVendor.GOOGLE
            else -> PhoneVendor.OTHER
        }
    }

    fun currentVendor(): PhoneVendor = vendorOf(Build.MANUFACTURER, Build.BRAND)

    /** Czy dla producenta mamy przycisk do ekranu autostartu (tylko Xiaomi — jedyna potwierdzona intencja). */
    fun hasAutostartScreen(vendor: PhoneVendor): Boolean = vendor == PhoneVendor.XIAOMI

    /**
     * Kroki dla użytkownika (po polsku). Nazwy menu różnią się między wersjami nakładek, więc tekst mówi „mniej więcej"
     * gdzie szukać, zamiast udawać dokładne ścieżki.
     */
    fun steps(vendor: PhoneVendor, notificationsNeedExternalDistributor: Boolean = false): List<String> {
        val ntfy = if (notificationsNeedExternalDistributor) " To samo zrób dla aplikacji dystrybutora (np. ntfy)." else ""
        return when (vendor) {
            PhoneVendor.SAMSUNG -> listOf(
                "Ustawienia → Bateria (albo „Pielęgnacja urządzenia” → Bateria) → Limity użycia w tle: usuń lewicowYT z list " +
                    "„Aplikacje uśpione” i „Aplikacje w głębokim uśpieniu” i dodaj ją do „Aplikacje nigdy nieusypiane”.$ntfy",
                "Możesz też wyłączyć tam automatyczne usypianie nieużywanych aplikacji — Samsung usypia aplikacje, " +
                    "których nie otwierasz przez kilka dni, a w głębokim uśpieniu nie dostaniesz żadnych powiadomień.",
                "W ustawieniach aplikacji lewicowYT ustaw Bateria → „Bez ograniczeń”.",
            )
            PhoneVendor.XIAOMI -> listOf(
                "Włącz „Autostart” dla lewicowYT (przycisk poniżej otwiera ten ekran).$ntfy",
                "W ustawieniach aplikacji lewicowYT ustaw oszczędzanie baterii na „Bez ograniczeń”.",
                "Po każdej aktualizacji aplikacji sprawdź, czy autostart jest nadal włączony — HyperOS potrafi go wtedy wyłączyć.",
            )
            PhoneVendor.OTHER -> listOf(
                "W ustawieniach aplikacji lewicowYT ustaw użycie baterii na „Bez ograniczeń”.$ntfy",
                "Jeśli telefon nadal opóźnia powiadomienia, zajrzyj na dontkillmyapp.com (po angielsku) i wybierz " +
                    "producenta swojego telefonu — niektóre nakładki mają dodatkowe ustawienia autostartu i pracy w tle.",
            )
            else -> listOf(
                "W ustawieniach aplikacji lewicowYT ustaw użycie baterii na „Bez ograniczeń”.$ntfy",
                "Jeśli telefon nadal opóźnia powiadomienia, zajrzyj do instrukcji dla marki ${vendor.displayName} na " +
                    "dontkillmyapp.com (po angielsku) — niektóre nakładki mają dodatkowe ustawienia autostartu i pracy w tle.",
            )
        }
    }

    /**
     * Intencje ekranu autostartu Xiaomi w kolejności prób: komponent MIUI 12+/HyperOS, akcja MIUI, ekran baterii MIUI (com.miui.powercenter.PowerSettings).
     * (Ostatnia deska ratunku — ekran ustawień aplikacji — jest w [openAutostart].)
     */
    fun xiaomiAutostartIntents(): List<Intent> = listOf(
        Intent().setComponent(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
        ),
        Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT),
        Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.powercenter.PowerSettings")),
    )

    /** Otwiera ekran autostartu (Xiaomi) albo — gdy żaden nie istnieje — ekran ustawień aplikacji. Zwraca true, gdy coś otwarto. */
    fun openAutostart(activity: Activity): Boolean {
        for (intent in xiaomiAutostartIntents()) {
            try {
                activity.startActivity(intent)
                return true
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        return openAppDetails(activity)
    }

    /** Ekran ustawień aplikacji (Bateria, Powiadomienia, Uprawnienia). */
    fun openAppDetails(activity: Activity): Boolean = try {
        activity.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${activity.packageName}".toUri()),
        )
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
