// This file tests secret generation and AES-GCM encryption, tampering and key handling.
package io.tallyhook.webhooks

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

class SecretCipherTest {
    private val key = ByteArray(32) { it.toByte() }
    private val otherKey = ByteArray(32) { (it + 1).toByte() }
    private val cipher = SecretCipher("k1", key)
    private val secret = "whsec_example_secret_value"
    private val context = "endpoint-123"

    @Test
    fun `round trip returns the original secret`() {
        val encrypted = cipher.encrypt(secret, context)
        assertEquals("k1", encrypted.keyId)
        assertEquals(secret, cipher.decrypt(encrypted, context))
    }

    @Test
    fun `ciphertext hides the secret and differs on every encryption`() {
        val first = cipher.encrypt(secret, context)
        val second = cipher.encrypt(secret, context)
        assertFalse(first.ciphertext.contains(secret))
        assertNotEquals(first.ciphertext, second.ciphertext)
    }

    @Test
    fun `a different context fails to decrypt`() {
        val encrypted = cipher.encrypt(secret, context)
        assertThrows(SecretDecryptionException::class.java) { cipher.decrypt(encrypted, "endpoint-999") }
    }

    @Test
    fun `tampered ciphertext fails to decrypt`() {
        val encrypted = cipher.encrypt(secret, context)
        val bytes = Base64.getUrlDecoder().decode(encrypted.ciphertext)
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        val tampered = encrypted.copy(ciphertext = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
        assertThrows(SecretDecryptionException::class.java) { cipher.decrypt(tampered, context) }
    }

    @Test
    fun `wrong key or wrong key id fails to decrypt`() {
        val encrypted = cipher.encrypt(secret, context)
        assertThrows(SecretDecryptionException::class.java) {
            SecretCipher("k1", otherKey).decrypt(encrypted, context)
        }
        assertThrows(SecretDecryptionException::class.java) {
            SecretCipher("k2", key).decrypt(encrypted, context)
        }
    }

    @Test
    fun `garbage and truncated ciphertext fail cleanly`() {
        listOf("", "not base64 !!", "AAAA").forEach { text ->
            assertThrows(SecretDecryptionException::class.java) {
                cipher.decrypt(EncryptedSecret("k1", text), context)
            }
        }
    }

    @Test
    fun `invalid keys and key ids are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { SecretCipher("k1", ByteArray(16)) }
        assertThrows(IllegalArgumentException::class.java) { SecretCipher(" ", key) }
    }

    @Test
    fun `base64 keys are validated without echoing the key`() {
        val good = SecretCipher.fromBase64("k1", Base64.getEncoder().encodeToString(key))
        assertEquals(secret, good.decrypt(cipher.encrypt(secret, context), context))
        val bad = assertThrows(IllegalArgumentException::class.java) { SecretCipher.fromBase64("k1", "%%not-base64%%") }
        assertFalse(bad.message!!.contains("%%not-base64%%"))
        assertThrows(IllegalArgumentException::class.java) {
            SecretCipher.fromBase64("k1", Base64.getEncoder().encodeToString(ByteArray(8)))
        }
    }

    @Test
    fun `generated secrets are prefixed url safe and unique`() {
        val secrets = List(50) { SecretGenerator.generate() }
        assertEquals(50, secrets.toSet().size)
        secrets.forEach {
            assertTrue(it.startsWith("whsec_"))
            assertEquals(49, it.length)
            assertTrue(Regex("^whsec_[A-Za-z0-9_-]{43}$").matches(it))
        }
    }
}
