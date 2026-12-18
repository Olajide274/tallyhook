// This file tests webhook URL validation and the blocked-address rules.
package io.tallyhook.webhooks

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.UnknownHostException

class WebhookUrlValidatorTest {
    private val publicIp = "93.184.216.34"

    private fun validator(
        vararg addresses: String,
        policy: WebhookUrlPolicy = WebhookUrlPolicy(),
    ) = WebhookUrlValidator(policy) { _ -> addresses.map { InetAddress.getByName(it) } }

    @Test
    fun `public https address is allowed`() {
        val result = validator(publicIp).validate("https://hooks.example.com/tallyhook")
        assertTrue(result is UrlCheck.Allowed)
    }

    @Test
    fun `every non public range is blocked`() {
        val blocked =
            listOf(
                "127.0.0.1",
                "127.1.2.3",
                "10.0.0.5",
                "172.16.0.1",
                "172.31.255.255",
                "192.168.1.1",
                "169.254.169.254",
                "100.64.0.1",
                "100.127.255.255",
                "0.0.0.0",
                "224.0.0.1",
                "255.255.255.255",
                "240.0.0.1",
                "198.18.0.1",
                "192.0.2.10",
                "::1",
                "::",
                "fc00::1",
                "fd12:3456::1",
                "fe80::1",
                "ff02::1",
                "2001:db8::1",
                "::ffff:127.0.0.1",
                "::ffff:169.254.169.254",
                "::127.0.0.1",
                "64:ff9b::7f00:1",
                "2002:7f00:1::1",
            )
        blocked.forEach { ip ->
            val result = validator(ip).validate("https://hooks.example.com/")
            assertTrue(result is UrlCheck.Rejected, "expected $ip to be blocked")
        }
    }

    @Test
    fun `public addresses next to private ranges are allowed`() {
        val allowed = listOf("172.32.0.1", "100.128.0.1", "11.0.0.1", "8.8.8.8", "2606:4700:4700::1111")
        allowed.forEach { ip ->
            val result = validator(ip).validate("https://hooks.example.com/")
            assertTrue(result is UrlCheck.Allowed, "expected $ip to be allowed")
        }
    }

    @Test
    fun `one private address among public ones rejects the host`() {
        val result = validator(publicIp, "10.0.0.8").validate("https://hooks.example.com/")
        assertTrue(result is UrlCheck.Rejected)
    }

    @Test
    fun `plain http is rejected unless explicitly allowed`() {
        assertTrue(validator(publicIp).validate("http://hooks.example.com/") is UrlCheck.Rejected)
        val relaxed = WebhookUrlPolicy(allowInsecureHttp = true)
        assertTrue(validator(publicIp, policy = relaxed).validate("http://hooks.example.com/") is UrlCheck.Allowed)
    }

    @Test
    fun `credentials and fragments are rejected`() {
        assertTrue(validator(publicIp).validate("https://user:pass@hooks.example.com/") is UrlCheck.Rejected)
        assertTrue(validator(publicIp).validate("https://hooks.example.com/#frag") is UrlCheck.Rejected)
    }

    @Test
    fun `other schemes and malformed urls are rejected`() {
        listOf("ftp://example.com/x", "file:///etc/passwd", "javascript:alert(1)", "not a url", "https:///nohost", "")
            .forEach { url ->
                assertTrue(validator(publicIp).validate(url) is UrlCheck.Rejected, "expected '$url' to be rejected")
            }
    }

    @Test
    fun `overlong urls are rejected`() {
        val url = "https://example.com/" + "a".repeat(3_000)
        assertTrue(validator(publicIp).validate(url) is UrlCheck.Rejected)
    }

    @Test
    fun `unresolvable hosts are rejected`() {
        val validator = WebhookUrlValidator { _ -> throw UnknownHostException("no such host") }
        assertTrue(validator.validate("https://nope.invalid/") is UrlCheck.Rejected)
    }

    @Test
    fun `literal ip hosts are judged by the resolved address`() {
        val real = WebhookUrlValidator()
        listOf(
            "https://169.254.169.254/latest/meta-data/",
            "https://127.0.0.1/",
            "https://[::1]/",
            "https://10.1.2.3:8443/hook",
            "https://[::ffff:127.0.0.1]/",
        ).forEach { url ->
            assertTrue(real.validate(url) is UrlCheck.Rejected, "expected $url to be rejected")
        }
    }

    @Test
    fun `development flags allow localhost`() {
        val dev = WebhookUrlPolicy(allowInsecureHttp = true, allowPrivateAddresses = true)
        assertTrue(validator("127.0.0.1", policy = dev).validate("http://localhost:9999/hook") is UrlCheck.Allowed)
    }
}
