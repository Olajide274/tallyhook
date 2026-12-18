// This file generates random webhook signing secrets.
package io.tallyhook.webhooks

import java.security.SecureRandom
import java.util.Base64

object SecretGenerator {
    private const val PREFIX = "whsec_"
    private const val SECRET_BYTES = 32

    /** 256 bits of randomness, URL-safe, with a recognizable prefix. */
    fun generate(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(SECRET_BYTES).also { random.nextBytes(it) }
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
