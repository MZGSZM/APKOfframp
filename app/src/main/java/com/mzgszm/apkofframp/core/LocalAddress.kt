package com.mzgszm.apkofframp.core

import java.net.Inet4Address
import java.net.InetAddress

/**
 * Addresses Android 17 counts as the local network, which an app needs a permission to reach.
 * https://developer.android.com/privacy-and-security/local-network-definition
 */
object LocalAddress {
    fun isLocal(a: InetAddress): Boolean {
        if (a.isLoopbackAddress) return false
        if (a.isLinkLocalAddress || a.isMulticastAddress) return true
        val b = a.address.map { it.toInt() and 0xff }
        return if (a is Inet4Address) {
            // 10/8, 172.16/12 and 192.168/16, then 100.64/10 (carrier-grade NAT).
            a.isSiteLocalAddress || (b[0] == 100 && b[1] in 64..127)
        } else {
            // fc00::/7, the IPv6 version of a private address.
            (b[0] and 0xfe) == 0xfc
        }
    }
}
