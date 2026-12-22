package pl.lewicowyt.notifier

import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import pl.lewicowyt.notifier.community.push.NoWebPushKeys

/** Testy zmian po aktualizacji bibliotek (Kotlin 2.5, UnifiedPush 3.x). */
class LibraryUpgradeTest {
    @Test
    fun `bestEffort pomija zwykle bledy i bledy typu Error`() {
        var after = false
        bestEffort { throw IllegalStateException("x") }
        bestEffort { throw LinkageError("brak biblioteki natywnej") }
        after = true
        assertTrue(after)
    }

    @Test
    fun `bestEffort przepuszcza anulowanie korutyny`() {
        try {
            bestEffort { throw CancellationException("anulowano") }
            fail("anulowanie zostało połknięte")
        } catch (expected: CancellationException) {
            assertEquals("anulowano", expected.message)
        }
    }

    @Test
    fun `runCatchingCancellable zwraca wynik albo blad, ale anulowania nie zamienia w blad`() {
        assertEquals(42, runCatchingCancellable { 42 }.getOrNull())
        assertTrue(runCatchingCancellable<Int> { throw IllegalStateException("x") }.isFailure)
        try {
            runCatchingCancellable<Int> { throw CancellationException("anulowano") }
            fail("anulowanie zamienione w zwykły błąd")
        } catch (expected: CancellationException) {
            assertEquals("anulowano", expected.message)
        }
    }

    @Test
    fun `pusty menedzer kluczy Web Push niczego nie tworzy ani nie odszyfrowuje`() {
        val blob = "szyfrogram-E2E".toByteArray()
        assertNull("budzik ma przejść bez zmian (PushMessage.decrypted = false)", NoWebPushKeys.decrypt("i", blob))
        assertNull("serwer nie dostaje kluczy Web Push", NoWebPushKeys.getPublicKeySet("i"))
        assertTrue("istnieje = biblioteka nie generuje kluczy przy rejestracji", NoWebPushKeys.exists("i"))
        NoWebPushKeys.generate("i")
        NoWebPushKeys.delete("i")
    }
}
