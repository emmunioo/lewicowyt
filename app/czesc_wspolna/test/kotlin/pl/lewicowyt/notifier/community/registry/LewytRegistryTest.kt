package pl.lewicowyt.notifier.community.registry

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.lewicowyt.notifier.community.registry.LewytRegistry.RegistryException
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

class LewytRegistryTest {
    private fun resource(name: String): String =
        requireNotNull(javaClass.classLoader!!.getResourceAsStream("lewyt/$name")).use { it.readBytes().toString(Charsets.UTF_8) }

    // Pliki pobrane z opublikowanego rejestru (podpisane przez automat na t520 kluczem przypiętym w aplikacji).
    private val liveIndex = resource("indeks.json")
    private val liveD = resource("d.json")
    private val liveTime = JSONObject(JSONObject(liveIndex).getString("m")).getLong("generatedAt") + 1

    @Test
    fun `prawdziwy rejestr — podpis, plik litery i wpis default lewyt`() {
        val index = LewytRegistry.parseIndex(liveIndex, LewytRegistry.PINNED_KEYS, minVersion = 0, nowMillis = liveTime)
        assertEquals(36, index.fragments.size)
        val entries = LewytRegistry.parseFragment(liveD, 'd', index)
        val entry = entries.single { it.name == "default.lewyt" }
        assertTrue(entry.onion!!.startsWith("http://3gdvyg6vj4zgshojwfvuvduxn3nd4pfctqbtxnykwg22fl5gtkhq7xyd.onion:2137/"))
        assertNull(entry.https)
        assertEquals(entry.onion, LewytRegistry.preferredEndpoint(entry))
    }

    @Test
    fun `prawdziwy rejestr — podmiana, obcy klucz, cofnięcie i wygaśnięcie są odrzucane`() {
        val keys = LewytRegistry.PINNED_KEYS
        val code = { block: () -> Unit -> assertThrows(RegistryException::class.java) { block() }.code }
        val index = LewytRegistry.parseIndex(liveIndex, keys, 0, liveTime)
        assertEquals("fragment-niezgodny", code { LewytRegistry.parseFragment(liveD.replace("3gdvyg", "4gdvyg"), 'd', index) })
        assertEquals("fragment-niezgodny", code { LewytRegistry.parseFragment(liveD, 'a', index) })
        assertEquals("indeks-nieznany-klucz", code { LewytRegistry.parseIndex(liveIndex, mapOf("r2" to keys.getValue("r1")), 0, liveTime) })
        val other = mapOf("r1" to "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")
        assertEquals("indeks-podpis", code { LewytRegistry.parseIndex(liveIndex, other, 0, liveTime) })
        assertEquals("indeks-cofniecie", code { LewytRegistry.parseIndex(liveIndex, keys, minVersion = 1_000, nowMillis = liveTime) })
        assertEquals("indeks-wygasl", code { LewytRegistry.parseIndex(liveIndex, keys, 0, nowMillis = Long.MAX_VALUE) })
        val tampered = JSONObject(liveIndex).let { it.put("m", it.getString("m").replace("\"version\":", "\"version\":9")); it.toString() }
        assertEquals("indeks-podpis", code { LewytRegistry.parseIndex(tampered, keys, 0, liveTime) })
    }

    @Test
    fun `nazwy — końcówka lewyt i jej pominięcie`() {
        assertEquals("default.lewyt", LewytRegistry.normalizeName("default"))
        assertEquals("default.lewyt", LewytRegistry.normalizeName(" Default.LEWYT "))
        assertNull(LewytRegistry.normalizeName("a.b.lewyt"))
        assertNull(LewytRegistry.normalizeName("ab.lewyt"))
        assertNull(LewytRegistry.normalizeName("a--b.lewyt"))
        assertTrue(LewytRegistry.looksLikeLewytName("default.lewyt"))
        assertTrue(!LewytRegistry.looksLikeLewytName("serwer.przyklad.pl"))
        assertEquals("rejestr/d.0123456789abcdef.json", LewytRegistry.fragmentPath('d', "0123456789abcdef" + "0".repeat(48)))
    }

    /** Indeks i pliki liter podpisane kluczem testowym w formacie automatu (src/rejestr.js). */
    private class TestRegistry(entriesByLetter: Map<Char, String>) {
        private val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val keys = mapOf("t" to Base64.getUrlEncoder().withoutPadding().encodeToString(pair.public.encoded.takeLast(32).toByteArray()))
        val fragments = LewytRegistry.FRAGMENTS.associateWith { l ->
            "{\"format\":2,\"fragment\":\"$l\",\"servers\":[${entriesByLetter[l] ?: ""}]}\n"
        }

        fun index(version: Long = 3, counts: Map<Char, Int> = emptyMap(), shaOverride: Map<Char, String> = emptyMap()): String {
            val f = LewytRegistry.FRAGMENTS.joinToString(",") { l ->
                val count = counts[l] ?: if (fragments.getValue(l).contains("\"name\"")) 1 else 0
                "\"$l\":{\"sha256\":\"${shaOverride[l] ?: LewytRegistry.sha256Hex(fragments.getValue(l))}\",\"count\":$count}"
            }
            val m = "{\"format\":2,\"version\":$version,\"generatedAt\":1000,\"validUntil\":2000,\"fragments\":{$f}}"
            val sig = Signature.getInstance("Ed25519").apply { initSign(pair.private); update(("lewicowyt/registry-index/v2\n" + m).toByteArray()) }.sign()
            return JSONObject().put("m", m).put("k", "t").put("s", Base64.getUrlEncoder().withoutPadding().encodeToString(sig)).toString()
        }
    }

    private val onion = "http://3gdvyg6vj4zgshojwfvuvduxn3nd4pfctqbtxnykwg22fl5gtkhq7xyd.onion:2137/manifest.json"
    private fun entry(name: String, onionUrl: String? = onion, https: String? = null) =
        "{\"name\":\"$name\",\"onion\":${onionUrl?.let { "\"$it\"" } ?: "null"},\"https\":${https?.let { "\"$it\"" } ?: "null"},\"owner\":\"github:42\",\"added\":1,\"updated\":1}"

    @Test
    fun `wpisy z obcą literą, złym adresem albo niezgodną liczbą są odrzucane`() {
        val code = { r: TestRegistry, l: Char, idx: String -> assertThrows(RegistryException::class.java) {
            LewytRegistry.parseFragment(r.fragments.getValue(l), l, LewytRegistry.parseIndex(idx, r.keys, 0, 1500))
        }.code }
        val foreign = TestRegistry(mapOf('a' to entry("bbb.lewyt")))
        assertEquals("wpis-nazwa", code(foreign, 'a', foreign.index()))
        val badOnion = TestRegistry(mapOf('a' to entry("aaa.lewyt", onionUrl = "http://example.com:2137/manifest.json")))
        assertEquals("wpis-onion", code(badOnion, 'a', badOnion.index()))
        val count = TestRegistry(mapOf('a' to entry("aaa.lewyt")))
        assertEquals("fragment-liczba", code(count, 'a', count.index(counts = mapOf('a' to 2))))
        val ok = TestRegistry(mapOf('a' to entry("aaa.lewyt", onionUrl = null, https = "https://serwer.pl:443/manifest.json")))
        val idx = LewytRegistry.parseIndex(ok.index(), ok.keys, 0, 1500)
        val e = LewytRegistry.parseFragment(ok.fragments.getValue('a'), 'a', idx).single()
        assertEquals("https://serwer.pl:443/manifest.json", LewytRegistry.preferredEndpoint(e))
    }
}
