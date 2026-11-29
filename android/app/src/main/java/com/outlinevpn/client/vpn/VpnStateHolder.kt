package com.outlinevpn.client.vpn

import com.outlinevpn.client.data.ConnectionState
import com.outlinevpn.client.data.SplitTunnelMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class VpnRuntimeState(
    val state: ConnectionState = ConnectionState.DISCONNECTED,
    val activeServerId: Long = -1L,
    val connectedSinceMs: Long = 0L,
    val sessionVpnTx: Long = 0L,
    val sessionVpnRx: Long = 0L,
    val txBytesPerSec: Long = 0L,
    val rxBytesPerSec: Long = 0L,
    val sessionBlockedAds: Long = 0L,
    val lastError: String? = null
)

object VpnStateHolder {
    private val _runtimeState = MutableStateFlow(VpnRuntimeState())
    val runtimeState: StateFlow<VpnRuntimeState> = _runtimeState.asStateFlow()

    @Volatile
    private var activeService: OutlineVpnService? = null

    fun attachService(service: OutlineVpnService) {
        activeService = service
    }

    fun detachService(service: OutlineVpnService) {
        if (activeService === service) {
            activeService = null
        }
    }

    fun update(transform: (VpnRuntimeState) -> VpnRuntimeState) {
        _runtimeState.value = transform(_runtimeState.value)
    }

    fun applySplitTunnelLive(mode: SplitTunnelMode, uidsCsv: String) {
        activeService?.updateSplitTunnelLive(mode, uidsCsv)
    }

    fun applyAdBlockerLive(enabled: Boolean, rawDomains: String? = null) {
        activeService?.updateAdBlockerLive(enabled, rawDomains)
    }

    fun registerWarpViaActiveTunnel(): String? {
        return activeService?.registerWarpViaActiveTunnel()
    }
}

