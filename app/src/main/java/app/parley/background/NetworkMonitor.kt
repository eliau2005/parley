package app.parley.background

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class NetworkStatus(val online: Boolean, val metered: Boolean)

interface NetworkMonitor { val status: StateFlow<NetworkStatus> }

class SystemNetworkMonitor(context: Context) : NetworkMonitor {
    private val _status = MutableStateFlow(NetworkStatus(online = false, metered = true))
    override val status = _status.asStateFlow()

    init {
        context.getSystemService(ConnectivityManager::class.java)
            .registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    _status.value = NetworkStatus(
                        online = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                        metered = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
                    )
                }

                override fun onLost(network: Network) {
                    _status.value = NetworkStatus(online = false, metered = true)
                }
            })
    }
}
