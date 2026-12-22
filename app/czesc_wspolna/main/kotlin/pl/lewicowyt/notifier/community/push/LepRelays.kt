package pl.lewicowyt.notifier.community.push

import java.security.MessageDigest

/**
 * Sharding relaya LEP po TEMACIE. Serwer może zadeklarować kilka relayów (`push.relays`); każdy temat trafia na dokładnie jeden z nich,
 * wybrany deterministycznie ze skrótu tematu — ten sam temat i ta sama lista zawsze dają ten sam relay, więc adres PUBLIKACJI
 * rejestrowany u serwera (`${relay}/lep/pub/${topic}`) i adres ODBIORU (`${relay}/lep/sub/${topic}`) zawsze się zgadzają.
 * Czysta logika (bez Androida) — testowalna jednostkowo.
 */
object LepRelays {
    /** Wybiera relay dla [topic]: `sha256(topic)[0..4) (bez znaku) mod relays.size`. Dla jednego relaya — zawsze on. Pusta lista → null. */
    fun pick(topic: String, relays: List<String>): String? {
        if (relays.isEmpty()) return null
        if (relays.size == 1) return relays[0]
        val d = MessageDigest.getInstance("SHA-256").digest(topic.toByteArray(Charsets.UTF_8))
        val n = ((d[0].toLong() and 0xff) shl 24) or ((d[1].toLong() and 0xff) shl 16) or ((d[2].toLong() and 0xff) shl 8) or (d[3].toLong() and 0xff)
        return relays[(n % relays.size).toInt()]
    }

    /** Oczyszcza adresy relayów: trim, bez końcowego `/`, bez pustych i duplikatów, kolejność zachowana (kolejność = indeksy shardów). */
    fun normalize(raw: List<String>): List<String> =
        raw.map { it.trim().trimEnd('/') }.filter { it.isNotEmpty() }.distinct()
}
