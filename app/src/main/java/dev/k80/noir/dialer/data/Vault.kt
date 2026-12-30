package dev.k80.noir.dialer.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Seals passwords with a key that never leaves the phone's own key store. */
class Vault(private val key: () -> SecretKey = ::phoneKey) {
    @Synchronized
    fun seal(text: String): String {
        val cipher = Cipher.getInstance(WAY).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val sealed = cipher.doFinal(text.toByteArray())
        return Base64.getEncoder().encodeToString(cipher.iv + sealed)
    }

    /** Null if it was sealed on another phone or the key is gone. */
    @Synchronized
    fun open(sealed: String): String? = runCatching {
        val bytes = Base64.getDecoder().decode(sealed)
        val cipher = Cipher.getInstance(WAY).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12)) }
        String(cipher.doFinal(bytes, 12, bytes.size - 12))
    }.getOrNull()

    /** Idempotent field-level AES-256-GCM sealing for SQLite text columns. */
    fun sealField(text: String): String =
        if (text.isEmpty() || text.startsWith(PREFIX)) text else PREFIX + seal(text)

    /** Reads both legacy plaintext and PREFIX-sealed values seamlessly. */
    fun openField(value: String): String =
        if (value.startsWith(PREFIX)) open(value.removePrefix(PREFIX)) ?: "" else value

    @Synchronized
    internal fun encryptBytes(data: ByteArray, offset: Int, len: Int): Pair<ByteArray, ByteArray> {
        val cipher = Cipher.getInstance(WAY).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return cipher.iv to cipher.doFinal(data, offset, len)
    }

    @Synchronized
    internal fun decryptBytes(iv: ByteArray, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(WAY).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        return cipher.doFinal(data)
    }

    companion object {
        const val PREFIX = "enc1:"
        const val WAY = "AES/GCM/NoPadding"
        const val NAME = "noir dialer"

        fun phoneKey(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(NAME, null) as? SecretKey)?.let { return it }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            }.generateKey()
        }
    }
}
