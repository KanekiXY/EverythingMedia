package com.everythingmedia.app.data.connectivity

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NetworkMonitor @Inject constructor(@ApplicationContext context: Context) {
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val lock = Any()
    private val onlineNetworks = mutableSetOf<Network>()

    private val _isOnline = MutableStateFlow(isCurrentlyOnline())
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            synchronized(lock) {
                if (hasInternet(network)) onlineNetworks.add(network) else onlineNetworks.remove(network)
                publish()
            }
        }

        override fun onLost(network: Network) {
            synchronized(lock) {
                onlineNetworks.remove(network)
                publish()
            }
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            synchronized(lock) {
                if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    onlineNetworks.add(network)
                } else {
                    onlineNetworks.remove(network)
                }
                publish()
            }
        }

        override fun onUnavailable() {
            synchronized(lock) {
                onlineNetworks.clear()
                publish()
            }
        }

        private fun publish() {
            _isOnline.value = onlineNetworks.isNotEmpty() || isCurrentlyOnline()
        }
    }

    init {
        try {
            cm.registerDefaultNetworkCallback(callback)
        } catch (_: Exception) {
        }
    }

    private fun hasInternet(network: Network): Boolean {
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun isCurrentlyOnline(): Boolean {
        val network = cm.activeNetwork ?: return false
        return hasInternet(network)
    }
}
