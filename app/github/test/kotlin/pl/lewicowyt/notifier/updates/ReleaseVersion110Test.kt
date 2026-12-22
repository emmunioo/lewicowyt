package pl.lewicowyt.notifier.updates

import org.junit.Assert.assertTrue
import org.junit.Test

/** Wersja GitHub: automat aktualizacji (także ten w 1.9) musi uznać stabilną 1.10 za nowszą od bet 1.9 i 1.10. */
class ReleaseVersion110Test {
    @Test
    fun `1_10 jest nowsza od bet 1_10 i 1_9`() {
        assertTrue(compareReleaseVersions("1.10-beta", "1.9.1-beta") > 0)
        assertTrue(compareReleaseVersions("1.10-beta", "1.9-beta") > 0)
        assertTrue(compareReleaseVersions("1.10", "1.10-beta") > 0)
        assertTrue(compareReleaseVersions("1.10", "1.9.1-beta") > 0)
        assertTrue(compareReleaseVersions("1.10", "1.9-beta") > 0)
    }
}
