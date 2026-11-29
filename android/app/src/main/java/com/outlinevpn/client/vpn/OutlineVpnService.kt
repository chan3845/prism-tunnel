package com.outlinevpn.client.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import androidx.core.app.NotificationCompat
import com.outlinevpn.client.MainActivity
import com.outlinevpn.client.data.AppDailyTrafficEntity
import com.outlinevpn.client.data.ConnectionState
import com.outlinevpn.client.data.DefaultAdBlockList
import com.outlinevpn.client.data.OutlineDatabase
import com.outlinevpn.client.data.ServerDailyTrafficEntity
import com.outlinevpn.client.data.SplitTunnelMode
import com.outlinevpn.client.data.VpnPreferences
import com.outlinevpn.client.data.formatBytes
import com.outlinevpn.client.data.todayDateKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import outlineengine.Outlineengine
import outlineengine.PlatformBridge
import outlineengine.Tunnel
import java.net.InetSocketAddress

class OutlineVpnService : VpnService(), PlatformBridge {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tunInterface: ParcelFileDescriptor? = null
    private var tunnel: Tunnel? = null
    private var statsJob: Job? = null
    private var activeServerId: Long = -1L
    private var activeServerName: String = ""

    private lateinit var connectivityManager: ConnectivityManager
    private lateinit var db: OutlineDatabase
    private lateinit var prefs: VpnPreferences

    private val uidAppInfoCache = mutableMapOf<Int, Pair<String, String>>()

    override fun onCreate() {
        super.onCreate()
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        db = OutlineDatabase.getInstance(this)
        prefs = VpnPreferences(this)
        ensureNotificationChannel()
        VpnStateHolder.attachService(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> {
                val serverId = intent.getLongExtra(EXTRA_SERVER_ID, -1L)
                if (serverId > 0) {
                    serviceScope.launch { connectServer(serverId) }
                }
            }
            ACTION_DISCONNECT -> {
                disconnect()
            }
        }
        return START_STICKY
    }

    private suspend fun connectServer(serverId: Long) {
        stopActiveTunnelOnly()
        val server = db.serverDao().getById(serverId)
        if (server == null) {
            VpnStateHolder.update {
                it.copy(state = ConnectionState.DISCONNECTED, lastError = "Server not found")
            }
            stopSelf()
            return
        }

        activeServerId = server.id
        activeServerName = server.name
        VpnStateHolder.update {
            VpnRuntimeState(
                state = ConnectionState.CONNECTING,
                activeServerId = server.id,
                lastError = null
            )
        }

        val notif = buildNotification("Connecting to ${server.name}…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }

        try {
            val builder = Builder()
                .setSession("PrismTunnel - ${server.name}")
                .setMtu(MTU)
                .addAddress("10.111.222.1", 24)
                .addAddress("fd00:111:222::1", 126)
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
                .addDnsServer("1.1.1.1")
                .addDnsServer("8.8.8.8")
                .setBlocking(false)
                .setMetered(false)

            // Exclude our own VPN app so protected/control sockets never loop.
            // All other apps flow through TUN and are dynamically routed per-UID in Go
            // so split-tunnel changes take effect immediately WITHOUT reconnecting!
            runCatching { builder.addDisallowedApplication(packageName) }

            val pfd = builder.establish()
                ?: throw IllegalStateException("VpnService.Builder.establish() returned null")
            tunInterface = pfd

            val splitMode = prefs.splitMode.value
            val splitUidsCsv = resolvePackageSetToUidsCsv(prefs.splitPackages.value)
            val adBlockEnabled = prefs.adBlockEnabled.value
            val adBlockDomains = DefaultAdBlockList.buildCombinedRaw(prefs.customBlockedDomains.value)

            val startedTunnel = if (server.isWireGuard) {
                Outlineengine.startWireGuardTunnel(
                    pfd.fd.toLong(),
                    1280L,
                    server.wgPrivateKey,
                    server.wgPeerPublicKey,
                    "${server.host}:${server.port}",
                    server.wgClientIpv4,
                    server.wgClientIpv6,
                    splitMode.code.toLong(),
                    splitUidsCsv,
                    adBlockEnabled,
                    adBlockDomains,
                    this
                )
            } else {
                Outlineengine.startTunnel(
                    pfd.fd.toLong(),
                    MTU.toLong(),
                    server.host,
                    server.port.toLong(),
                    server.cipher,
                    server.password,
                    server.prefix,
                    splitMode.code.toLong(),
                    splitUidsCsv,
                    adBlockEnabled,
                    adBlockDomains,
                    this
                )
            }
            tunnel = startedTunnel

            VpnStateHolder.update {
                VpnRuntimeState(
                    state = ConnectionState.CONNECTED,
                    activeServerId = server.id,
                    connectedSinceMs = System.currentTimeMillis()
                )
            }
            updateNotification("Connected · ${server.countryFlag} ${server.name}")
            startStatsLoop(server.id)
        } catch (e: Exception) {
            stopActiveTunnelOnly()
            VpnStateHolder.update {
                VpnRuntimeState(
                    state = ConnectionState.DISCONNECTED,
                    activeServerId = -1L,
                    lastError = e.message ?: "Failed to start Outline tunnel"
                )
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /**
     * Live split-tunnel hot-reload: updates Go SplitRouter immediately WITHOUT reconnecting!
     */
    fun updateSplitTunnelLive(mode: SplitTunnelMode, uidsCsv: String) {
        tunnel?.updateSplitTunnel(mode.code.toLong(), uidsCsv)
    }

    /**
     * Live DNS ad-blocker hot-reload: toggles or reloads blocklist WITHOUT reconnecting!
     */
    fun updateAdBlockerLive(enabled: Boolean, rawDomains: String? = null) {
        tunnel?.setAdBlockEnabled(enabled)
        if (rawDomains != null) {
            tunnel?.updateAdBlockDomains(rawDomains)
        }
    }

    /**
     * Registers Cloudflare WARP through the active encrypted VPN tunnel
     * (useful when the local ISP resets direct connections to api.cloudflareclient.com).
     */
    fun registerWarpViaActiveTunnel(): String? {
        return tunnel?.registerWarpAccountJSON()
    }

    private fun startStatsLoop(serverId: Long) {
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            var prevVpnTx = 0L
            var prevVpnRx = 0L
            var prevBlockedAds = 0L
            val prevAppTraffic = mutableMapOf<Int, Pair<Long, Long>>()

            while (isActive) {
                delay(1000L)
                val activeTunnel = tunnel ?: break
                val rawJson = runCatching { activeTunnel.statsJSON }.getOrNull() ?: continue
                val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: continue

                val vpnTx = json.optLong("vpnTx", 0L)
                val vpnRx = json.optLong("vpnRx", 0L)
                val blockedAds = json.optLong("blockedAds", 0L)

                val deltaTx = (vpnTx - prevVpnTx).coerceAtLeast(0L)
                val deltaRx = (vpnRx - prevVpnRx).coerceAtLeast(0L)
                val deltaBlocked = (blockedAds - prevBlockedAds).coerceAtLeast(0L)

                prevVpnTx = vpnTx
                prevVpnRx = vpnRx
                prevBlockedAds = blockedAds

                VpnStateHolder.update {
                    it.copy(
                        sessionVpnTx = vpnTx,
                        sessionVpnRx = vpnRx,
                        txBytesPerSec = deltaTx,
                        rxBytesPerSec = deltaRx,
                        sessionBlockedAds = blockedAds
                    )
                }

                if (deltaBlocked > 0) {
                    prefs.addBlockedAdsDelta(deltaBlocked)
                }

                val today = todayDateKey()
                if (deltaTx > 0 || deltaRx > 0) {
                    val existing = db.trafficDao().getServerDaily(serverId, today)
                    db.trafficDao().upsertServerDaily(
                        ServerDailyTrafficEntity(
                            serverId = serverId,
                            date = today,
                            txBytes = (existing?.txBytes ?: 0L) + deltaTx,
                            rxBytes = (existing?.rxBytes ?: 0L) + deltaRx
                        )
                    )
                }

                val appsObj = json.optJSONObject("apps")
                if (appsObj != null) {
                    val keys = appsObj.keys()
                    while (keys.hasNext()) {
                        val uidStr = keys.next()
                        val uid = uidStr.toIntOrNull() ?: continue
                        val entry = appsObj.optJSONObject(uidStr) ?: continue
                        val appTx = entry.optLong("tx", 0L)
                        val appRx = entry.optLong("rx", 0L)
                        val prev = prevAppTraffic[uid] ?: (0L to 0L)
                        val dTx = (appTx - prev.first).coerceAtLeast(0L)
                        val dRx = (appRx - prev.second).coerceAtLeast(0L)
                        if (dTx > 0 || dRx > 0) {
                            prevAppTraffic[uid] = appTx to appRx
                            val (pkgName, appLabel) = resolveUidToAppInfo(uid)
                            val existingApp = db.trafficDao().getAppDaily(pkgName, today)
                            db.trafficDao().upsertAppDaily(
                                AppDailyTrafficEntity(
                                    packageName = pkgName,
                                    uid = uid,
                                    appName = appLabel,
                                    date = today,
                                    txBytes = (existingApp?.txBytes ?: 0L) + dTx,
                                    rxBytes = (existingApp?.rxBytes ?: 0L) + dRx
                                )
                            )
                        }
                    }
                }

                updateNotification(
                    "$activeServerName · ↓ ${formatBytes(deltaRx)}/s ↑ ${formatBytes(deltaTx)}/s"
                )
            }
        }
    }

    private fun resolveUidToAppInfo(uid: Int): Pair<String, String> {
        uidAppInfoCache[uid]?.let { return it }
        if (uid <= 0) {
            return ("android.system" to "System / OS").also { uidAppInfoCache[uid] = it }
        }
        val pkgs = packageManager.getPackagesForUid(uid)
        val pkg = pkgs?.firstOrNull()
        val result = if (pkg != null) {
            val label = runCatching {
                val info = packageManager.getApplicationInfo(pkg, 0)
                packageManager.getApplicationLabel(info).toString()
            }.getOrDefault(pkg)
            pkg to label
        } else {
            "uid.$uid" to "UID $uid"
        }
        uidAppInfoCache[uid] = result
        return result
    }

    private fun resolvePackageSetToUidsCsv(packages: Set<String>): String {
        return packages.mapNotNull { pkg ->
            runCatching {
                packageManager.getApplicationInfo(pkg, 0).uid
            }.getOrNull()
        }.distinct().joinToString(",")
    }

    // --- PlatformBridge implementation (called from Go engine) ---

    override fun protect(fd: Long): Boolean {
        return super.protect(fd.toInt())
    }

    override fun findConnectionOwnerUid(
        protocol: Long,
        srcIp: String?,
        srcPort: Long,
        dstIp: String?,
        dstPort: Long
    ): Long {
        if (srcIp.isNullOrBlank() || dstIp.isNullOrBlank()) return -1L
        val protoConst = when (protocol.toInt()) {
            6 -> OsConstants.IPPROTO_TCP
            17 -> OsConstants.IPPROTO_UDP
            else -> return -1L
        }
        return runCatching {
            val local = InetSocketAddress(srcIp, srcPort.toInt())
            val remote = InetSocketAddress(dstIp, dstPort.toInt())
            connectivityManager.getConnectionOwnerUid(protoConst, local, remote).toLong()
        }.getOrDefault(-1L)
    }

    private fun stopActiveTunnelOnly() {
        statsJob?.cancel()
        statsJob = null
        runCatching { tunnel?.stop() }
        tunnel = null
        runCatching { tunInterface?.close() }
        tunInterface = null
    }

    private fun disconnect() {
        VpnStateHolder.update { it.copy(state = ConnectionState.DISCONNECTING) }
        stopActiveTunnelOnly()
        activeServerId = -1L
        VpnStateHolder.update { VpnRuntimeState(state = ConnectionState.DISCONNECTED) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        disconnect()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopActiveTunnelOnly()
        VpnStateHolder.detachService(this)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "PrismTunnel Connection",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows active PrismTunnel VPN connection and live speed"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val disconnectIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, OutlineVpnService::class.java).apply { action = ACTION_DISCONNECT },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("PrismTunnel")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Disconnect", disconnectIntent)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    companion object {
        private const val CHANNEL_ID = "outline_vpn_channel"
        private const val NOTIFICATION_ID = 1001
        private const val MTU = 1500

        const val ACTION_CONNECT = "com.outlinevpn.client.ACTION_CONNECT"
        const val ACTION_DISCONNECT = "com.outlinevpn.client.ACTION_DISCONNECT"
        const val EXTRA_SERVER_ID = "extra_server_id"

        fun startConnect(context: Context, serverId: Long) {
            val intent = Intent(context, OutlineVpnService::class.java).apply {
                action = ACTION_CONNECT
                putExtra(EXTRA_SERVER_ID, serverId)
            }
            context.startForegroundService(intent)
        }

        fun startDisconnect(context: Context) {
            val intent = Intent(context, OutlineVpnService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            context.startService(intent)
        }
    }
}

