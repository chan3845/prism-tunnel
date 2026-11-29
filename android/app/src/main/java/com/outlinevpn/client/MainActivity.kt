package com.outlinevpn.client

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AltRoute
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.content.ContextCompat
import com.outlinevpn.client.ui.MainViewModel
import com.outlinevpn.client.ui.screens.AdBlockScreen
import com.outlinevpn.client.ui.screens.ServersScreen
import com.outlinevpn.client.ui.screens.SplitTunnelScreen
import com.outlinevpn.client.ui.screens.UsageScreen
import com.outlinevpn.client.ui.theme.OutlineVpnTheme
import com.outlinevpn.client.ui.theme.Slate900
import com.outlinevpn.client.ui.theme.Slate950

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private var pendingServerIdToConnect: Long = -1L

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && pendingServerIdToConnect > 0) {
            viewModel.connect(pendingServerIdToConnect)
        }
        pendingServerIdToConnect = -1L
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Mandatory Android 16 (API 36) edge-to-edge support
        enableEdgeToEdge()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            OutlineVpnTheme {
                OutlineVpnApp(
                    viewModel = viewModel,
                    onRequestVpnConnect = { serverId -> requestVpnAndConnect(serverId) }
                )
            }
        }
    }

    private fun requestVpnAndConnect(serverId: Long) {
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            pendingServerIdToConnect = serverId
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            viewModel.connect(serverId)
        }
    }
}

private enum class NavTab(val label: String, val icon: ImageVector) {
    SERVERS("Servers", Icons.Default.Dns),
    SPLIT("Split Tunnel", Icons.Default.AltRoute),
    USAGE("Usage", Icons.Default.BarChart),
    ADBLOCK("Ad Block", Icons.Default.Shield)
}

@Composable
private fun OutlineVpnApp(
    viewModel: MainViewModel,
    onRequestVpnConnect: (Long) -> Unit
) {
    var selectedTabIndex by remember { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }

    val servers by viewModel.servers.collectAsState()
    val subscriptions by viewModel.subscriptions.collectAsState()
    val serverTraffic by viewModel.serverTraffic.collectAsState()
    val appTraffic by viewModel.appTraffic.collectAsState()
    val selectedServerId by viewModel.selectedServerId.collectAsState()
    val runtimeState by viewModel.runtimeState.collectAsState()
    val splitMode by viewModel.splitMode.collectAsState()
    val splitPackages by viewModel.splitPackages.collectAsState()
    val installedApps by viewModel.installedApps.collectAsState()
    val adBlockEnabled by viewModel.adBlockEnabled.collectAsState()
    val customDomains by viewModel.customBlockedDomains.collectAsState()
    val totalBlockedAds by viewModel.totalBlockedAds.collectAsState()
    val isPinging by viewModel.isPinging.collectAsState()
    val isSyncingFree by viewModel.isSyncingFree.collectAsState()
    val isAddingWarp by viewModel.isAddingWarp.collectAsState()
    val maxLatencyMs by viewModel.maxLatencyMs.collectAsState()
    val autoSyncEnabled by viewModel.autoSyncEnabled.collectAsState()
    val autoSyncIntervalMinutes by viewModel.autoSyncIntervalMinutes.collectAsState()
    val uiMessage by viewModel.uiMessage.collectAsState()

    val serverTrafficMap = remember(serverTraffic) { serverTraffic.associateBy { it.serverId } }

    LaunchedEffect(uiMessage) {
        val msg = uiMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearMessage()
    }

    Scaffold(
        containerColor = Slate950,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar(containerColor = Slate900) {
                NavTab.entries.forEachIndexed { idx, tab ->
                    NavigationBarItem(
                        selected = selectedTabIndex == idx,
                        onClick = { selectedTabIndex = idx },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (NavTab.entries[selectedTabIndex]) {
                NavTab.SERVERS -> ServersScreen(
                    servers = servers,
                    subscriptions = subscriptions,
                    trafficMap = serverTrafficMap,
                    selectedServerId = selectedServerId,
                    runtimeState = runtimeState,
                    adBlockEnabled = adBlockEnabled,
                    isPinging = isPinging,
                    isSyncingFree = isSyncingFree,
                    isAddingWarp = isAddingWarp,
                    maxLatencyMs = maxLatencyMs,
                    autoSyncEnabled = autoSyncEnabled,
                    autoSyncIntervalMinutes = autoSyncIntervalMinutes,
                    onSelectServer = viewModel::selectServer,
                    onConnectRequest = onRequestVpnConnect,
                    onDisconnect = viewModel::disconnect,
                    onAddFromKey = viewModel::addServerFromKey,
                    onAddManual = viewModel::addManualServer,
                    onAddWireGuardConf = viewModel::addWireGuardConf,
                    onDeleteServer = viewModel::deleteServer,
                    onVerifyAndPrune = viewModel::verifyAllAndPruneDead,
                    onAddCloudflareWarp = viewModel::addCloudflareWarp,
                    onSyncFreeServers = viewModel::syncAndVerifyFreeServers,
                    onAddSubscription = viewModel::addSubscription,
                    onToggleSubscription = viewModel::toggleSubscription,
                    onDeleteSubscription = viewModel::deleteSubscription,
                    onSetMaxLatencyMs = viewModel::setMaxLatencyMs,
                    onSetAutoSyncConfig = viewModel::setAutoSyncConfig,
                    onToggleAdBlock = viewModel::setAdBlockEnabled
                )

                NavTab.SPLIT -> SplitTunnelScreen(
                    mode = splitMode,
                    selectedPackages = splitPackages,
                    installedApps = installedApps,
                    onModeChange = viewModel::setSplitTunnelMode,
                    onTogglePackage = viewModel::toggleSplitPackage
                )

                NavTab.USAGE -> UsageScreen(
                    servers = servers,
                    serverTraffic = serverTraffic,
                    appTraffic = appTraffic,
                    onResetStats = viewModel::resetTrafficStats
                )

                NavTab.ADBLOCK -> AdBlockScreen(
                    enabled = adBlockEnabled,
                    sessionBlockedAds = runtimeState.sessionBlockedAds,
                    totalBlockedAds = totalBlockedAds,
                    customDomains = customDomains,
                    onToggleEnabled = viewModel::setAdBlockEnabled,
                    onAddDomain = viewModel::addCustomBlockedDomain,
                    onRemoveDomain = viewModel::removeCustomBlockedDomain
                )
            }
        }
    }
}

