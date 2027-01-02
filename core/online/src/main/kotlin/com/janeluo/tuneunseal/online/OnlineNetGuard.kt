package com.janeluo.tuneunseal.online

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * SSRF/private-network guard for host-side audio and cover transfers.
 *
 * Mirrors desktop `net_guard.rs`: only http/https, loopback/private/link-local/
 * unspecified/multicast/broadcast/documentation/CGNAT and other non-public
 * addresses are blocked, resolved public addresses are pinned, and every
 * redirect hop is re-validated.
 */
object OnlineNetGuard {

    fun isBlockedIp(address: InetAddress): Boolean {
        val raw = address.address
        if (address is Inet4Address) {
            val b0 = raw[0].toInt() and 0xFF
            val b1 = raw[1].toInt() and 0xFF
            val b2 = raw[2].toInt() and 0xFF
            return b0 == 0 || // "this network" 0.0.0.0/8 and unspecified
                b0 == 10 || // RFC1918
                (b0 == 172 && b1 in 16..31) || // RFC1918
                (b0 == 192 && b1 == 168) || // RFC1918
                (b0 == 169 && b1 == 254) || // link-local
                (b0 == 100 && (b1 and 0xC0) == 64) || // CGNAT 100.64.0.0/10
                b0 == 127 || // loopback
                (b0 == 192 && b1 == 0 && b2 == 2) || // TEST-NET-1
                (b0 == 198 && b1 == 51 && b2 == 100) || // TEST-NET-2
                (b0 == 203 && b1 == 0 && b2 == 113) || // TEST-NET-3
                b0 >= 224 // multicast, reserved, broadcast (255.255.255.255)
        }
        if (address is Inet6Address) {
            // IPv4-mapped (::ffff:a.b.c.d) is validated as IPv4.
            val mapped = (0..9).all { raw[it] == 0.toByte() } &&
                raw[10] == 0xFF.toByte() && raw[11] == 0xFF.toByte()
            if (mapped) {
                return isBlockedIp(InetAddress.getByAddress(raw.copyOfRange(12, 16)))
            }
            val b0 = raw[0].toInt() and 0xFF
            val b1 = raw[1].toInt() and 0xFF
            if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isMulticastAddress) {
                return true
            }
            if ((b0 and 0xFE) == 0xFC) return true // unique local fc00::/7
            if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true // link-local fe80::/10
            if (b0 == 0xFE && (b1 and 0xC0) == 0xC0) return true // site-local fec0::/10
            if (b0 == 0x20 && b1 == 0x01 && raw[2] == 0x0D.toByte() && raw[3] == 0xB8.toByte()) {
                return true // documentation 2001:db8::/32
            }
            // 6to4 2002::/16 embeds an IPv4 address in bytes 2..5.
            if (b0 == 0x20 && b1 == 0x02) {
                return isBlockedIp(InetAddress.getByAddress(raw.copyOfRange(2, 6)))
            }
            // NAT64 well-known prefix 64:ff9b::/96 embeds an IPv4 address in bytes 12..15.
            if (b0 == 0x00 && b1 == 0x64 && raw[2] == 0xFF.toByte() && raw[3] == 0x9B.toByte() &&
                (4..11).all { raw[it] == 0.toByte() }
            ) {
                return isBlockedIp(InetAddress.getByAddress(raw.copyOfRange(12, 16)))
            }
            return false
        }
        return false
    }

    /**
     * True when `host` is `localhost` (or a `.localhost` subdomain) or a
     * literal loopback/private/link-local IP address. Never performs DNS.
     */
    fun isBlockedHostName(host: String): Boolean {
        val lower = host.trim().trimEnd('.').lowercase()
        val unbracketed = lower.removePrefix("[").removeSuffix("]")
        if (unbracketed == "localhost" || unbracketed.endsWith(".localhost")) return true
        val literal = parseIpLiteral(unbracketed) ?: return false
        return isBlockedIp(literal)
    }

    /**
     * Validate the host address and resolve it when needed. Returns `null` when
     * no pinning is needed (literal IP or test escape hatch), otherwise the
     * first resolved address to pin in the HTTP client.
     */
    fun resolveSafeHost(
        host: String,
        port: Int,
        allowPrivateNetwork: Boolean,
        resolver: (String) -> List<InetAddress>,
    ): InetAddress? {
        if (allowPrivateNetwork) return null
        if (isBlockedHostName(host)) {
            throw OnlineException("禁止访问本机、内网或链路本地地址：$host")
        }
        val unbracketed = host.trim().removePrefix("[").removeSuffix("]").lowercase()
        if (parseIpLiteral(unbracketed) != null) return null
        val addresses = try {
            resolver(unbracketed)
        } catch (e: Exception) {
            throw OnlineException("解析主机地址失败（$host）：${e.message ?: e.javaClass.simpleName}")
        }
        if (addresses.isEmpty()) {
            throw OnlineException("无法解析主机地址：$host")
        }
        if (addresses.any { isBlockedIp(it) }) {
            throw OnlineException("禁止访问本机、内网或链路本地地址：$host")
        }
        return addresses.first()
    }

    /** Parse a strict IPv4/IPv6 literal string without ever consulting DNS. */
    internal fun parseIpLiteral(raw: String): InetAddress? {
        val host = raw.trim().removePrefix("[").removeSuffix("]")
        if (host.isEmpty()) return null
        val parts = host.split('.')
        if (parts.size == 4 && parts.all { p ->
                p.isNotEmpty() && p.length <= 3 && p.all { it in '0'..'9' } &&
                    p.toInt() in 0..255
            }
        ) {
            return InetAddress.getByAddress(ByteArray(4) { parts[it].toInt().toByte() })
        }
        if (host.contains(':')) {
            val looksIpv6 = host.contains("::") || host.count { it == ':' } >= 2
            val allowed = host.all { ch ->
                ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' || ch == ':' || ch == '.'
            }
            if (!looksIpv6 || !allowed) return null
            return try {
                InetAddress.getByName(host)
            } catch (_: Exception) {
                null
            }
        }
        return null
    }
}
