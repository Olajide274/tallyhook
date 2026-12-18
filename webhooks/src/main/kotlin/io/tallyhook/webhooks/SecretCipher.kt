// This file encrypts webhook signing secrets at rest with AES-256-GCM.
package io.tallyhook.webhooks

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class EncryptedSecret(
    val keyId: String,
    val ciphertext: String,
)

class SecretDecryptionException(
    message: String,
) : RuntimeException(message)

/**
 * The context (for example the endpoint id) is authenticated but not stored, so a ciphertext
 * moved to another row fails to decrypt. The key itself is never logged or exposed.
 */
class SecretCipher(
    private val keyId: String,
    key: ByteArray,
    private val random: SecureRandom = SecureRandom(),
) {
    private val keySpec: SecretKeySpec

    init {
        require(keyId.isNotBlank()) { "Key id must not be blank" }
        require(key.size == KEY_BYTES) { "Encryption key must be $KEY_BYTES bytes" }
        keySpec = SecretKeySpec(key.copyOf(), "AES")
    }

    fun encrypt(
        plaintext: String,
        context: String,
    ): EncryptedSecret {
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val encrypted = newCipher(Cipher.ENCRYPT_MODE, iv, context).doFinal(plaintext.toByteArray(UTF_8))
        val packed =
            ByteBuffer
                .allocate(iv.size + encrypted.size)
                .put(iv)
                .put(encrypted)
                .array()
        return EncryptedSecret(keyId, Base64.getUrlEncoder().withoutPadding().encodeToString(packed))
    }

    fun decrypt(
        secret: EncryptedSecret,
        context: String,
    ): String =
        decryptOrNull(secret, context)
            ?: throw SecretDecryptionException("Secret could not be decrypted")

    private fun decryptOrNull(
        secret: EncryptedSecret,
        context: String,
    ): String? =
        if (secret.keyId != keyId) {
            null
        } else {
            try {
                val packed = Base64.getUrlDecoder().decode(secret.ciphertext)
                require(packed.size > IV_BYTES)
                val cipher = newCipher(Cipher.DECRYPT_MODE, packed.copyOfRange(0, IV_BYTES), context)
                String(cipher.doFinal(packed, IV_BYTES, packed.size - IV_BYTES), UTF_8)
            } catch (ignored: GeneralSecurityException) {
                null
            } catch (ignored: IllegalArgumentException) {
                null
            }
        }

    private fun newCipher(
        mode: Int,
        iv: ByteArray,
        context: String,
    ): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, keySpec, GCMParameterSpec(TAG_BITS, iv))
            updateAAD(context.toByteArray(UTF_8))
        }

    companion object {
        private const val KEY_BYTES = 32
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128

        /** The error message never echoes the key material. */
        fun fromBase64(
            keyId: String,
            base64Key: String,
        ): SecretCipher {
            val key =
                try {
                    Base64.getDecoder().decode(base64Key.trim())
                } catch (ignored: IllegalArgumentException) {
                    throw IllegalArgumentException("Encryption key must be valid base64")
                }
            return SecretCipher(keyId, key)
        }
    }
}
