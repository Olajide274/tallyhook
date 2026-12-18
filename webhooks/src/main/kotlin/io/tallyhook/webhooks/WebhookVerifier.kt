// This file verifies webhook signatures with constant-time comparison and a replay window.
package io.tallyhook.webhooks

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlin.math.abs

enum class VerifyFailure { MALFORMED_HEADER, TIMESTAMP_OUT_OF_TOLERANCE, NO_MATCHING_SIGNATURE }

sealed interface VerifyResult {
    object Valid : VerifyResult

    data class Invalid(
        val reason: VerifyFailure,
    ) : VerifyResult
}

private data class ParsedHeader(
    val timestamp: Long,
    val signatures: List<String>,
)

/** The current time is passed in, never read here, so the logic stays testable. */
class WebhookVerifier(
    private val toleranceSeconds: Long = DEFAULT_TOLERANCE_SECONDS,
) {
    fun verify(
        header: String,
        body: ByteArray,
        secrets: List<String>,
        nowSeconds: Long,
    ): VerifyResult {
        val parsed = parse(header) ?: return VerifyResult.Invalid(VerifyFailure.MALFORMED_HEADER)
        return evaluate(parsed, body, secrets, nowSeconds)
    }

    private fun evaluate(
        parsed: ParsedHeader,
        body: ByteArray,
        secrets: List<String>,
        nowSeconds: Long,
    ): VerifyResult =
        when {
            abs(nowSeconds - parsed.timestamp) > toleranceSeconds ->
                VerifyResult.Invalid(VerifyFailure.TIMESTAMP_OUT_OF_TOLERANCE)
            matches(parsed, body, secrets) -> VerifyResult.Valid
            else -> VerifyResult.Invalid(VerifyFailure.NO_MATCHING_SIGNATURE)
        }

    private fun matches(
        parsed: ParsedHeader,
        body: ByteArray,
        secrets: List<String>,
    ): Boolean {
        val provided = parsed.signatures.map { it.toByteArray(StandardCharsets.US_ASCII) }
        return secrets.any { secret ->
            val expected = WebhookSigner.signature(secret, parsed.timestamp, body)
            val expectedBytes = expected.toByteArray(StandardCharsets.US_ASCII)
            provided.any { MessageDigest.isEqual(expectedBytes, it) }
        }
    }

    /** Unknown keys are ignored so the format can grow; exactly one t= and at least one v1= are required. */
    private fun parse(header: String): ParsedHeader? {
        val pairs =
            header.split(",").mapNotNull { part ->
                val index = part.trim().indexOf('=')
                if (index > 0) part.trim().substring(0, index) to part.trim().substring(index + 1) else null
            }
        val timestamp =
            pairs
                .filter { it.first == "t" }
                .singleOrNull()
                ?.second
                ?.toLongOrNull()
        val signatures = pairs.filter { it.first == "v1" }.map { it.second.lowercase() }
        return if (timestamp != null && signatures.isNotEmpty()) ParsedHeader(timestamp, signatures) else null
    }

    companion object {
        const val DEFAULT_TOLERANCE_SECONDS = 300L
    }
}
