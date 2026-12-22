package pl.lewicowyt.notifier.community.push

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Strażnik podziału kodu na trzy katalogi (app/czesc_wspolna, app/github, app/google): wydania z GitHuba
 * (arm64/armv7/x64/universal) i z Google Play (`google`) MUSZĄ mieć ten sam system powiadomień. Wersje mogą różnić się
 * WYŁĄCZNIE sposobem aktualizacji i prośbą o zwolnienie z optymalizacji baterii (pakiety `distribution` i `updates`).
 * Test nie przepuści zmiany, która by to złamała, np.:
 *  - kodu poza `distribution`/`updates` w app/github albo app/google (mógłby podmienić klasy push),
 *  - nowego katalogu z kodem obok trzech dozwolonych (albo powrotu app/src),
 *  - nakładki manifestu wersji z czymkolwiek poza dozwolonymi elementami,
 *  - wariantu `google` z dodatkowymi ustawieniami (np. innym BuildConfig dla push),
 *  - kodu powiadomień zależnego od wersji (BuildConfig.FLAVOR, UPDATE_REPOSITORY, Distribution).
 */
class PushParityTest {
    // testy jednostkowe Androida startują w katalogu modułu (app/); na wszelki wypadek obsługujemy też katalog główny
    private val module: File = listOf(File("."), File("app"))
        .map { it.absoluteFile }
        .firstOrNull { File(it, "czesc_wspolna/main/AndroidManifest.xml").isFile }
        ?: error("nie znaleziono modułu app (katalog roboczy: ${File(".").absolutePath})")

    @Test
    fun `cały kod aplikacji jest w trzech katalogach`() {
        assertTrue("app/src nie może wrócić — kod jest w czesc_wspolna/github/google", !File(module, "src").exists())
        // katalog z kodem = ma podkatalog main/ albo test/ (wyjścia kreatora podpisu, np. app/x64/release, się nie liczą)
        val codeDirs = module.listFiles().orEmpty()
            .filter { it.isDirectory && !it.name.startsWith(".") && it.name != "build" }
            .filter { File(it, "main").isDirectory || File(it, "test").isDirectory }
            .map { it.name }.toSet()
        assertEquals(setOf("czesc_wspolna", "github", "google"), codeDirs)
    }

    @Test
    fun `w katalogach wersji są tylko dozwolone pliki (aktualizacje i bateria)`() {
        // KAŻDY plik, nie tylko .kt: zasób albo asset w katalogu wersji podmieniłby wspólny tylko w jednej wersji
        // (np. network_security_config, nazwy kanałów powiadomień) — powiadomienia muszą być identyczne
        val pkg = "kotlin/pl/lewicowyt/notifier"
        val allowed = mapOf(
            "github" to listOf(
                Regex("main/AndroidManifest\\.xml"),
                Regex("main/res/xml/update_file_paths\\.xml"),
                Regex("main/$pkg/(distribution|updates)/[A-Za-z0-9]+\\.kt"),
                Regex("test/$pkg/(distribution|updates)/[A-Za-z0-9]+Test\\.kt"),
                Regex("test/resources/vcdiff/[a-z.]+"),
            ),
            "google" to listOf(
                Regex("main/AndroidManifest\\.xml"),
                Regex("main/$pkg/distribution/[A-Za-z0-9]+\\.kt"),
                Regex("test/$pkg/distribution/[A-Za-z0-9]+Test\\.kt"),
            ),
        )
        for ((version, rules) in allowed) {
            val root = File(module, version)
            val offenders = root.walkTopDown()
                .filter { it.isFile }
                .map { it.relativeTo(root).invariantSeparatorsPath }
                .filterNot { it.startsWith("release/") } // wyjście kreatora podpisu Android Studio, nie kod
                .filterNot { path -> rules.any { it.matches(path) } }
                .toList()
            assertTrue("Niedozwolone pliki w app/$version: $offenders", offenders.isEmpty())
        }
    }

    @Test
    fun `nakładka manifestu Google Play nic nie dodaje`() {
        val elements = manifestElements("google/main/AndroidManifest.xml")
        assertEquals("nakładka google może mieć tylko puste <application>", emptySet<String>(), elements)
    }

    @Test
    fun `nakładka manifestu GitHub dodaje tylko samoaktualizację i prośbę o zwolnienie z optymalizacji baterii`() {
        assertEquals(
            setOf(
                "uses-permission:android.permission.REQUEST_INSTALL_PACKAGES",
                "uses-permission:android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
                "queries/intent:android.intent.action.VIEW application/vnd.android.package-archive",
                "activity:.updates.UpdateInstallActivity",
                "provider:androidx.core.content.FileProvider \${applicationId}.update-files",
            ),
            manifestElements("github/main/AndroidManifest.xml"),
        )
        // te uprawnienia NIE mogą wrócić do części wspólnej (trafiłyby do wersji Google Play)
        val common = File(module, "czesc_wspolna/main/AndroidManifest.xml").readText()
        assertTrue(listOf("REQUEST_INSTALL_PACKAGES", "UpdateInstallActivity", "update-files").none { it in common.substringAfter("-->") })
        assertTrue("<uses-permission android:name=\"android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS\"" !in common)
    }

    @Test
    fun `wariant google różni się tylko brakiem repozytorium aktualizacji z GitHuba`() {
        val gradle = File(module, "build.gradle.kts").readText()
        val block = Regex("""create\("google"\)\s*\{(.*?)\n\s{8}\}""", RegexOption.DOT_MATCHES_ALL).find(gradle)
            ?.groupValues?.get(1) ?: error("brak wariantu google w build.gradle.kts")
        val statements = block.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("//") }
        assertEquals(
            listOf(
                "dimension = \"abi\"",
                "ndk { abiFilters += listOf(\"arm64-v8a\", \"armeabi-v7a\", \"x86_64\") }",
                "buildConfigField(\"String\", \"UPDATE_REPOSITORY\", \"\\\"\\\"\")",
            ),
            statements,
        )
    }

    @Test
    fun `kod powiadomień nie zależy od wersji dystrybucji`() {
        val roots = listOf(
            "community/push", "notifications", "messaging", "community/CommunityDefaults.kt",
        ).map { File(module, "czesc_wspolna/main/kotlin/pl/lewicowyt/notifier/$it") }
        val offenders = roots.flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
            .filter { f -> FLAVOR_MARKERS.any { it in f.readText() } }
            .map { it.name }
        assertTrue("Kod powiadomień zależy od wersji dystrybucji: $offenders", offenders.isEmpty())
        assertTrue("nie znaleziono kodu powiadomień", roots.all { it.exists() })
    }

    /** Elementy nakładki manifestu jako „tag:android:name [authorities|mimeType]" (bez pustego <application>). */
    private fun manifestElements(path: String): Set<String> {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File(module, path))
        val out = HashSet<String>()
        fun children(e: Element) = (0 until e.childNodes.length).map { e.childNodes.item(it) }.filterIsInstance<Element>()
        for (c in children(doc.documentElement)) {
            when (c.tagName) {
                "application" -> {
                    assertTrue("<application> w nakładce nie może mieć atrybutów", c.attributes.length == 0)
                    children(c).forEach { a ->
                        out += "${a.tagName}:" + (a.getAttributeNS(ANDROID, "name") + " " + a.getAttributeNS(ANDROID, "authorities")).trim()
                    }
                }
                "queries" -> children(c).forEach { q ->
                    val action = children(q).firstOrNull { it.tagName == "action" }?.getAttributeNS(ANDROID, "name").orEmpty()
                    val mime = children(q).firstOrNull { it.tagName == "data" }?.getAttributeNS(ANDROID, "mimeType").orEmpty()
                    out += "queries/${q.tagName}:$action $mime".trim()
                }
                else -> out += "${c.tagName}:" + c.getAttributeNS(ANDROID, "name")
            }
        }
        return out
    }

    private companion object {
        const val ANDROID = "http://schemas.android.com/apk/res/android"
        val FLAVOR_MARKERS = listOf("BuildConfig.FLAVOR", "SELF_UPDATE", "UPDATE_REPOSITORY", "Distribution.")
    }
}
