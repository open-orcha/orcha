package io.openorcha.mobile.data

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** The calculations of docs/phone-pairing-protocol.md. Test vectors: tests/data/phone_pairing_vectors.json. */
internal object PairingCrypto {
    const val VERSION = 1
    const val NONCE_BYTES = 32
    val ITERATIONS = 600_000..5_000_000
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val CODE_LENGTH = 8
    private val b64 = Base64.getUrlEncoder().withoutPadding()

    /** A typed or scanned code in its one form, or null when it can't be a code. */
    fun code(typed: String): String? = typed.uppercase(Locale.ROOT).filterNot { it.isWhitespace() || it == '-' }
        .takeIf { it.length == CODE_LENGTH && it.all(ALPHABET::contains) }

    fun b64u(bytes: ByteArray): String = b64.encodeToString(bytes)

    /** 32 bytes of base64url text, or null. */
    fun bytes32(text: String): ByteArray? =
        runCatching { Base64.getUrlDecoder().decode(text) }.getOrNull()?.takeIf { it.size == 32 }

    /** 4 bytes of length, then the bytes. */
    private fun lp(bytes: ByteArray): ByteArray = ByteBuffer.allocate(4 + bytes.size).putInt(bytes.size).put(bytes).array()
    private fun lp(text: String): ByteArray = lp(text.toByteArray(Charsets.UTF_8))

    fun key(code: String, serverNonce: ByteArray, clientNonce: ByteArray, fingerprint: ByteArray, iterations: Int): ByteArray {
        val salt = lp("orcha-pair-v1") + lp(serverNonce) + lp(clientNonce) + lp(fingerprint)
        val spec = PBEKeySpec(code.toCharArray(), salt, iterations, 256)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun phoneProof(key: ByteArray, session: String, label: String, platform: String, replaces: String): String =
        b64u(hmac(key, "phone", session, label, platform, replaces))

    fun macProofFits(
        proof: String, key: ByteArray, session: String, phoneKey: String, deviceId: String, projectId: String, humanId: String,
    ): Boolean {
        val expected = hmac(key, "mac", session, phoneKey, deviceId, projectId, humanId)
        return MessageDigest.isEqual(expected, bytes32(proof) ?: return false)
    }

    private fun hmac(key: ByteArray, vararg fields: String): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            fields.forEach { update(lp(it)) }
            doFinal()
        }
}
