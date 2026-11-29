package com.ysiken.music.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

interface NetworkMonitor {
    val isOnline: StateFlow<Boolean>
    val isMetered: StateFlow<Boolean>
        get() = MutableStateFlow(false)
}

internal class OfflineDebounceController(
    private val scope: CoroutineScope,
    private val debounceMillis: Long,
    private val isNetworkOnline: () -> Boolean,
    private val markOnline: () -> Unit,
    private val markOffline: () -> Unit,
) {
    private val lock = Any()
    private var generation = 0L
    private var offlineDebounceJob: Job? = null

    fun update(networkOnline: Boolean, currentlyOnline: Boolean) {
        synchronized(lock) {
            if (networkOnline) {
                generation++
                offlineDebounceJob?.cancel()
                offlineDebounceJob = null
                markOnline()
                return
            }

            if (!currentlyOnline) {
                generation++
                offlineDebounceJob?.cancel()
                offlineDebounceJob = null
                return
            }
            if (offlineDebounceJob?.isActive == true) return

            val requestGeneration = ++generation
            offlineDebounceJob = scope.launch {
                delay(debounceMillis)
                val stillOffline = !isNetworkOnline()
                synchronized(lock) {
                    if (requestGeneration != generation) return@synchronized
                    if (stillOffline) markOffline()
                    offlineDebounceJob = null
                }
            }
        }
    }
}

internal data class NetworkStateSnapshot(
    val isOnline: Boolean,
    val isMetered: Boolean,
)

internal class NetworkStateUpdateSequencer {
    private val lock = Any()

    fun refresh(
        readSnapshot: () -> NetworkStateSnapshot,
        publish: (NetworkStateSnapshot) -> Unit,
    ) {
        synchronized(lock) {
            publish(readSnapshot())
        }
    }
}

@Singleton
class ConnectivityNetworkMonitor @Inject constructor(
    @ApplicationContext private val context: Context,
) : NetworkMonitor {

    private val connectivityManager: ConnectivityManager? =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _isOnline = MutableStateFlow(computeInitialOnlineState())
    override val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _isMetered = MutableStateFlow(computeInitialMeteredState())
    override val isMetered: StateFlow<Boolean> = _isMetered.asStateFlow()
    private val offlineDebouncer = OfflineDebounceController(
        scope = scope,
        debounceMillis = OFFLINE_DEBOUNCE_MS,
        isNetworkOnline = ::computeInitialOnlineState,
        markOnline = { _isOnline.value = true },
        markOffline = { _isOnline.value = false },
    )
    private val stateUpdateSequencer = NetworkStateUpdateSequencer()

    init {
        registerCallback()
    }

    private fun isNetworkUsableForInternet(capabilities: NetworkCapabilities?): Boolean {
        if (capabilities == null) return false
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)) return false
        val hasRealTransport =
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        if (!hasRealTransport) return false
        // Yalnızca kullanıcı henüz captive portal'ı onaylamamışsa ve VALIDATED yoksa çevrimdışı say;
        // GSBWIFI gibi "acceptUnvalidated / acceptPartialConnectivity" ağlarda VALIDATED dalgalansa bile
        // CAPTIVE_PORTAL bayrağı kalktığı sürece bağlantıyı kesme.
        val blockedByCaptivePortal =
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) &&
                !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return !blockedByCaptivePortal
    }

    private fun computeInitialOnlineState(): Boolean {
        val cm = connectivityManager ?: return false
        val active = cm.activeNetwork
        if (active != null && isNetworkUsableForInternet(cm.getNetworkCapabilities(active))) {
            return true
        }
        return runCatching {
            cm.allNetworks.any { net -> isNetworkUsableForInternet(cm.getNetworkCapabilities(net)) }
        }.getOrDefault(false)
    }

    private fun computeInitialMeteredState(): Boolean {
        val cm = connectivityManager ?: return false
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun registerCallback() {
        val cm = connectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                updateState()
            }

            override fun onLost(network: Network) {
                updateState()
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                updateState()
            }
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(callback)
            }
        } catch (e: Exception) {
            android.util.Log.w("NetworkMonitor", "Failed to register network callback: ${e.message}")
            _isMetered.value = computeInitialMeteredState()
            _isOnline.value = computeInitialOnlineState()
        }
    }

    private fun updateState() {
        stateUpdateSequencer.refresh(
            readSnapshot = {
                NetworkStateSnapshot(
                    isOnline = computeInitialOnlineState(),
                    isMetered = computeInitialMeteredState(),
                )
            },
            publish = { snapshot ->
                _isMetered.value = snapshot.isMetered
                offlineDebouncer.update(
                    networkOnline = snapshot.isOnline,
                    currentlyOnline = _isOnline.value,
                )
            },
        )
    }

    companion object {
        const val OFFLINE_DEBOUNCE_MS = 3_000L
    }
}
