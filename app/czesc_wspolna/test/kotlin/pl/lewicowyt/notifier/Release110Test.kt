package pl.lewicowyt.notifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.lewicowyt.notifier.community.CommunityDefaults
import pl.lewicowyt.notifier.community.communityServerId
import pl.lewicowyt.notifier.community.push.CommunityTorClient
import pl.lewicowyt.notifier.community.push.CommunityWakeProcessor
import pl.lewicowyt.notifier.community.registry.LewytRegistry

/** Testy zmian wersji 1.10: Tor domyślnie dla serwerów społeczności, nazwy .lewyt, limit skrótów budzików. */
class Release110Test {
    private val onion = "3gdvyg6vj4zgshojwfvuvduxn3nd4pfctqbtxnykwg22fl5gtkhq7xyd.onion"

    @Test
    fun `serwery w zwykłym internecie idą przez Tora, gdy opcja włączona`() {
        assertTrue(CommunityTorClient.routesViaTor("https://serwer.example.pl:2137/manifest.json", communityViaTor = true))
        assertFalse(CommunityTorClient.routesViaTor("https://serwer.example.pl:2137/manifest.json", communityViaTor = false))
    }

    @Test
    fun `onion zawsze przez Tora, sieć lokalna nigdy`() {
        assertTrue(CommunityTorClient.routesViaTor("http://$onion:2137/manifest.json", communityViaTor = false))
        for (lan in listOf(
            "http://192.168.1.10:2137/manifest.json",
            "http://10.0.2.2:2137/manifest.json",
            "http://serwer.local:2137/manifest.json",
            "http://nas.lan:2137/manifest.json",
            "http://serwer.home.arpa:2137/manifest.json",
            "http://localhost:2137/manifest.json",
            "http://[fd12:3456::1]:2137/manifest.json",
        )) {
            assertFalse("sieć lokalna bezpośrednio: $lan", CommunityTorClient.routesViaTor(lan, communityViaTor = true))
        }
        assertFalse("niepoprawny adres nie idzie nigdzie przez Tora", CommunityTorClient.routesViaTor("nie-adres", communityViaTor = true))
    }

    @Test
    fun `wpis rejestru tylko z HTTPS przyjmowany wyłącznie przy ruchu przez Tora`() {
        val https = LewytRegistry.Entry("serwer.lewyt", null, "https://serwer.example.pl:443/manifest.json", "github:1", 1, 1)
        assertEquals("https://serwer.example.pl/manifest.json", LewytRegistry.acceptableEndpoint(https, communityViaTor = true))
        assertNull(LewytRegistry.acceptableEndpoint(https, communityViaTor = false))
        val both = https.copy(onion = "http://$onion:2137/manifest.json")
        assertEquals("http://$onion:2137/manifest.json", LewytRegistry.acceptableEndpoint(both, communityViaTor = false))
        assertEquals("onion ma pierwszeństwo", "http://$onion:2137/manifest.json", LewytRegistry.acceptableEndpoint(both, communityViaTor = true))
    }

    @Test
    fun `skróty budzików - przeterminowane i nadmiarowe najstarsze ustępują`() {
        val now = 1_000_000L
        val entries = mapOf("stary" to now - 5_000, "a" to now - 300, "b" to now - 200, "c" to now - 100)
        // okno 1000 ms: „stary" poza oknem; limit 3: po dopisaniu nowego ma zostać najwyżej 3 → usuwamy też najstarszy żywy „a"
        assertEquals(setOf("stary", "a"), CommunityWakeProcessor.replayEvictions(entries, now, windowMs = 1_000, maxEntries = 3))
        // bez przepełnienia znikają tylko przeterminowane
        assertEquals(setOf("stary"), CommunityWakeProcessor.replayEvictions(entries, now, windowMs = 1_000, maxEntries = 10))
        // dziwna wartość (nie Long) traktowana jak najstarsza
        assertEquals(setOf("zly"), CommunityWakeProcessor.replayEvictions(mapOf("zly" to "x", "ok" to now), now, windowMs = 1_000, maxEntries = 10))
    }

    @Test
    fun `serwer domyślny 1_10 to t520 przez Tor, dawny GCP jest wycofany`() {
        assertEquals(CommunityDefaults.BUILT_IN_ENDPOINT, CommunityDefaults.ENDPOINT)
        assertTrue(CommunityTorClient.isOnion(CommunityDefaults.ENDPOINT))
        assertTrue("wbudowany adres przechodzi te same reguły co wpis rejestru", CommunityDefaults.isAcceptableDefault(CommunityDefaults.ENDPOINT))
        assertTrue(CommunityDefaults.isDefault(communityServerId(CommunityDefaults.BUILT_IN_ENDPOINT)))
        val gcp = communityServerId(CommunityDefaults.LEGACY_ENDPOINTS.single())
        assertFalse(CommunityDefaults.isDefault(gcp))
        assertTrue(CommunityDefaults.isRetiredDefault(gcp))
        assertFalse("bieżący serwer domyślny nie jest wycofany", CommunityDefaults.isRetiredDefault(CommunityDefaults.SERVER_ID))
        assertFalse(CommunityDefaults.isRetiredDefault(communityServerId("https://inny.example.pl:2137/manifest.json")))
    }

    @Test
    fun `adres serwera domyślnego z rejestru musi być onion albo publicznym HTTPS w postaci znormalizowanej`() {
        assertTrue(CommunityDefaults.isAcceptableDefault("https://serwer.example.pl:2137/manifest.json"))
        assertFalse(CommunityDefaults.isAcceptableDefault("http://192.168.1.5:2137/manifest.json"))
        assertFalse(CommunityDefaults.isAcceptableDefault("http://serwer.example.pl:2137/manifest.json"))
        assertFalse("nieznormalizowany (bez portu)", CommunityDefaults.isAcceptableDefault("http://$onion/manifest.json"))
        assertFalse(CommunityDefaults.isAcceptableDefault("http://abc.onion:2137/manifest.json"))
    }

    @Test
    fun `wersja 1_10`() {
        // porównanie z betami (automat aktualizacji z GitHuba) — app/github/test: ReleaseVersion110Test
        assertEquals("1.10", BuildConfig.VERSION_NAME)
    }
}
