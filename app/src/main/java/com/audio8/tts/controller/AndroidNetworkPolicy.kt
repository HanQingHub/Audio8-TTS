package com.audio8.tts.controller

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.audio8.tts.download.NetworkPolicy

/**
 * Real ConnectivityManager-backed policy for the downloader.
 * "Wi-Fi only" accepts Wi-Fi and wired Ethernet (unmetered local connectivity); cellular data is
 * considered metered and pauses the download while the user keeps the switch on.
 */
class AndroidNetworkPolicy(context: Context) : NetworkPolicy {
    private val cm: ConnectivityManager? =
        runCatching { context.applicationContext.getSystemService(ConnectivityManager::class.java) }.getOrNull()

    override fun isWifiConnected(): Boolean {
        val manager = cm ?: return false
        return runCatching {
            val network = manager.activeNetwork ?: return false
            val caps = manager.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }.getOrDefault(false)
    }

    override fun isAnyNetworkConnected(): Boolean {
        val manager = cm ?: return false
        return runCatching {
            val network = manager.activeNetwork ?: return false
            val caps = manager.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(false)
    }
}
