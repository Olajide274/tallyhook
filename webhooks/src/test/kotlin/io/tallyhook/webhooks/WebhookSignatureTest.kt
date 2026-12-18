// This file tests webhook signing and verification, including rotation and replay protection.
package io.tallyhook.webhooks

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets

class WebhookSignatureTest {
    private val bodyText = """{"eventId":"evt_1","amountMinor":1250}"""
    private val body = bodyText.toByteArray(StandardCharsets.UTF_8)
    private val one = "whsec_test_secret_one"
    private val two = "whsec_test_secret_two"
    private val sigOne = "2461e6e1bcc8ecb0570ef6a3d49c7b57c72b6bcc31f68176909f8d9c95a52902"
    private val sigTwo = "4da39c77eb7214dc2210c01579ab4e5e060d0805990dffb0d0a01c3e88d18536"
    private val t = 1_700_000_000L
    private val verifier = WebhookVerifier()
    private val noMatch = VerifyResult.Invalid(VerifyFailure.NO_MATCHING_SIGNATURE)
    private val stale = VerifyResult.Invalid(VerifyFailure.TIMESTAMP_OUT_OF_TOLERANCE)
    private val malformed = VerifyResult.Invalid(VerifyFailure.MALFORMED_HEADER)

    @Test
    fun `signature matches the known test vectors`() {
        assertEquals(sigOne, WebhookSigner.signature(one, t, body))
        assertEquals(sigTwo, WebhookSigner.signature(two, t, body))
    }

    @Test
    fun `header carries one signature per active secret`() {
        assertEquals("t=$t,v1=$sigOne,v1=$sigTwo", WebhookSigner.header(listOf(one, two), t, body))
    }

    @Test
    fun `header requires at least one secret`() {
        assertThrows(IllegalArgumentException::class.java) { WebhookSigner.header(emptyList(), t, body) }
    }

    @Test
    fun `valid signature is accepted`() {
        val header = WebhookSigner.header(listOf(one), t, body)
        assertEquals(VerifyResult.Valid, verifier.verify(header, body, listOf(one), t))
    }

    @Test
    fun `tampered body is rejected`() {
        val header = WebhookSigner.header(listOf(one), t, body)
        val tampered = bodyText.replace("1250", "9999").toByteArray(StandardCharsets.UTF_8)
        assertEquals(noMatch, verifier.verify(header, tampered, listOf(one), t))
    }

    @Test
    fun `wrong secret is rejected`() {
        val header = WebhookSigner.header(listOf(one), t, body)
        assertEquals(noMatch, verifier.verify(header, body, listOf(two), t))
    }

    @Test
    fun `old and future timestamps are rejected but the boundary is allowed`() {
        val header = WebhookSigner.header(listOf(one), t, body)
        assertEquals(VerifyResult.Valid, verifier.verify(header, body, listOf(one), t + 300))
        assertEquals(stale, verifier.verify(header, body, listOf(one), t + 301))
        assertEquals(VerifyResult.Valid, verifier.verify(header, body, listOf(one), t - 300))
        assertEquals(stale, verifier.verify(header, body, listOf(one), t - 301))
    }

    @Test
    fun `either secret verifies during a rotation overlap`() {
        val header = WebhookSigner.header(listOf(one, two), t, body)
        assertEquals(VerifyResult.Valid, verifier.verify(header, body, listOf(one), t))
        assertEquals(VerifyResult.Valid, verifier.verify(header, body, listOf(two), t))
        assertEquals(noMatch, verifier.verify(header, body, listOf("whsec_other"), t))
    }

    @Test
    fun `malformed headers are rejected`() {
        listOf("", "garbage", "t=abc,v1=aa", "t=$t", "v1=$sigOne", "t=1,t=2,v1=aa").forEach { header ->
            assertEquals(malformed, verifier.verify(header, body, listOf(one), t), "header: '$header'")
        }
    }

    @Test
    fun `unknown keys are ignored and hex case does not matter`() {
        val withExtras = "t=$t,v0=abc,v1=$sigOne,extra=1"
        assertEquals(VerifyResult.Valid, verifier.verify(withExtras, body, listOf(one), t))
        val upper = "t=$t,v1=${sigOne.uppercase()}"
        assertEquals(VerifyResult.Valid, verifier.verify(upper, body, listOf(one), t))
    }
}
