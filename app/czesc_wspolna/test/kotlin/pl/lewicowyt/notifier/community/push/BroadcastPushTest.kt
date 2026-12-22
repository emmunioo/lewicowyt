package pl.lewicowyt.notifier.community.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BroadcastPushTest {
    private fun hex(s: String): ByteArray = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    // RFC 8032, sekcja 7.1, TEST 1 i TEST 2
    @Test
    fun `ed25519 RFC 8032 test vectors verify and tampering fails`() {
        val pk1 = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
        val sig1 = hex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b")
        assertTrue(Ed25519Verify.verify(pk1, ByteArray(0), sig1))
        val pk2 = hex("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c")
        val sig2 = hex("92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00")
        assertTrue(Ed25519Verify.verify(pk2, hex("72"), sig2))
        assertFalse("inna wiadomość", Ed25519Verify.verify(pk2, hex("73"), sig2))
        assertFalse("inny klucz", Ed25519Verify.verify(pk1, hex("72"), sig2))
        val bad = sig2.copyOf().also { it[10] = (it[10].toInt() xor 1).toByte() }
        assertFalse("zmieniony podpis", Ed25519Verify.verify(pk2, hex("72"), bad))
        assertFalse("zła długość", Ed25519Verify.verify(pk2, hex("72"), sig2.copyOf(63)))
    }

    // koperta podpisana przez serwer (node:crypto, tools/keygen + broadcast.js)
    private val pub = "2JEyh/hQ6EYeGfD0aYL8vzYeu3vE2wh3V/YNEFiMxNk="
    private val env = """{"m":"{\"v\":1,\"seq\":42,\"ts\":1794845106366,\"c\":\"UCgL0f77U3iEPSSU-Mv5yV5g\",\"vid\":\"dQw4w9WgXcQ\"}","k":"k1","s":"EY+EW7IpPoHskq2CgSqeCLehfZ+wIP86u+2dcgtUs/rOUlI0Uf4w+2MEB+v4AH6CzFKL3vSWNuj7EH78kGccAw=="}"""

    @Test
    fun `envelope signed by the server verifies and yields the message`() {
        val msg = BroadcastPush.verifyEnvelope(env, mapOf("k1" to pub))
        assertNotNull(msg)
        assertEquals(42L, msg!!.seq)
        assertEquals("UCgL0f77U3iEPSSU-Mv5yV5g", msg.channelId)
        assertEquals("dQw4w9WgXcQ", msg.videoId)
        assertEquals(1794845106366L, msg.ts)
    }

    // wiadomość „nowa treść serwera” (ogłoszenie operatora) — broadcast.makeContentEnvelope serwera
    private val contentPub = "OXtWoQrODPVhHlaOodhRLBKKmMfuCM6hUoqIdDCNP98="
    private val contentEnv = """{"m":"{\"v\":1,\"seq\":7,\"ts\":1795040000000,\"k\":\"content\"}","k":"k1","s":"DYze7xxJOtDEUbmqGohU2zIHWQXZflTf5sr1L82BbtqlmnfRYKuG+jghCleLyORS2k0EMR/0PC0uwtyBOiLZCw=="}"""

    @Test
    fun `content message (announcement) verifies without a video and forgeries are rejected`() {
        val msg = BroadcastPush.verifyEnvelope(contentEnv, mapOf("k1" to contentPub))
        assertNotNull(msg)
        assertTrue(msg!!.content)
        assertEquals(7L, msg.seq)
        assertEquals(1795040000000L, msg.ts)
        assertEquals("", msg.videoId)
        assertNull("zmieniony seq", BroadcastPush.verifyEnvelope(contentEnv.replace("\\\"seq\\\":7", "\\\"seq\\\":8"), mapOf("k1" to contentPub)))
        assertNull("obcy klucz", BroadcastPush.verifyEnvelope(contentEnv, mapOf("k1" to pub)))
        assertFalse("film to nie treść", BroadcastPush.verifyEnvelope(env, mapOf("k1" to pub))!!.content)
    }

    @Test
    fun `forged, re-keyed or unknown-key envelopes are rejected`() {
        assertNull("zmieniony film", BroadcastPush.verifyEnvelope(env.replace("dQw4w9WgXcQ", "xxxxxxxxxxx"), mapOf("k1" to pub)))
        assertNull("zmieniony seq", BroadcastPush.verifyEnvelope(env.replace("\\\"seq\\\":42", "\\\"seq\\\":43"), mapOf("k1" to pub)))
        assertNull("nieznany klucz", BroadcastPush.verifyEnvelope(env, mapOf("k2" to pub)))
        assertNull("obcy klucz", BroadcastPush.verifyEnvelope(env, mapOf("k1" to "Grel4PUYrCXve3+tWNhiAAAAAAAAAAAAAAAAAAAAAAA=")))
        assertNull("śmieci", BroadcastPush.verifyEnvelope("nie json", mapOf("k1" to pub)))
    }

    @Test
    fun `sse parser joins fields, skips comments and keeps event type`() {
        val p = BroadcastPush.SseParser()
        val lines = listOf(": ok", "", "id: 5", "data: {\"a\":1}", "", ":ka", "", "event: resync", "id: 9", "data: {\"lastSeq\":9}", "")
        val events = lines.mapNotNull { p.feed(it) }
        assertEquals(2, events.size)
        assertEquals(BroadcastPush.SseEvent("message", "5", "{\"a\":1}"), events[0])
        assertEquals(BroadcastPush.SseEvent("resync", "9", "{\"lastSeq\":9}"), events[1])
    }

    @Test
    fun `small-order key cannot forge a signature and is not usable`() {
        val identity = ByteArray(32).also { it[0] = 1 }
        val forged = identity + ByteArray(32) // R = O, S = 0
        assertFalse(Ed25519Verify.verify(identity, "dowolna".toByteArray(), forged))
        assertFalse(Ed25519Verify.isUsablePublicKey(identity))
        assertFalse("punkt rzędu 2", Ed25519Verify.isUsablePublicKey(hex("ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f")))
        assertTrue(Ed25519Verify.isUsablePublicKey(hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")))
    }

    @Test
    fun `sse line reader enforces the limit before buffering a whole line`() {
        val ok = okio.Buffer().writeUtf8("abc\r\ndef\nkoniec")
        assertEquals("abc", BroadcastPush.readBoundedLine(ok, 16))
        assertEquals("def", BroadcastPush.readBoundedLine(ok, 16))
        assertEquals("koniec", BroadcastPush.readBoundedLine(ok, 16))
        assertNull(BroadcastPush.readBoundedLine(ok, 16))
        val exact = okio.Buffer().writeUtf8("x".repeat(16) + "\n")
        assertEquals(16, BroadcastPush.readBoundedLine(exact, 16)!!.length)
        val tooLong = okio.Buffer().writeUtf8("x".repeat(17) + "\n")
        assertThrows(BroadcastPush.SseLimitExceededException::class.java) { BroadcastPush.readBoundedLine(tooLong, 16) }
    }

    @Test
    fun `sse parser rejects an event growing past the limit`() {
        val p = BroadcastPush.SseParser(maxDataChars = 10)
        p.feed("data: 12345")
        assertThrows(BroadcastPush.SseLimitExceededException::class.java) { p.feed("data: 678901") }
    }

    @Test
    fun `old signed tip cannot rewind the cursor but a newer one can`() {
        assertEquals(500L, BroadcastPush.cursorAfterTip(100, 1_000, 500, 2_000))
        assertNull("stary tip", BroadcastPush.cursorAfterTip(500, 2_000, 100, 1_000))
        assertNull("tip bez czasu", BroadcastPush.cursorAfterTip(500, 2_000, 100, 0))
        assertEquals("serwer odtworzony z kopii", 100L, BroadcastPush.cursorAfterTip(500, 2_000, 100, 3_000))
    }

    @Test
    fun `sequence gap is detected only between known numbers`() {
        assertFalse(BroadcastPush.hasSeqGap(41, 42))
        assertTrue(BroadcastPush.hasSeqGap(41, 43))
        assertFalse("pierwsze połączenie", BroadcastPush.hasSeqGap(0, 43))
    }

    @Test
    fun `silent sync counts only when it started after the message`() {
        val margin = BroadcastPush.SILENT_SYNC_CLOCK_MARGIN_MS
        val started = 10_000_000L
        assertTrue(BroadcastPush.isSilentSyncFresh(started, started - margin, started + 1_000))
        assertFalse("wiadomość nowsza niż sync", BroadcastPush.isSilentSyncFresh(started, started, started + 1_000))
        assertFalse("sync zbyt dawno", BroadcastPush.isSilentSyncFresh(started, 0, started + BroadcastPush.SILENT_SYNC_MIN_INTERVAL_MS))
        assertFalse("nigdy nie było syncu", BroadcastPush.isSilentSyncFresh(0, 0, started))
    }

    @Test
    fun `cursor resets only when the whole key set is replaced`() {
        assertTrue(BroadcastPush.signingKeysReplaced(setOf("a"), setOf("b")))
        assertFalse("rotacja z zakładką", BroadcastPush.signingKeysReplaced(setOf("a"), setOf("a", "b")))
        assertFalse("pierwsza konfiguracja", BroadcastPush.signingKeysReplaced(emptySet(), setOf("b")))
    }

    @Test
    fun `e2e format is strict and replay digest depends only on ciphertext bytes`() {
        val epk = ByteArray(65).also { it[0] = 4 }
        val iv = ByteArray(12)
        val tag = ByteArray(16)
        assertTrue(isCanonicalE2eParts(epk, iv, tag))
        assertFalse("zły bajt formatu", isCanonicalE2eParts(epk.copyOf().also { it[0] = 5 }, iv, tag))
        assertFalse("za długi epk", isCanonicalE2eParts(epk.copyOf(66), iv, tag))
        assertFalse("zły iv", isCanonicalE2eParts(epk, ByteArray(16), tag))
        assertFalse("zły tag", isCanonicalE2eParts(epk, iv, ByteArray(12)))
        val digest = e2eReplayDigest(epk, iv, byteArrayOf(1, 2), tag)
        assertEquals(digest, e2eReplayDigest(epk.copyOf(), iv.copyOf(), byteArrayOf(1, 2), tag.copyOf()))
        assertFalse(digest == e2eReplayDigest(epk, iv, byteArrayOf(1, 3), tag))
    }
}
