package xin.ctkqiang.internyet.transport

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Enforces the Zero-Internet socket policy at runtime.
 * Only RFC1918 private LANs, link-local, loopback, limited broadcast, and local-scope
 * IPv4 multicast addresses are permitted. Any routable public IP throws SecurityException.
 */
object LocalNetworkGuard {

    data class LocalInterfaceInfo(
        val networkInterface: NetworkInterface,
        val localAddress: Inet4Address,
        val broadcastAddress: Inet4Address?
    )

    fun isStrictlyLocalAddress(address: InetAddress): Boolean {
        if (address !is Inet4Address) return false
        val bytes = address.address
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF

        return when {
            // Loopback 127.0.0.0/8
            b0 == 127 -> true
            // RFC1918 10.0.0.0/8
            b0 == 10 -> true
            // RFC1918 172.16.0.0/12
            b0 == 172 && b1 in 16..31 -> true
            // RFC1918 192.168.0.0/16
            b0 == 192 && b1 == 168 -> true
            // Link-local 169.254.0.0/16
            b0 == 169 && b1 == 254 -> true
            // Limited broadcast 255.255.255.255
            b0 == 255 && b1 == 255 && b2 == 255 && b3 == 255 -> true
            // Local link multicast 224.0.0.0/24 or Admin-scoped local multicast 239.0.0.0/8
            (b0 == 224 && b1 == 0 && b2 == 0) || b0 == 239 -> true
            else -> false
        }
    }

    fun requireLocalAddress(address: InetAddress) {
        if (!isStrictlyLocalAddress(address)) {
            throw SecurityException(
                "InterNyet offline policy blocked non-local IP address: ${address.hostAddress}"
            )
        }
    }

    fun findActiveLocalInterfaces(): List<LocalInterfaceInfo> {
        val result = mutableListOf<LocalInterfaceInfo>()
        val interfaces = try {
            NetworkInterface.getNetworkInterfaces()
        } catch (_: Exception) {
            null
        } ?: return emptyList()

        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            val isUp = try {
                iface.isUp && !iface.isLoopback && !iface.isPointToPoint
            } catch (_: Exception) {
                false
            }
            if (!isUp) continue

            // Skip cellular rmnet/ccmni/pdp interfaces explicitly
            val lower = iface.name.lowercase()
            if (lower.startsWith("rmnet") || lower.startsWith("ccmni") ||
                lower.startsWith("pdp") || lower.startsWith("tun") || lower.startsWith("ppp")
            ) {
                continue
            }

            for (ifaceAddr in iface.interfaceAddresses) {
                val addr = ifaceAddr.address as? Inet4Address ?: continue
                if (!isStrictlyLocalAddress(addr) || addr.isLoopbackAddress) continue
                val broadcast = (ifaceAddr.broadcast as? Inet4Address)?.takeIf {
                    isStrictlyLocalAddress(it)
                }
                result.add(LocalInterfaceInfo(iface, addr, broadcast))
            }
        }
        return result
    }
}
