// This file decides whether a resolved IP address is safe for outbound webhook calls.
@file:Suppress("MagicNumber")

package io.tallyhook.webhooks

import java.net.Inet4Address
import java.net.InetAddress

/** Blocks every address that is not on the public internet. */
object AddressPolicy {
    private val blockedV4Ranges =
        listOf(
            Cidr("0.0.0.0/8"),
            Cidr("100.64.0.0/10"),
            Cidr("192.0.0.0/24"),
            Cidr("192.0.2.0/24"),
            Cidr("198.18.0.0/15"),
            Cidr("198.51.100.0/24"),
            Cidr("203.0.113.0/24"),
            Cidr("240.0.0.0/4"),
        )

    private val docPrefix = listOf(0x20, 0x01, 0x0D, 0xB8)

    fun isBlocked(address: InetAddress): Boolean =
        isSpecialPurpose(address) ||
            if (address is Inet4Address) {
                blockedV4Ranges.any { it.contains(address.address) }
            } else {
                isBlockedV6(address.address)
            }

    private fun isSpecialPurpose(address: InetAddress): Boolean =
        address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress

    private fun isBlockedV6(bytes: ByteArray): Boolean {
        val uniqueLocal = (bytes.u(0) and 0xFE) == 0xFC
        val documentation = docPrefix.indices.all { bytes.u(it) == docPrefix[it] }
        val embedded = embeddedIpv4(bytes)
        return uniqueLocal || documentation || (embedded != null && isBlocked(embedded))
    }

    /** IPv6 forms that embed an IPv4 address; the inner address is the one actually contacted. */
    private fun embeddedIpv4(b: ByteArray): InetAddress? {
        val offset =
            when {
                isIpv4CompatibleOrMapped(b) || isNat64(b) -> 12
                isSixToFour(b) -> 2
                else -> null
            }
        return offset?.let { InetAddress.getByAddress(b.copyOfRange(it, it + 4)) }
    }

    private fun isIpv4CompatibleOrMapped(b: ByteArray): Boolean {
        val zeros = (0 until 10).all { b.u(it) == 0 }
        val compatible = b.u(10) == 0 && b.u(11) == 0
        val mapped = b.u(10) == 0xFF && b.u(11) == 0xFF
        return zeros && (compatible || mapped)
    }

    private fun isNat64(b: ByteArray): Boolean =
        b.u(0) == 0x00 &&
            b.u(1) == 0x64 &&
            b.u(2) == 0xFF &&
            b.u(3) == 0x9B &&
            (4 until 12).all { b.u(it) == 0 }

    private fun isSixToFour(b: ByteArray): Boolean = b.u(0) == 0x20 && b.u(1) == 0x02

    private fun ByteArray.u(index: Int): Int = this[index].toInt() and 0xFF

    private class Cidr(
        spec: String,
    ) {
        private val base: Int
        private val mask: Int

        init {
            val (address, bits) = spec.split("/")
            base = toInt(InetAddress.getByName(address).address)
            mask = if (bits.toInt() == 0) 0 else -1 shl (32 - bits.toInt())
        }

        fun contains(address: ByteArray): Boolean = (toInt(address) and mask) == (base and mask)

        private fun toInt(bytes: ByteArray): Int = bytes.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) }
    }
}
