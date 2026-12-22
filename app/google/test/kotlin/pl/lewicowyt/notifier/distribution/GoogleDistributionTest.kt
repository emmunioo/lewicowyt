package pl.lewicowyt.notifier.distribution

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Wersja Google Play: bez bezpośredniej prośby o zwolnienie z optymalizacji baterii (zasady Google Play). */
class GoogleDistributionTest {
    @Test
    fun `wersja Google Play nie prosi o zwolnienie z optymalizacji baterii bezpośrednio`() {
        assertFalse(Distribution.DIRECT_BATTERY_EXEMPTION)
        assertEquals("google", Distribution.NAME)
    }
}
