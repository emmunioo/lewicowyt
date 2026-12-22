package pl.lewicowyt.notifier.distribution

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wersja GitHub: bezpośrednia prośba o wyłączenie optymalizacji baterii i nazwa wersji do diagnostyki. */
class GithubDistributionTest {
    @Test
    fun `wersja GitHub prosi o zwolnienie z optymalizacji baterii jednym dotknięciem`() {
        assertTrue(Distribution.DIRECT_BATTERY_EXEMPTION)
        assertEquals("github", Distribution.NAME)
    }
}
