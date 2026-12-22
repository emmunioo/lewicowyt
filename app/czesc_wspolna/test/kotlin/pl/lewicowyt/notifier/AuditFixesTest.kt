package pl.lewicowyt.notifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.lewicowyt.notifier.community.isPrivateHost
import pl.lewicowyt.notifier.community.push.BroadcastPush
import pl.lewicowyt.notifier.community.push.e2eReplayDigest
import pl.lewicowyt.notifier.community.registry.LewytRegistry
import java.math.BigInteger

/** Testy regresji poprawek z niezależnego audytu aplikacji 1.9.1-beta. */
class AuditFixesTest {
    private val onion = "3gdvyg6vj4zgshojwfvuvduxn3nd4pfctqbtxnykwg22fl5gtkhq7xyd.onion"

    @Test
    fun `KRYT-01 adres onion z rejestru musi mieć host onion, nie podciąg w ścieżce`() {
        assertTrue(LewytRegistry.isValidOnionEndpoint("http://$onion:2137/manifest.json"))
        assertFalse(LewytRegistry.isValidOnionEndpoint("http://127.0.0.1:9251/.onion:1/manifest.json"))
        assertFalse(LewytRegistry.isValidOnionEndpoint("http://192.168.1.1/.onion:1/manifest.json"))
        assertFalse(LewytRegistry.isValidOnionEndpoint("https://$onion/manifest.json"))
        assertFalse(LewytRegistry.isValidOnionEndpoint("http://u:p@$onion:2137/manifest.json"))
        assertFalse(LewytRegistry.isValidOnionEndpoint("http://$onion:2137/manifest.json?x=1"))
        assertFalse(LewytRegistry.isValidOnionEndpoint("http://abc.onion:2137/manifest.json"))
    }

    @Test
    fun `KRYT-01 adres HTTPS z rejestru musi być publiczną domeną`() {
        assertTrue(LewytRegistry.isValidPublicHttpsEndpoint("https://serwer.example.pl:443/manifest.json"))
        assertFalse(LewytRegistry.isValidPublicHttpsEndpoint("https://192.168.1.1/manifest.json"))
        assertFalse(LewytRegistry.isValidPublicHttpsEndpoint("https://8.8.8.8/manifest.json"))
        assertFalse(LewytRegistry.isValidPublicHttpsEndpoint("https://router.local/manifest.json"))
        assertFalse(LewytRegistry.isValidPublicHttpsEndpoint("https://nas.lan/manifest.json"))
        assertFalse(LewytRegistry.isValidPublicHttpsEndpoint("https://$onion/manifest.json"))
        assertFalse(LewytRegistry.isValidPublicHttpsEndpoint("http://serwer.example.pl/manifest.json"))
    }

    @Test
    fun `WYS-06 IPv6 oceniany po bajtach, nie po tekście`() {
        assertFalse("00fc::1 nie jest ULA", isPrivateHost("[fc::1]"))
        assertFalse("0fd0::1 nie jest ULA", isPrivateHost("[fd0::1]"))
        assertTrue(isPrivateHost("[fd12:3456::1]"))
        assertTrue(isPrivateHost("[fc00::1]"))
        assertTrue(isPrivateHost("[fe80::1]"))
        assertTrue(isPrivateHost("[::1]"))
        assertFalse(isPrivateHost("[2001:db8::1]"))
        assertFalse("nazwa DNS na fd nie jest literałem", isPrivateHost("fdroid.org"))
    }

    @Test
    fun `WYS-02 tip równy kursorowi niczego nie wymusza`() {
        assertNull(BroadcastPush.cursorAfterTip(cursor = 500, cursorTs = 1_000, tipSeq = 500, tipTs = 2_000))
        assertEquals(501L, BroadcastPush.cursorAfterTip(cursor = 500, cursorTs = 1_000, tipSeq = 501, tipTs = 2_000))
        // starszy tip (niższy numer i starszy czas) nie cofa kursora
        assertNull(BroadcastPush.cursorAfterTip(cursor = 500, cursorTs = 5_000, tipSeq = 450, tipTs = 4_000))
    }

    @Test
    fun `WYS-04 punkt przeciwny (X, P-Y) daje ten sam klucz powtórki`() {
        val p = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
        val x = ByteArray(32) { (it + 1).toByte() }
        val y = BigInteger(1, ByteArray(32) { (200 - it).toByte() }).mod(p)
        fun point(yv: BigInteger) = byteArrayOf(0x04) + x + yv.toByteArray().let { b ->
            val t = if (b.size > 32) b.copyOfRange(b.size - 32, b.size) else b
            ByteArray(32 - t.size) + t
        }
        val iv = ByteArray(12) { 7 }
        val tag = ByteArray(16) { 9 }
        val ct = "szyfrogram".toByteArray()
        assertEquals(e2eReplayDigest(point(y), iv, ct, tag), e2eReplayDigest(point(p - y), iv, ct, tag))
    }
}
