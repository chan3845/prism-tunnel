package com.outlinevpn.client.ui

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.outlinevpn.client.OutlineVpnApplication
import com.outlinevpn.client.data.AppTrafficSummary
import com.outlinevpn.client.data.ConnectionState
import com.outlinevpn.client.data.DefaultAdBlockList
import com.outlinevpn.client.data.GeoIpService
import com.outlinevpn.client.data.InstalledAppInfo
import com.outlinevpn.client.data.OutlineKeyParser
import com.outlinevpn.client.data.ServerEntity
import com.outlinevpn.client.data.ServerTrafficSummary
import com.outlinevpn.client.data.SplitTunnelMode
import com.outlinevpn.client.data.todayDateKey
import com.outlinevpn.client.vpn.OutlineVpnService
import com.outlinevpn.client.vpn.VpnRuntimeState
import com.outlinevpn.client.vpn.VpnStateHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as OutlineVpnApplication
    private val db = app.database
    private val prefs = app.preferences

    val servers: StateFlow<List<ServerEntity>> = db.serverDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val serverTraffic: StateFlow<List<ServerTrafficSummary>> =
        db.trafficDao().observeServerTrafficSummaries(todayDateKey())
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val appTraffic: StateFlow<List<AppTrafficSummary>> =
        db.trafficDao().observeAppTrafficSummaries(todayDateKey())
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val runtimeState: StateFlow<VpnRuntimeState> = VpnStateHolder.runtimeState
    val splitMode: StateFlow<SplitTunnelMode> = prefs.splitMode
    val splitPackages: StateFlow<Set<String>> = prefs.splitPackages
    val adBlockEnabled: StateFlow<Boolean> = prefs.adBlockEnabled
    val customBlockedDomains: StateFlow<Set<String>> = prefs.customBlockedDomains
    val totalBlockedAds: StateFlow<Long> = prefs.totalBlockedAds
    val selectedServerId: StateFlow<Long> = prefs.selectedServerId

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _isPinging = MutableStateFlow(false)
    val isPinging: StateFlow<Boolean> = _isPinging.asStateFlow()

    private val _uiMessage = MutableStateFlow<String?>(null)
    val uiMessage: StateFlow<String?> = _uiMessage.asStateFlow()

    init {
        loadInstalledApps()
    }

    fun clearMessage() {
        _uiMessage.value = null
    }

    fun selectServer(serverId: Long) {
        prefs.setSelectedServerId(serverId)
    }

    fun addServerFromKey(rawKey: String, customName: String = "", onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val parsed = OutlineKeyParser.parse(rawKey)
            parsed.onSuccess { key ->
                val server = ServerEntity(
                    name = customName.ifBlank { key.name },
                    accessKey = key.rawKey,
                    host = key.host,
                    port = key.port,
                    cipher = key.cipher,
                    password = key.password,
                    prefix = key.prefix
                )
                val id = db.serverDao().insert(server)
                if (prefs.selectedServerId.value <= 0) {
                    prefs.setSelectedServerId(id)
                }
                onDone()
                enrichServerMetadata(server.copy(id = id))
            }.onFailure { err ->
                _uiMessage.value = err.message ?: "Invalid Outline access key"
            }
        }
    }

    fun addManualServer(
        name: String,
        host: String,
        port: Int,
        cipher: String,
        password: String,
        prefix: String,
        editingId: Long? = null,
        onDone: () -> Unit = {}
    ) {
        viewModelScope.launch {
            val cleanHost = host.trim()
            val cleanName = name.trim().ifBlank { "$cleanHost:$port" }
            val accessKey = OutlineKeyParser.buildSsUrl(
                name = cleanName,
                host = cleanHost,
                port = port,
                cipher = cipher.trim(),
                password = password.trim(),
                prefix = prefix.trim()
            )
            if (editingId != null && editingId > 0) {
                val existing = db.serverDao().getById(editingId)
                if (existing != null) {
                    val updated = existing.copy(
                        name = cleanName,
                        accessKey = accessKey,
                        host = cleanHost,
                        port = port,
                        cipher = cipher.trim(),
                        password = password.trim(),
                        prefix = prefix.trim()
                    )
                    db.serverDao().update(updated)
                    onDone()
                    enrichServerMetadata(updated)
                    return@launch
                }
            }
            val server = ServerEntity(
                name = cleanName,
                accessKey = accessKey,
                host = cleanHost,
                port = port,
                cipher = cipher.trim(),
                password = password.trim(),
                prefix = prefix.trim()
            )
            val id = db.serverDao().insert(server)
            if (prefs.selectedServerId.value <= 0) {
                prefs.setSelectedServerId(id)
            }
            onDone()
            enrichServerMetadata(server.copy(id = id))
        }
    }

    fun deleteServer(server: ServerEntity) {
        viewModelScope.launch {
            if (runtimeState.value.activeServerId == server.id &&
                runtimeState.value.state != ConnectionState.DISCONNECTED
            ) {
                OutlineVpnService.startDisconnect(app)
            }
            db.serverDao().delete(server)
            if (prefs.selectedServerId.value == server.id) {
                val remaining = db.serverDao().getAllOnce().firstOrNull()
                prefs.setSelectedServerId(remaining?.id ?: -1L)
            }
        }
    }

    fun refreshAllServersMetadataAndLatency() {
        viewModelScope.launch {
            if (_isPinging.value) return@launch
            _isPinging.value = true
            try {
                val list = db.serverDao().getAllOnce()
                list.map { server ->
                    async(Dispatchers.IO) {
                        enrichServerMetadata(server)
                    }
                }.awaitAll()
            } finally {
                _isPinging.value = false
            }
        }
    }

    private suspend fun enrichServerMetadata(server: ServerEntity) {
        val latency = GeoIpService.measureLatencyMs(server.host, server.port)
        db.serverDao().updateLatency(server.id, latency)

        val geo = GeoIpService.lookupServer(server.host)
        if (geo != null) {
            db.serverDao().updateGeoMetadata(
                serverId = server.id,
                ip = geo.resolvedIp,
                country = geo.countryName,
                code = geo.countryCode,
                city = geo.city,
                isp = geo.isp,
                asn = geo.asn
            )
        }
    }

    fun connect(serverId: Long) {
        prefs.setSelectedServerId(serverId)
        OutlineVpnService.startConnect(app, serverId)
    }

    fun disconnect() {
        OutlineVpnService.startDisconnect(app)
    }

    // --- Live Split Tunnel (NO RECONNECT!) ---

    fun setSplitTunnelMode(mode: SplitTunnelMode) {
        prefs.setSplitMode(mode)
        pushSplitTunnelRulesLive()
    }

    fun toggleSplitPackage(packageName: String) {
        prefs.toggleSplitPackage(packageName)
        pushSplitTunnelRulesLive()
    }

    private fun pushSplitTunnelRulesLive() {
        val mode = prefs.splitMode.value
        val pkgs = prefs.splitPackages.value
        val pm = app.packageManager
        val uidsCsv = pkgs.mapNotNull { pkg ->
            runCatching { pm.getApplicationInfo(pkg, 0).uid }.getOrNull()
        }.distinct().joinToString(",")
        VpnStateHolder.applySplitTunnelLive(mode, uidsCsv)
    }

    // --- Live DNS Ad Blocker (NO RECONNECT!) ---

    fun setAdBlockEnabled(enabled: Boolean) {
        prefs.setAdBlockEnabled(enabled)
        VpnStateHolder.applyAdBlockerLive(enabled)
    }

    fun addCustomBlockedDomain(domain: String) {
        prefs.addCustomBlockedDomain(domain)
        val raw = DefaultAdBlockList.buildCombinedRaw(prefs.customBlockedDomains.value)
        VpnStateHolder.applyAdBlockerLive(prefs.adBlockEnabled.value, raw)
    }

    fun removeCustomBlockedDomain(domain: String) {
        prefs.removeCustomBlockedDomain(domain)
        val raw = DefaultAdBlockList.buildCombinedRaw(prefs.customBlockedDomains.value)
        VpnStateHolder.applyAdBlockerLive(prefs.adBlockEnabled.value, raw)
    }

    fun resetTrafficStats() {
        viewModelScope.launch {
            db.trafficDao().clearServerTraffic()
            db.trafficDao().clearAppTraffic()
            _uiMessage.value = "Traffic usage history cleared"
        }
    }

    fun loadInstalledApps() {
        viewModelScope.launch {
            val apps = withContext(Dispatchers.IO) {
                val pm = app.packageManager
                val selfPkg = app.packageName
                pm.getInstalledApplications(PackageManager.GET_META_DATA)
                    .filter { it.packageName != selfPkg }
                    .map { info ->
                        InstalledAppInfo(
                            packageName = info.packageName,
                            uid = info.uid,
                            label = runCatching { pm.getApplicationLabel(info).toString() }
                                .getOrDefault(info.packageName),
                            isSystemApp = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                        )
                    }
                    .sortedWith(compareBy<InstalledAppInfo> { it.isSystemApp }.thenBy { it.label.lowercase() })
            }
            _installedApps.value = apps
        }
    }
}

