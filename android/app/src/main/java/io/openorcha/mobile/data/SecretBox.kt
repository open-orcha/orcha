package io.openorcha.mobile.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts the keys of the projects before they are saved. [owner] binds a text to its project. */
internal interface SecretBox {
    /** Null when this phone can't encrypt now: then nothing may be saved. */
    fun close(owner: String, secret: String): String?

    /** Null when the text can't be read, for example because the phone lost its Keystore key. */
    fun open(owner: String, closed: String): String?

    companion object {
        /** A seam for tests: a JVM has no Android Keystore. */
        @Volatile var phone: SecretBox = KeystoreBox
    }
}

/** AES-GCM with a key that never leaves the Android Keystore of this phone. */
internal object KeystoreBox : SecretBox {
    private const val STORE = "AndroidKeyStore"
    private const val ALIAS = "embodent_project_keys"
    private const val AES = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12

    @Synchronized private fun key(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    override fun close(owner: String, secret: String): String? = runCatching {
        val cipher = Cipher.getInstance(AES).apply {
            init(Cipher.ENCRYPT_MODE, key(create = true))
            updateAAD(owner.toByteArray())
        }
        val text = cipher.doFinal(secret.toByteArray())
        check(cipher.iv.size == IV_BYTES)
        Base64.encodeToString(cipher.iv + text, Base64.NO_WRAP)
    }.getOrNull()

    override fun open(owner: String, closed: String): String? = runCatching {
        val bytes = Base64.decode(closed, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(AES).apply {
            init(Cipher.DECRYPT_MODE, key(create = false) ?: return null, GCMParameterSpec(128, bytes, 0, IV_BYTES))
            updateAAD(owner.toByteArray())
        }
        String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES))
    }.getOrNull()
}
