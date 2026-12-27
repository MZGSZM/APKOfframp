package com.mzgszm.apkofframp.system

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.mzgszm.apkofframp.core.LocalAddress
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException

class LocalNetworkBlockedException : IOException(
    "This server is on your local network, and Android blocks that until you allow it. " +
        "Open the destination in Offramp, tap Test connection, and allow access to local devices."
)

/** Android 17 keeps apps off the local network until the user allows it. Without this check it looks like a timeout. */
class LocalNetwork(private val context: Context) {

    /** True when Android would block a connection to [host] on the current network. Looks the name up, so not for the UI thread. */
    fun blocks(host: String): Boolean {
        if (Build.VERSION.SDK_INT < 37) return false
        if (context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED) return false
        // The rule covers Wi-Fi and Ethernet only. A server reached over a VPN or mobile data is not blocked.
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return false
        if (host.endsWith(".local", ignoreCase = true)) return true
        return try {
            InetAddress.getAllByName(host).any(LocalAddress::isLocal)
        } catch (e: UnknownHostException) {
            false
        }
    }

    companion object {
        /** Manifest.permission.ACCESS_LOCAL_NETWORK, spelled out because the constant is newer than minSdk. */
        const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
