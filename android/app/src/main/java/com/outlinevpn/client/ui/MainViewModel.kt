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
import com.outlinevpn.client.data.FreeServerRepository
import com.outlinevpn.client.data.GeoIpService
import com.outlinevpn.client.data.InstalledAppInfo
import com.outlinevpn.client.data.OutlineKeyParser
import com.outlinevpn.client.data.ProtocolType
import com.outlinevpn.client.data.ServerEntity
import com.outlinevpn.client.data.ServerSyncScheduler
import com.outlinevpn.client.data.ServerTrafficSummary
import com.outlinevpn.client.data.SplitTunnelMode
import com.outlinevpn.client.data.SubscriptionEntity
import com.outlinevpn.client.data.TrustTier
import com.outlinevpn.client.data.WireGuardConfigParser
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

    val subscriptions: StateFlow<List<SubscriptionEntity>> = db.subscriptionDao().observeAll()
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
    val maxLatencyMs: StateFlow<Int> = prefs.maxLatencyMs
    val autoSyncEnabled: StateFlow<Boolean> = prefs.autoSyncEnabled
    val autoSyncIntervalMinutes: StateFlow<Int> = prefs.autoSyncIntervalMinutes

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _isPinging = MutableStateFlow(false)
    val isPinging: StateFlow<Boolean> = _isPinging.asStateFlow()

    private val _isSyncingFree = MutableStateFlow(false)
    val isSyncingFree: StateFlow<Boolean> = _isSyncingFree.asStateFlow()

    private val _isAddingWarp = MutableStateFlow(false)
    val isAddingWarp: StateFlow<Boolean> = _isAddingWarp.asStateFlow()

    private val _uiMessage = MutableStateFlow<String?>(null)
    val uiMessage: StateFlow<String?> = _uiMessage.asStateFlow()

    init {
        loadInstalledApps()
        viewModelScope.launch(Dispatchers.IO) {
            FreeServerRepository.ensureDefaultSubscriptions(db.subscriptionDao())
        }
    }

    fun clearMessage() {
        _uiMessage.value = null
    }

    fun selectServer(serverId: Long) {
        prefs.setSelectedServerId(serverId)
    }

    // --- Cloudflare WARP (Free, Trusted, WireGuard) ---

    fun addCloudflareWarp() {
        if (_isAddingWarp.value) return
        viewModelScope.launch {
            _isAddingWarp.value = true
            try {
                val result = FreeServerRepository.registerAndVerifyWarpPool()
                result.onSuccess { warpServers ->
                    var firstId = -1L
                    warpServers.forEach { s ->
                        val id = db.serverDao().insert(s)
                        if (firstId <= 0) firstId = id
                    }
                    if (prefs.selectedServerId.value <= 0 && firstId > 0) {
                        prefs.setSelectedServerId(firstId)
                    }
                    val verifiedCount = warpServers.count { it.verified }
                    _uiMessage.value = if (verifiedCount > 0) {
                        "Added $verifiedCount verified Cloudflare WARP endpoint(s) (fastest ${warpServers.first().latencyMs} ms)"
                    } else {
                        "Cloudflare WARP registered (UDP verification timed out; retry on Wi-Fi/mobile)"
                    }
                }.onFailure { err ->
                    _uiMessage.value = err.message ?: "WARP registration failed"
                }
            } finally {
                _isAddingWarp.value = false
            }
        }
    }

    fun addWireGuardConf(rawConf: String, customName: String = "", onDone: () -> Unit = {}) {
        viewModelScope.launch {
            WireGuardConfigParser.parse(rawConf, customName).onSuccess { wg ->
                val server = ServerEntity(
                    name = wg.name,
                    protocol = ProtocolType.WIREGUARD,
                    trustTier = TrustTier.PERSONAL,
                    host = wg.host,
                    port = wg.port,
                    wgPrivateKey = wg.privateKey,
                    wgPeerPublicKey = wg.peerPublicKey,
                    wgClientIpv4 = wg.clientIpv4,
                    wgClientIpv6 = wg.clientIpv6
                )
                val id = db.serverDao().insert(server)
                if (prefs.selectedServerId.value <= 0) {
                    prefs.setSelectedServerId(id)
                }
                onDone()
                enrichAndVerifyServer(server.copy(id = id))
            }.onFailure { err ->
                _uiMessage.value = err.message ?: "Invalid WireGuard .conf"
            }
        }
    }

    fun setMaxLatencyMs(ms: Int) {
        prefs.setMaxLatencyMs(ms)
        _uiMessage.value = if (ms > 0) "Max sync latency filter set to ≤${ms} ms" else "Latency filter set to No Limit"
    }

    fun setAutoSyncConfig(enabled: Boolean, intervalMinutes: Int) {
        val cleanMin = intervalMinutes.coerceIn(15, 1440)
        prefs.setAutoSyncEnabled(enabled)
        prefs.setAutoSyncIntervalMinutes(cleanMin)
        ServerSyncScheduler.applySchedule(app, enabled, cleanMin)
        _uiMessage.value = if (enabled) {
            "Auto-fetch enabled every ${formatIntervalLabel(cleanMin)}"
        } else {
            "Auto-fetch disabled"
        }
    }

    private fun formatIntervalLabel(minutes: Int): String = when {
        minutes % 60 == 0 -> "${minutes / 60}h"
        else -> "${minutes}m"
    }

    // --- Verified Free Subscriptions (Real HTTP 204 Filter) ---

    fun syncAndVerifyFreeServers() {
        if (_isSyncingFree.value) return
        viewModelScope.launch {
            _isSyncingFree.value = true
            try {
                val cutoff = prefs.maxLatencyMs.value
                val res = FreeServerRepository.syncAndVerifySubscriptions(db, maxLatencyMs = cutoff)
                if (prefs.selectedServerId.value <= 0) {
                    db.serverDao().getAllOnce().firstOrNull()?.let { prefs.setSelectedServerId(it.id) }
                }
                val cutoffNote = if (cutoff > 0) " (≤${cutoff}ms)" else ""
                _uiMessage.value =
                    "Verified ${res.verifiedUsable} usable servers$cutoffNote out of ${res.fetchedCandidates} tested"
            } catch (e: Exception) {
                _uiMessage.value = "Sync failed: ${e.message}"
            } finally {
                _isSyncingFree.value = false
            }
        }
    }

    fun addSubscription(name: String, url: String) {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            _uiMessage.value = "Subscription URL must start with https:// or http://"
            return
        }
        viewModelScope.launch {
            db.subscriptionDao().insert(
                SubscriptionEntity(
                    name = name.trim().ifBlank { cleanUrl.substringAfter("://").substringBefore("/") },
                    url = cleanUrl,
                    enabled = true
                )
            )
            _uiMessage.value = "Subscription added — tap Sync Free to test & import usable nodes"
        }
    }

    fun toggleSubscription(sub: SubscriptionEntity) {
        viewModelScope.launch {
            db.subscriptionDao().update(sub.copy(enabled = !sub.enabled))
        }
    }

    fun deleteSubscription(sub: SubscriptionEntity) {
        viewModelScope.launch {
            db.serverDao().deleteCommunityBySource(sub.url)
            db.subscriptionDao().delete(sub)
        }
    }

    // --- Personal Outline Servers ---

    fun addServerFromKey(rawKey: String, customName: String = "", onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val parsed = OutlineKeyParser.parse(rawKey)
            parsed.onSuccess { key ->
                val server = ServerEntity(
                    name = customName.ifBlank { key.name },
                    protocol = ProtocolType.OUTLINE,
                    trustTier = TrustTier.PERSONAL,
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
                enrichAndVerifyServer(server.copy(id = id))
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
                    enrichAndVerifyServer(updated)
                    return@launch
                }
            }
            val server = ServerEntity(
                name = cleanName,
                protocol = ProtocolType.OUTLINE,
                trustTier = TrustTier.PERSONAL,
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
            enrichAndVerifyServer(server.copy(id = id))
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

    /**
     * Re-verifies all servers with REAL end-to-end HTTP 204 checks and automatically
     * prunes dead community relays so only usable servers remain in the list.
     */
    fun verifyAllAndPruneDead() {
        viewModelScope.launch {
            if (_isPinging.value) return@launch
            _isPinging.value = true
            try {
                val list = db.serverDao().getAllOnce()
                list.map { server ->
                    async(Dispatchers.IO) {
                        enrichAndVerifyServer(server)
                    }
                }.awaitAll()
                val pruned = db.serverDao().deleteUnusableCommunityServers()
                _uiMessage.value = if (pruned > 0) {
                    "Verification done — removed $pruned dead community server(s)"
                } else {
                    "Verification done — all servers tested with HTTP 204"
                }
            } finally {
                _isPinging.value = false
            }
        }
    }

    private suspend fun enrichAndVerifyServer(server: ServerEntity) {
        val realLatency = FreeServerRepository.verifyServerEndToEnd(server)
        db.serverDao().updateVerification(
            serverId = server.id,
            latencyMs = realLatency,
            verified = realLatency > 0,
            checkedAt = System.currentTimeMillis()
        )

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
