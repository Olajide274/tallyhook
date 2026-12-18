// This file signs webhook payloads with HMAC-SHA256 and builds the signature header.
package io.tallyhook.webhooks

import java.nio.charset.StandardCharsets
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Signature scheme: v1 = HMAC-SHA256(secret, "<timestamp>." + raw body), hex encoded. */
object WebhookSigner {
    private const val ALGORITHM = "HmacSHA256"

    fun signature(
        secret: String,
        timestampSeconds: Long,
        body: ByteArray,
    ): String {
        val mac = Mac.getInstance(ALGORITHM)
        mac.init(SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), ALGORITHM))
        mac.update("$timestampSeconds.".toByteArray(StandardCharsets.UTF_8))
        return mac.doFinal(body).joinToString("") { "%02x".format(it) }
    }

    /** One v1 value per active secret, so receivers keep working during a secret rotation. */
    fun header(
        secrets: List<String>,
        timestampSeconds: Long,
        body: ByteArray,
    ): String {
        require(secrets.isNotEmpty()) { "At least one secret is required" }
        val signatures = secrets.joinToString(",") { "v1=" + signature(it, timestampSeconds, body) }
        return "t=$timestampSeconds,$signatures"
    }
}
