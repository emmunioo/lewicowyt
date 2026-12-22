package pl.lewicowyt.notifier.community.push

import android.content.Context
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.MessagingReceiver
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PublicKeySet
import org.unifiedpush.android.connector.data.PushMessage
import org.unifiedpush.android.connector.keys.KeyManager
import pl.lewicowyt.notifier.community.toCommunityUrlOrNull

/**
 * Odbiornik ZEWNĘTRZNEGO dystrybutora UnifiedPush (np. ntfy). Budzik obsługujemy od razu (szybka ścieżka przez
 * [PushInbox]); rejestrację endpointu i rotację przejmuje [CommunityPushWorker]. Wątku odbiornika nie blokujemy.
 *
 * UnifiedPush 3.x zaleca `PushService` (biblioteka sama odbiera broadcast i przekazuje go do usługi przez wiązanie).
 * Świadomie zostajemy przy własnym odbiorniku: obsługa budzika trwa w czasie broadcastu ([goAsync], do 9 s), więc
 * system trzyma proces i CPU także w Doze — ścieżka przez `PushService` kończy broadcast od razu po przekazaniu
 * zdarzenia. Odbiornik o priorytecie domyślnym wyłącza odbiornik biblioteki (`MessagingReceiverImpl`, priorytet -500).
 * Biblioteka sprawdza żeton rejestracji (`EXTRA_TOKEN`) przed wywołaniem metod poniżej.
 */
class CommunityPushReceiver : MessagingReceiver() {

    // ta sama „pusta” obsługa kluczy co przy rejestracji (CommunityPushManager) — wymóg biblioteki
    override fun getKeyManager(context: Context): KeyManager = NoWebPushKeys

    /**
     * Audyt ŚR-03: odbiornik jest eksportowany (wymóg UnifiedPush), więc każda aplikacja na telefonie może wysłać mu
     * broadcast. Przyjmujemy komunikaty tylko w trybie ZEWNĘTRZNEGO dystrybutora i tylko dla instancji, które sami
     * zarejestrowaliśmy — w domyślnym trybie wbudowanym ten odbiornik nie ma nic do roboty.
     */
    private fun accepts(context: Context, instance: String): Boolean =
        PushSettings.mode(context) == PushSettings.Mode.EXTERNAL &&
            CommunityPushRegistry.serverForInstance(context, instance) != null

    override fun onNewEndpoint(context: Context, endpoint: PushEndpoint, instance: String) {
        if (!accepts(context, instance)) return
        // UnifiedPush 3.x: adres zastępczy (`temporary`, dystrybutor chwilowo przekierował na inny) też przyjmujemy —
        // gdy główny wróci, przyjdzie kolejne NEW_ENDPOINT. Klucze Web Push (`pubKeySet`) pomijamy: budziki szyfruje
        // nasze własne E2E (CommunityE2E), nie Web Push.
        val url = endpoint.url
        if (url.toCommunityUrlOrNull() == null) return // adres dostarczenia: https (albo .onion / LAN)
        // #8 (M-1): endpoint należy do KONKRETNEJ instancji = konkretnego serwera. Zapisujemy go pod tą
        // instancją (nie wspólnie), a worker ACTION_REGISTER wyśle każdemu serwerowi tylko jego własny adres.
        CommunityPushManager.saveEndpoint(context, instance, url)
        CommunityPushWorker.enqueue(context, CommunityPushWorker.ACTION_REGISTER, instance = instance)
    }

    override fun onMessage(context: Context, message: PushMessage, instance: String) {
        if (!accepts(context, instance)) return
        // treści z pusha nie ufamy — to tylko budzik; świeży manifest apka dociąga sama po HTTPS.
        // `decrypted` mówi tylko o warstwie Web Push biblioteki; nasz szyfrogram E2E i tak sprawdza CommunityWakeProcessor.
        val blob = runCatching { String(message.content, Charsets.UTF_8).takeIf { it.isNotBlank() } }.getOrNull()
        // R-10: instancja UnifiedPush należy do JEDNEGO serwera — to on jest nadawcą (także budzika bez E2E).
        val server = CommunityPushRegistry.serverForInstance(context, instance)
        // SZYBKA ŚCIEŻKA (jak w dystrybutorze wbudowanym): budzik trwale do skrzynki i obsługa OD RAZU, w czasie
        // trwania tego broadcastu (system trzyma blokadę wybudzenia do finish()). Praca WorkManagera miała warunek
        // „sieć dostępna", więc w Doze nawet powiadomienie o filmie — które sieci nie potrzebuje (miniatura jest
        // w ładunku E2E) — czekało na okno serwisowe. Praca zostaje jako siatka bezpieczeństwa.
        if (blob != null && server != null && PushInbox.of(context).put(server, blob)) {
            CommunityPushWorker.enqueueInboxDrain(context, PushInbox.idOf(server, blob))
            val pending = goAsync()
            val app = context.applicationContext
            val work = CommunityWakeProcessor.scope.launch { CommunityWakeProcessor.drainInbox(app) }
            // Broadcast kończymy po obsłudze albo najpóźniej po RECEIVER_BUDGET_MS (< 10 s — limit broadcastu
            // pierwszoplanowego). Obsługi NIE przerywamy: dokończy się w procesie, a gdyby proces zginął, wpis
            // ze skrzynki obsłuży praca-siatka.
            CommunityWakeProcessor.scope.launch {
                try {
                    withTimeoutOrNull(RECEIVER_BUDGET_MS) { work.join() }
                } finally {
                    pending.finish()
                }
            }
            return
        }
        // pusty budzik / nieudany zapis — dawna, trwała ścieżka przez WorkManager (nieznane instancje odrzuca accepts)
        CommunityPushWorker.enqueue(context, CommunityPushWorker.ACTION_REFRESH, blob, instance)
    }

    override fun onRegistrationFailed(context: Context, reason: FailedReason, instance: String) {
        // brak pusha → zostaje fallback-polling; nic nie robimy
    }

    override fun onUnregistered(context: Context, instance: String) {
        if (!accepts(context, instance)) return
        // tylko ta instancja straciła rejestrację — czyścimy JEJ endpoint, inne serwery zostają nietknięte
        CommunityPushRegistry.forgetInstance(context, instance)
    }

    private companion object {
        const val RECEIVER_BUDGET_MS = 9_000L
    }
}

/**
 * UnifiedPush 3.x domyślnie (DefaultKeyManager) tworzy dla każdej rejestracji parę kluczy Web Push w Android Keystore
 * i próbuje nimi odszyfrować KAŻDY budzik. Budziki serwerów społeczności szyfruje nasze własne E2E ([CommunityE2E]),
 * a instancję rotujemy po każdym budziku — klucze Web Push byłyby tylko zbędnymi wpisami w Keystore, a ich odczyt przy
 * odbiorze (wyjątek Keystore poza GeneralSecurityException wywraca odbiornik) — dodatkowym ryzykiem awarii.
 * Ten menedżer nie tworzy kluczy, nie podaje ich serwerowi i niczego nie odszyfrowuje: budzik trafia do nas bez zmian.
 * Wymóg biblioteki: ten sam menedżer przy `UnifiedPush.register`, `unregister` i w odbiorniku.
 */
internal object NoWebPushKeys : KeyManager {
    override fun decrypt(instance: String, sealed: ByteArray): ByteArray? = null
    override fun generate(instance: String) = Unit
    override fun getPublicKeySet(instance: String): PublicKeySet? = null
    override fun exists(instance: String): Boolean = true // nic do wygenerowania
    override fun delete(instance: String) = Unit
}
