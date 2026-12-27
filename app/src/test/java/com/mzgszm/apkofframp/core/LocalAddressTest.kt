package com.mzgszm.apkofframp.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** The ranges come from https://developer.android.com/privacy-and-security/local-network-definition */
class LocalAddressTest {
    private fun local(ip: String) = LocalAddress.isLocal(InetAddress.getByName(ip))

    @Test fun privateAddressesAreLocal() {
        listOf("10.0.0.5", "172.16.0.1", "172.31.255.254", "192.168.1.20", "169.254.3.4", "100.64.0.1", "100.127.255.254", "fe80::1", "fd12:3456::1")
            .forEach { assertTrue(it, local(it)) }
    }

    @Test fun publicAddressesAndThisDeviceAreNot() {
        listOf("1.1.1.1", "172.32.0.1", "172.15.0.1", "192.169.0.1", "100.63.0.1", "100.128.0.1", "127.0.0.1", "::1", "2606:4700::1111")
            .forEach { assertFalse(it, local(it)) }
    }
}
