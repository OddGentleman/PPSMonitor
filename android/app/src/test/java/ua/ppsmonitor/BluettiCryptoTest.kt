package ua.ppsmonitor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement

/** Plays the station's side of the handshake against [BluettiCrypto]. */
class BluettiCryptoTest {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /** Q = d·G on P-256, to check our L1 signatures without a private-key API. */
    private fun publicOf(d: BigInteger): ECPublicKey {
        val spec = BluettiCrypto.p256
        val p = (spec.curve.field as ECFieldFp).p
        fun add(a: Pair<BigInteger, BigInteger>?, b: Pair<BigInteger, BigInteger>?): Pair<BigInteger, BigInteger>? {
            if (a == null) return b
            if (b == null) return a
            val l = if (a.first == b.first) {
                if (a.second != b.second || a.second.signum() == 0) return null
                a.first.pow(2).multiply(BigInteger.valueOf(3)).add(spec.curve.a).multiply(a.second.shiftLeft(1).modInverse(p)).mod(p)
            } else b.second.subtract(a.second).multiply(b.first.subtract(a.first).modInverse(p)).mod(p)
            val x = l.pow(2).subtract(a.first).subtract(b.first).mod(p)
            return x to l.multiply(a.first.subtract(x)).subtract(a.second).mod(p)
        }
        var r: Pair<BigInteger, BigInteger>? = null
        var q: Pair<BigInteger, BigInteger>? = spec.generator.affineX to spec.generator.affineY
        for (bit in 0 until d.bitLength()) {
            if (d.testBit(bit)) r = add(r, q)
            q = add(q, q)
        }
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(r!!.first, r.second), spec)) as ECPublicKey
    }

    private fun prefix(n: Int) = byteArrayOf((n shr 8).toByte(), n.toByte())
    private fun seal(key: ByteArray, iv: ByteArray, msg: ByteArray) =
        prefix(msg.size) + BluettiCrypto.aes(Cipher.ENCRYPT_MODE, key, iv, BluettiCrypto.pad(msg))
    private fun open(key: ByteArray, iv: ByteArray, wire: ByteArray, header: Int = 2): ByteArray {
        val n = ((wire[0].toInt() and 0xff) shl 8) or (wire[1].toInt() and 0xff)
        return BluettiCrypto.aes(Cipher.DECRYPT_MODE, key, iv, wire.copyOfRange(header, wire.size)).copyOf(n)
    }

    @Test fun challengeMatchesReference() {
        // Reference computed independently with Python hashlib from the bluetti-bt-lib algorithm.
        val host = BluettiCrypto()
        val out = host.feed(BluettiCrypto.frame(byteArrayOf(1, 0, 0x11, 0x22, 0x33, 0x44)))
        assertEquals("2a2a02047302afac01d6", hex((out as BluettiCrypto.Send).bytes))
        assertEquals("46a84908a0d0bd2b03934f3509b14599", hex(host.key0ForTests()!!))
        assertFalse(host.ready)
    }

    @Test fun derConversionsRoundTrip() {
        for (lead in listOf(0x00, 0x7f, 0x80, 0xff)) {
            val raw = ByteArray(64) { (it * 7 + 3).toByte() }
            raw[0] = lead.toByte(); raw[32] = (0xff - lead).toByte()
            assertArrayEquals(raw, BluettiCrypto.derToRaw(BluettiCrypto.rawToDer(raw)))
        }
    }

    @Test fun forgedStationKeyIsRejected() {
        val host = BluettiCrypto() // verifies with the published K2 key
        val challenge = byteArrayOf(1, 2, 3, 4)
        host.feed(BluettiCrypto.frame(byteArrayOf(1, 0) + challenge))
        val iv0 = BluettiCrypto.md5(challenge.reversedArray())
        val station = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
        val raw = BluettiCrypto.rawPublic(station.public as ECPublicKey)
        val forged = BluettiCrypto.frame(byteArrayOf(4, 0x80.toByte()) + raw + ByteArray(32) { 1 } + ByteArray(32) { 2 })
        try {
            host.feed(seal(host.key0ForTests()!!, iv0, forged))
            throw AssertionError("forged key accepted")
        } catch (_: SecurityException) {}
        assertFalse(host.ready)
    }

    @Test fun fullHandshakeAndModbus() {
        val host = BluettiCrypto(verifyPeer = false) // the station's K2 private key is not public
        val challenge = byteArrayOf(9, 8, 7, 6)
        host.feed(BluettiCrypto.frame(byteArrayOf(1, 0) + challenge))
        assertTrue(host.started)
        val iv0 = BluettiCrypto.md5(challenge.reversedArray())
        val key0 = host.key0ForTests()!!
        assertEquals(BluettiCrypto.Nothing, host.feed(BluettiCrypto.frame(byteArrayOf(3, 0, 0))))

        // The station sends its key, encrypted with the challenge key, in two notifications.
        val station = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
        val stationRaw = BluettiCrypto.rawPublic(station.public as ECPublicKey)
        val offer = seal(key0, iv0, BluettiCrypto.frame(byteArrayOf(4, 0x80.toByte()) + stationRaw + ByteArray(64)))
        assertEquals(BluettiCrypto.Nothing, host.feed(offer.copyOfRange(0, 20)))
        val answer = host.feed(offer.copyOfRange(20, offer.size)) as BluettiCrypto.Send

        // Our answer: "**" 05 80, our key, and an L1 signature over key + IV0.
        val plain = open(key0, iv0, answer.bytes)
        assertTrue(BluettiCrypto.isKeyExchange(plain))
        assertEquals(5, plain[2].toInt()); assertEquals(0x80.toByte(), plain[3])
        val hostRaw = plain.copyOfRange(4, 68)
        val signer = publicOf(BigInteger(1, BluettiCrypto.hex(BluettiCrypto.PRIVATE_KEY_L1)))
        assertTrue(Signature.getInstance("SHA256withECDSA").run {
            initVerify(signer); update(hostRaw + iv0); verify(BluettiCrypto.rawToDer(plain.copyOfRange(68, 132)))
        })
        assertArrayEquals(BluettiCrypto.hexsum(plain.copyOfRange(2, plain.size - 2)), plain.copyOfRange(plain.size - 2, plain.size))

        // Accepted: both sides now share the ECDH secret.
        assertEquals(BluettiCrypto.Nothing, host.feed(seal(key0, iv0, BluettiCrypto.frame(byteArrayOf(6, 0, 0)))))
        assertTrue(host.ready)
        val secret = KeyAgreement.getInstance("ECDH").run {
            init(station.private); doPhase(BluettiCrypto.publicKey(hostRaw), true); generateSecret()
        }
        assertEquals(32, secret.size)

        // A Modbus request decrypts on the station; a split reply decrypts on the host.
        val request = Bluetti.readCommand(Bluetti.Range(100, 47))
        val wire = host.encrypt(request)
        assertArrayEquals(request, open(secret, BluettiCrypto.md5(wire.copyOfRange(2, 6)), wire, header = 6))
        val reply = byteArrayOf(1, 3, 2, 0, 64, 0x79, 0x84.toByte())
        val seed = byteArrayOf(1, 2, 3, 4)
        val back = prefix(reply.size) + seed + BluettiCrypto.aes(Cipher.ENCRYPT_MODE, secret, BluettiCrypto.md5(seed), BluettiCrypto.pad(reply))
        assertEquals(BluettiCrypto.Nothing, host.feed(back.copyOfRange(0, 9)))
        assertArrayEquals(reply, (host.feed(back.copyOfRange(9, back.size)) as BluettiCrypto.Data).bytes)
    }
}
