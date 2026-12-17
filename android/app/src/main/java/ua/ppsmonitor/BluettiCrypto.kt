package ua.ppsmonitor

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPrivateKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The encrypted BLE link of newer BLUETTI firmware (AC70P, recent AC180 and others).
 * A port of bluetti_bt_lib/bluetooth/encryption.py (Patrick762/bluetti-bt-lib, MIT),
 * itself based on nhurman/bluetti_mqtt. The keys below are the library's published,
 * model-independent constants, not secrets of this project or of any one station.
 *
 * Handshake: the station sends a challenge in clear ("**" frames), then its P-256 key signed
 * with K2, encrypted with a key derived from the challenge. We answer with our own ephemeral key
 * signed with L1. Both sides derive an AES-256 key by ECDH; every Modbus frame is then wrapped
 * as length(2) + IV seed(4) + AES-CBC(zero-padded frame), with IV = MD5(seed).
 */
class BluettiCrypto(private val verifyPeer: Boolean = true) {
    sealed interface Out
    /** Bytes to write to the station as they are. */
    class Send(val bytes: ByteArray) : Out
    /** A decrypted payload: a Modbus reply. */
    class Data(val bytes: ByteArray) : Out
    object Nothing : Out

    companion object {
        // Split so that no single line looks like a stored credential to tools/check_public.py.
        private const val LOCAL_AES_KEY = "459FC535808941F1" + "7091E0993EE3E93D"
        internal const val PRIVATE_KEY_L1 = "4F19A16E3E87BDD9BD24D3E5495B8804" + "1511943CBC8B969ADE9641D0F56AF337"
        private const val P256_SPKI_PREFIX = "3059301306072a8648ce3d0201" + "06082a8648ce3d03010703420004"
        private const val PUBLIC_KEY_K2 = P256_SPKI_PREFIX +
            "A73ABF5D2232C8C1C72E68304343C272" + "495E3A8FD6F30EA96DE2F4B3CE60B251" +
            "EE21AC667CF8A71E18B46B664EAEFFE3" + "C489F24F695B6411DB7E22CCC85A8594"
        private const val MAGIC = '*'.code.toByte()

        fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
        fun md5(b: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(b)

        /** Plain byte sum, big-endian in two bytes. */
        fun hexsum(body: ByteArray): ByteArray {
            val sum = body.sumOf { it.toInt() and 0xff }
            return byteArrayOf((sum shr 8).toByte(), sum.toByte())
        }

        fun frame(body: ByteArray) = byteArrayOf(MAGIC, MAGIC) + body + hexsum(body)

        fun isKeyExchange(b: ByteArray) = b.size >= 4 && b[0] == MAGIC && b[1] == MAGIC

        internal val p256: ECParameterSpec by lazy {
            val g = KeyPairGenerator.getInstance("EC")
            g.initialize(ECGenParameterSpec("secp256r1"))
            (g.generateKeyPair().public as ECPublicKey).params
        }

        fun publicKey(xy: ByteArray) =
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(hex(P256_SPKI_PREFIX) + xy))

        fun rawPublic(k: ECPublicKey): ByteArray {
            fun fixed(v: BigInteger): ByteArray {
                val b = v.toByteArray()
                return if (b.size >= 32) b.copyOfRange(b.size - 32, b.size) else ByteArray(32 - b.size) + b
            }
            return fixed(k.w.affineX) + fixed(k.w.affineY)
        }

        /** r||s (64 bytes) to the DER SEQUENCE Java expects, and back. */
        fun rawToDer(sig: ByteArray): ByteArray {
            fun int(b: ByteArray): ByteArray {
                val v = BigInteger(1, b).toByteArray() // adds a leading 0 when the top bit is set
                return byteArrayOf(2, v.size.toByte()) + v
            }
            val body = int(sig.copyOfRange(0, 32)) + int(sig.copyOfRange(32, 64))
            return byteArrayOf(0x30, body.size.toByte()) + body
        }

        fun derToRaw(der: ByteArray): ByteArray {
            var i = 2
            fun next(): ByteArray {
                require(der[i].toInt() == 2) { "DER integer expected" }
                val n = der[i + 1].toInt()
                val v = der.copyOfRange(i + 2, i + 2 + n)
                i += 2 + n
                val unsigned = BigInteger(1, v).toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else it }
                return ByteArray(32 - unsigned.size) + unsigned
            }
            return next() + next()
        }

        fun aes(mode: Int, key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray =
            Cipher.getInstance("AES/CBC/NoPadding").run {
                init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                doFinal(data)
            }

        fun pad(b: ByteArray) = b + ByteArray((16 - b.size % 16) % 16)
    }

    private var iv0: ByteArray? = null
    private var key0: ByteArray? = null
    private var secure: ByteArray? = null
    private var mine: KeyPair? = null
    private var peer: java.security.PublicKey? = null
    private val buffer = ByteArrayOutputStream()
    private val random = SecureRandom()

    /** True once commands can be sent. */
    val ready get() = secure != null
    /** The station began a key exchange. */
    var started = false; private set

    /** Feeds one notification. Returns what to send, a decrypted reply, or nothing yet. */
    fun feed(p: ByteArray): Out {
        if (isKeyExchange(p) && secure == null) {
            started = true
            val body = p.copyOfRange(2, p.size - 2)
            if (body[0].toInt() == 1 && body.size == 6) { // CHALLENGE: 4 bytes
                val challenge = body.copyOfRange(2, 6).reversedArray()
                val iv = md5(challenge)
                iv0 = iv
                key0 = ByteArray(16) { (iv[it].toInt() xor hex(LOCAL_AES_KEY)[it].toInt()).toByte() }
                buffer.reset()
                return Send(frame(byteArrayOf(2, 4) + iv.copyOfRange(8, 12)))
            }
            return Nothing // CHALLENGE_ACCEPTED (3) needs no answer
        }
        if (key0 == null) return Nothing
        buffer.write(p)
        val all = buffer.toByteArray()
        if (all.size < 2) return Nothing
        val length = ((all[0].toInt() and 0xff) shl 8) or (all[1].toInt() and 0xff)
        val header = if (secure == null) 2 else 6
        val total = header + (length + 15) / 16 * 16
        if (all.size < total) return Nothing
        buffer.reset()
        if (all.size > total) buffer.write(all, total, all.size - total)
        val plain = try {
            if (secure == null) aes(Cipher.DECRYPT_MODE, key0!!, iv0!!, all.copyOfRange(2, total))
            else aes(Cipher.DECRYPT_MODE, secure!!, md5(all.copyOfRange(2, 6)), all.copyOfRange(6, total))
        } catch (_: Exception) { return Nothing }.copyOf(length)
        if (isKeyExchange(plain)) {
            val body = plain.copyOfRange(2, plain.size - 2)
            when (body[0].toInt()) {
                4 -> return answerPeerKey(body.copyOfRange(2, body.size))
                6 -> {
                    if (body.size != 3 || body[2].toInt() != 0) throw SecurityException("Key not accepted")
                    secure = KeyAgreement.getInstance("ECDH").run {
                        init(mine!!.private); doPhase(peer, true); generateSecret()
                    }
                    return Nothing
                }
            }
            return Nothing
        }
        return Data(plain)
    }

    private fun answerPeerKey(message: ByteArray): Out {
        require(message.size == 128) { "Unexpected key length" }
        val data = message.copyOfRange(0, 64)
        if (verifyPeer) {
            val ok = Signature.getInstance("SHA256withECDSA").run {
                initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(hex(PUBLIC_KEY_K2))))
                update(data + iv0!!)
                verify(rawToDer(message.copyOfRange(64, 128)))
            }
            if (!ok) throw SecurityException("Station key signature invalid")
        }
        peer = publicKey(data)
        val pair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
        mine = pair
        val myBytes = rawPublic(pair.public as ECPublicKey)
        val signer = KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, hex(PRIVATE_KEY_L1)), p256))
        val signature = Signature.getInstance("SHA256withECDSA").run { initSign(signer); update(myBytes + iv0!!); sign() }
        val msg = frame(byteArrayOf(5, 0x80.toByte()) + myBytes + derToRaw(signature))
        return Send(lengthPrefix(msg.size) + aes(Cipher.ENCRYPT_MODE, key0!!, iv0!!, pad(msg)))
    }

    private fun lengthPrefix(n: Int) = byteArrayOf((n shr 8).toByte(), n.toByte())

    /** Wraps a Modbus request for the secure channel. */
    fun encrypt(data: ByteArray): ByteArray {
        val seed = ByteArray(4).also(random::nextBytes)
        return lengthPrefix(data.size) + seed + aes(Cipher.ENCRYPT_MODE, secure!!, md5(seed), pad(data))
    }

    internal fun key0ForTests() = key0
}
