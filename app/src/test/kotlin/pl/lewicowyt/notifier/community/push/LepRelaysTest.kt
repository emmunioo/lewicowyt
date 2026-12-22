package pl.lewicowyt.notifier.community.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LepRelaysTest {
    private val two = listOf("https://relay-1.example", "https://relay-2.example")

    @Test
    fun `single relay is always chosen and empty list yields null`() {
        assertEquals("https://only.example", LepRelays.pick("abc", listOf("https://only.example")))
        assertNull(LepRelays.pick("abc", emptyList()))
    }

    @Test
    fun `same topic and list always give the same relay`() {
        val topic = "0123456789abcdef0123456789abcdef"
        val first = LepRelays.pick(topic, two)
        repeat(50) { assertEquals(first, LepRelays.pick(topic, two)) }
    }

    @Test
    fun `known vectors - first 4 bytes of sha256 as unsigned int modulo size (must stay stable across app versions)`() {
        // sha256("a") -> 0xca978112 = 3398926610 (mod 2 = 0, mod 3 = 2); sha256("b") -> 1042540566 (mod 2 = 0); sha256("c") -> 779955203 (mod 2 = 1, mod 3 = 2)
        assertEquals("https://relay-1.example", LepRelays.pick("a", two))
        assertEquals("https://relay-1.example", LepRelays.pick("b", two))
        assertEquals("https://relay-2.example", LepRelays.pick("c", two))
        val three = listOf("x", "y", "z")
        assertEquals("z", LepRelays.pick("a", three))
        assertEquals("z", LepRelays.pick("c", three))
    }

    @Test
    fun `topics spread over shards roughly evenly`() {
        val rnd = java.util.Random(7)
        val shards = listOf("a", "b", "c")
        val counts = IntArray(3)
        repeat(3000) {
            val topic = (1..16).joinToString("") { "%02x".format(rnd.nextInt(256)) }
            counts[shards.indexOf(LepRelays.pick(topic, shards))] += 1
        }
        counts.forEach { assertTrue("shard share $it", it in 800..1200) }
    }

    @Test
    fun `normalize trims slashes drops blanks and duplicates but keeps order`() {
        assertEquals(
            listOf("https://b.example", "https://a.example"),
            LepRelays.normalize(listOf(" https://b.example/ ", "", "https://a.example", "https://b.example")),
        )
    }
}
