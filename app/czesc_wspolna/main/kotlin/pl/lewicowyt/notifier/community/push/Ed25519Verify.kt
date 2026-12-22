package pl.lewicowyt.notifier.community.push

import java.math.BigInteger
import java.security.MessageDigest

/**
 * Weryfikacja podpisów Ed25519 (RFC 8032, sekcja 5.1.7) — czysta implementacja na BigInteger, bez bibliotek.
 * Android natywnie obsługuje Ed25519 dopiero od API 33, a aplikacja wspiera API 26+. Weryfikujemy tylko kilka–kilkanaście
 * wiadomości dziennie, więc prostota i poprawność są ważniejsze niż szybkość (jedna weryfikacja to rząd milisekund).
 * Przetestowane wektorami z RFC 8032 i podpisami z serwera (node:crypto).
 */
object Ed25519Verify {
    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val L: BigInteger = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    private val D: BigInteger = BigInteger.valueOf(-121665).multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P)
    private val SQRT_M1: BigInteger = BigInteger.valueOf(2).modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)
    private val TWO: BigInteger = BigInteger.valueOf(2) // BigInteger.TWO jest dopiero od API 33

    /** Punkt w rozszerzonych współrzędnych (X, Y, Z, T), x = X/Z, y = Y/Z, xy = T/Z. */
    private class Pt(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)

    private val G: Pt = run {
        val gy = BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P)
        val gx = recoverX(gy, 0) ?: error("Ed25519: punkt bazowy")
        Pt(gx, gy, BigInteger.ONE, gx.multiply(gy).mod(P))
    }
    private val IDENTITY = Pt(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

    private fun add(p: Pt, q: Pt): Pt {
        val a = p.y.subtract(p.x).multiply(q.y.subtract(q.x)).mod(P)
        val b = p.y.add(p.x).multiply(q.y.add(q.x)).mod(P)
        val c = TWO.multiply(p.t).multiply(q.t).multiply(D).mod(P)
        val d = TWO.multiply(p.z).multiply(q.z).mod(P)
        val e = b.subtract(a); val f = d.subtract(c); val g = d.add(c); val h = b.add(a)
        return Pt(e.multiply(f).mod(P), g.multiply(h).mod(P), f.multiply(g).mod(P), e.multiply(h).mod(P))
    }

    private fun mul(s: BigInteger, p: Pt): Pt {
        var q = IDENTITY
        var r = p
        var k = s
        while (k.signum() > 0) {
            if (k.testBit(0)) q = add(q, r)
            r = add(r, r)
            k = k.shiftRight(1)
        }
        return q
    }

    private fun equal(p: Pt, q: Pt): Boolean =
        p.x.multiply(q.z).subtract(q.x.multiply(p.z)).mod(P).signum() == 0 &&
            p.y.multiply(q.z).subtract(q.y.multiply(p.z)).mod(P).signum() == 0

    private fun recoverX(y: BigInteger, sign: Int): BigInteger? {
        if (y >= P) return null
        val x2 = y.multiply(y).subtract(BigInteger.ONE).multiply(D.multiply(y).multiply(y).add(BigInteger.ONE).modInverse(P)).mod(P)
        if (x2.signum() == 0) return if (sign == 0) BigInteger.ZERO else null
        var x = x2.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P)
        if (x.multiply(x).subtract(x2).mod(P).signum() != 0) x = x.multiply(SQRT_M1).mod(P)
        if (x.multiply(x).subtract(x2).mod(P).signum() != 0) return null
        if ((if (x.testBit(0)) 1 else 0) != sign) x = P.subtract(x)
        return x
    }

    /** Liczba z bajtów little-endian (bez znaku). */
    private fun le(bytes: ByteArray): BigInteger = BigInteger(1, bytes.reversedArray())

    private fun decodePoint(bytes: ByteArray): Pt? {
        if (bytes.size != 32) return null
        val copy = bytes.copyOf()
        val sign = (copy[31].toInt() shr 7) and 1
        copy[31] = (copy[31].toInt() and 0x7f).toByte()
        val y = le(copy)
        val x = recoverX(y, sign) ?: return null
        return Pt(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    /** Punkt małego rzędu: [8]P = O. Dla takiego klucza podpis z S = 0 przechodzi weryfikację z kofaktorem dla dowolnej wiadomości. */
    private fun isSmallOrder(p: Pt): Boolean = equal(mul(BigInteger.valueOf(8), p), IDENTITY)

    /** Czy [publicKey] to poprawny punkt krzywej, który nie jest małego rzędu (kontrola kluczy z manifestu). */
    fun isUsablePublicKey(publicKey: ByteArray): Boolean = runCatching {
        val point = decodePoint(publicKey) ?: return false
        !isSmallOrder(point)
    }.getOrDefault(false)

    /** true, gdy [signature] (64 B) jest poprawnym podpisem Ed25519 wiadomości [message] kluczem publicznym [publicKey] (32 B). */
    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean = runCatching {
        if (publicKey.size != 32 || signature.size != 64) return false
        val a = decodePoint(publicKey) ?: return false
        val rBytes = signature.copyOfRange(0, 32)
        val r = decodePoint(rBytes) ?: return false
        if (isSmallOrder(a) || isSmallOrder(r)) return false
        val s = le(signature.copyOfRange(32, 64))
        if (s >= L) return false
        val digest = MessageDigest.getInstance("SHA-512").apply {
            update(rBytes); update(publicKey); update(message)
        }.digest()
        val h = le(digest).mod(L)
        // [8][S]B == [8]R + [8][h]A — wersja z kofaktorem (RFC 8032 dopuszcza obie). Dla uczciwie utworzonych podpisów wynik jest
        // taki sam jak bez kofaktora; różnica: tu przechodzi też R z dodanym punktem rzędu 2/4/8 (R + T), którego wersja bez
        // kofaktora nie przyjmie. To nie pozwala podrobić podpisu bez klucza prywatnego — jedynie daje kilka kodowań tego samego.
        val left = mul(BigInteger.valueOf(8), mul(s, G))
        val right = mul(BigInteger.valueOf(8), add(r, mul(h, a)))
        equal(left, right)
    }.getOrDefault(false)
}
