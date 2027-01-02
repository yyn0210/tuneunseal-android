package com.janeluo.tuneunseal.plugin.net

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * SSRF/private-network guard shared by every HTTP hop.
 *
 * Blocks loopback, private (RFC1918 / IPv6 ULA), link-local, unspecified,
 * multicast, broadcast, CGNAT (100.64.0.0/10) and IPv4-mapped forms. All
 * addresses returned by DNS must pass; the validated list is then pinned in
 * the per-request OkHttp client so a second DNS answer cannot rebind.
 */
object NetGuard {

    private val LOCAL_HOST_SUFFIXES = listOf(".localhost", ".local", ".internal", ".home.arpa")

    fun isBlockedHostName(host: String): Boolean {
        val h = host.trim().lowercase().trimEnd('.')
        if (h == "localhost" || h == "localhost.localdomain" || h == "ip6-localhost" || h == "ip6-loopback") {
            return true
        }
        return LOCAL_HOST_SUFFIXES.any { h.endsWith(it) }
    }

    fun isBlockedAddress(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) return true
        val raw = address.address
        if (address is Inet4Address) {
            val b0 = raw[0].toInt() and 0xff
            val b1 = raw[1].toInt() and 0xff
            if (b0 == 0) return true // 0.0.0.0/8
            if (b0 == 127) return true // loopback
            if (b0 == 10) return true // RFC1918
            if (b0 == 172 && b1 in 16..31) return true // RFC1918
            if (b0 == 192 && b1 == 168) return true // RFC1918
            if (b0 == 169 && b1 == 254) return true // link-local
            if (b0 == 100 && b1 in 64..127) return true // CGNAT 100.64.0.0/10
            if (b0 == 192 && b1 == 0 && (raw[2].toInt() and 0xff) == 0) return true // 192.0.0.0/24
            if (b0 == 192 && b1 == 0 && (raw[2].toInt() and 0xff) == 2) return true // TEST-NET-1 192.0.2.0/24
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return true // benchmarking
            if (b0 == 198 && b1 == 51 && (raw[2].toInt() and 0xff) == 100) return true // TEST-NET-2 198.51.100.0/24
            if (b0 == 203 && b1 == 0 && (raw[2].toInt() and 0xff) == 113) return true // TEST-NET-3 203.0.113.0/24
            if (b0 >= 224) return true // multicast + reserved + broadcast
            return false
        }
        if (address is Inet6Address) {
            val b0 = raw[0].toInt() and 0xff
            if ((b0 and 0xfe) == 0xfc) return true // ULA fc00::/7
            if (b0 == 0xfe && (raw[1].toInt() and 0xc0) == 0x80) return true // link-local fe80::/10
            if (b0 == 0xff) return true // multicast
            if (b0 == 0x20 && raw[1] == 0x01.toByte() && raw[2] == 0x0d.toByte() && raw[3] == 0xb8.toByte()) {
                return true // documentation 2001:db8::/32
            }
            // 6to4 2002::/16 embeds an IPv4 address in bytes 2..5.
            if (b0 == 0x20 && raw[1] == 0x02.toByte()) {
                return isBlockedAddress(InetAddress.getByAddress(raw.copyOfRange(2, 6)))
            }
            // NAT64 well-known prefix 64:ff9b::/96 embeds an IPv4 address in bytes 12..15.
            if (raw[0] == 0x00.toByte() && raw[1] == 0x64.toByte() && raw[2] == 0xff.toByte() &&
                raw[3] == 0x9b.toByte() && raw.copyOfRange(4, 12).all { it == 0.toByte() }
            ) {
                return isBlockedAddress(InetAddress.getByAddress(raw.copyOfRange(12, 16)))
            }
            // IPv4-mapped (::ffff:a.b.c.d) or IPv4-compatible: validate embedded IPv4.
            val mapped = raw.take(10).all { it == 0.toByte() } &&
                raw[10] == 0xff.toByte() && raw[11] == 0xff.toByte()
            if (mapped) {
                return isBlockedAddress(InetAddress.getByAddress(raw.copyOfRange(12, 16)))
            }
            val compatible = raw.take(12).all { it == 0.toByte() }
            if (compatible) {
                val embedded = raw.copyOfRange(12, 16)
                if (embedded.any { it != 0.toByte() } && !(embedded[0] == 0.toByte() && embedded[1] == 0.toByte() &&
                        embedded[2] == 0.toByte() && embedded[3] == 1.toByte())
                ) {
                    return isBlockedAddress(InetAddress.getByAddress(embedded))
                }
            }
        }
        return false
    }

    /** True when [host] is a literal IP address string (IPv4 or IPv6). */
    fun isLiteralIp(host: String): Boolean = try {
        // Avoid DNS for literals: parse with InetAddress when the string looks numeric.
        val h = host.trim().removePrefix("[").removeSuffix("]")
        h.matches(Regex("""\d{1,3}(\.\d{1,3}){3}""")) || h.contains(':')
    } catch (_: Exception) {
        false
    }
}
