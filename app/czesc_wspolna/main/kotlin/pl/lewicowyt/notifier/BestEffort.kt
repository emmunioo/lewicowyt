package pl.lewicowyt.notifier

import kotlin.coroutines.cancellation.CancellationException

/**
 * Wykonuje działanie „na ile się da": każdy błąd (także [Error], np. LinkageError z biblioteki natywnej) jest
 * pomijany — ALE anulowanie korutyny ([CancellationException]) przechodzi dalej.
 *
 * Zastępuje wzorzec `runCatching { … }` używany jako instrukcja. `runCatching` połyka również anulowanie, przez co
 * anulowana korutyna (zamknięty ekran, zatrzymana usługa, przerwana praca WorkManagera) wykonywała dalej kolejne kroki
 * zamiast się zakończyć. Wynik działania jest świadomie pomijany — gdy jest potrzebny, użyj `runCatching` albo try/catch.
 */
inline fun bestEffort(block: () -> Unit) {
    try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        // świadomie pomijamy — działanie typu „spróbuj, a jak się nie uda, trudno"
    }
}

/**
 * Jak `runCatching`, ale anulowanie korutyny ([CancellationException]) przechodzi dalej zamiast trafić do wyniku jako
 * porażka. Do bloków wołających funkcje `suspend`, których wynik (albo wartość domyślna przy błędzie) jest potrzebny —
 * `runCatching` zamieniał tam anulowanie w zwykły błąd i kod wykonywał dalej kolejne kroki (np. notował awarię relaya
 * albo planował ponowienie przy samym zamykaniu ekranu czy usługi).
 */
inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        Result.failure(error)
    }
