// This file validates tenant-supplied webhook URLs and resolves them safely.
package io.tallyhook.webhooks

import java.net.InetAddress
import java.net.URI
import java.net.URISyntaxException
import java.net.UnknownHostException

fun interface HostResolver {
    fun resolve(host: String): List<InetAddress>
}

object SystemHostResolver : HostResolver {
    override fun resolve(host: String): List<InetAddress> = InetAddress.getAllByName(host).toList()
}

/** The two dev-only flags must stay false in production configuration. */
data class WebhookUrlPolicy(
    val allowInsecureHttp: Boolean = false,
    val allowPrivateAddresses: Boolean = false,
    val maxLength: Int = DEFAULT_MAX_LENGTH,
) {
    companion object {
        const val DEFAULT_MAX_LENGTH = 2_048
    }
}

sealed interface UrlCheck {
    data class Allowed(
        val uri: URI,
        val host: String,
        val addresses: List<InetAddress>,
    ) : UrlCheck

    data class Rejected(
        val reason: String,
    ) : UrlCheck
}

class WebhookUrlValidator(
    private val policy: WebhookUrlPolicy = WebhookUrlPolicy(),
    private val resolver: HostResolver = SystemHostResolver,
) {
    @Suppress("ReturnCount")
    fun validate(raw: String): UrlCheck {
        if (raw.length > policy.maxLength) return UrlCheck.Rejected("URL is too long")
        val uri = parse(raw) ?: return UrlCheck.Rejected("URL is not valid")
        val host = uri.host ?: return UrlCheck.Rejected("URL must include a host")
        shapeProblem(uri)?.let { return UrlCheck.Rejected(it) }
        val addresses = resolve(host) ?: return UrlCheck.Rejected("Host could not be resolved")
        val blocked = !policy.allowPrivateAddresses && addresses.any { AddressPolicy.isBlocked(it) }
        return if (blocked) {
            UrlCheck.Rejected("URL resolves to a non-public address")
        } else {
            UrlCheck.Allowed(uri, host, addresses)
        }
    }

    private fun shapeProblem(uri: URI): String? =
        when {
            !isSchemeAllowed(uri.scheme) ->
                if (policy.allowInsecureHttp) "URL must use http or https" else "URL must use https"
            uri.userInfo != null -> "URL must not contain credentials"
            uri.fragment != null -> "URL must not contain a fragment"
            else -> null
        }

    private fun isSchemeAllowed(scheme: String?): Boolean =
        scheme.equals("https", ignoreCase = true) ||
            (policy.allowInsecureHttp && scheme.equals("http", ignoreCase = true))

    private fun parse(raw: String): URI? =
        try {
            URI(raw.trim())
        } catch (ignored: URISyntaxException) {
            null
        }

    private fun resolve(host: String): List<InetAddress>? =
        try {
            resolver.resolve(host).ifEmpty { null }
        } catch (ignored: UnknownHostException) {
            null
        }
}
