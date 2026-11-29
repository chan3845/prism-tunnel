package com.outlinevpn.client.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.outlinevpn.client.data.ConnectionState
import com.outlinevpn.client.data.OutlineKeyParser
import com.outlinevpn.client.data.ServerEntity
import com.outlinevpn.client.data.ServerTrafficSummary
import com.outlinevpn.client.data.SubscriptionEntity
import com.outlinevpn.client.data.TrustTier
import com.outlinevpn.client.data.formatBytes
import com.outlinevpn.client.ui.theme.Amber400
import com.outlinevpn.client.ui.theme.Emerald400
import com.outlinevpn.client.ui.theme.Rose400
import com.outlinevpn.client.ui.theme.Sky400
import com.outlinevpn.client.ui.theme.Slate800
import com.outlinevpn.client.ui.theme.Slate900
import com.outlinevpn.client.ui.theme.TextSecondary
import com.outlinevpn.client.vpn.VpnRuntimeState
import kotlinx.coroutines.delay

@Composable
fun ServersScreen(
    servers: List<ServerEntity>,
    subscriptions: List<SubscriptionEntity>,
    trafficMap: Map<Long, ServerTrafficSummary>,
    selectedServerId: Long,
    runtimeState: VpnRuntimeState,
    adBlockEnabled: Boolean,
    isPinging: Boolean,
    isSyncingFree: Boolean,
    isAddingWarp: Boolean,
    maxLatencyMs: Int,
    autoSyncEnabled: Boolean,
    autoSyncIntervalMinutes: Int,
    onSelectServer: (Long) -> Unit,
    onConnectRequest: (Long) -> Unit,
    onDisconnect: () -> Unit,
    onAddFromKey: (String, String, () -> Unit) -> Unit,
    onAddManual: (String, String, Int, String, String, String, Long?, () -> Unit) -> Unit,
    onAddWireGuardConf: (String, String, () -> Unit) -> Unit,
    onDeleteServer: (ServerEntity) -> Unit,
    onVerifyAndPrune: () -> Unit,
    onAddCloudflareWarp: () -> Unit,
    onSyncFreeServers: () -> Unit,
    onAddSubscription: (String, String) -> Unit,
    onToggleSubscription: (SubscriptionEntity) -> Unit,
    onDeleteSubscription: (SubscriptionEntity) -> Unit,
    onSetMaxLatencyMs: (Int) -> Unit,
    onSetAutoSyncConfig: (Boolean, Int) -> Unit,
    onToggleAdBlock: (Boolean) -> Unit
) {
    var showAddDialog by remember { mutableStateOf(false) }
    var showSubscriptionsDialog by remember { mutableStateOf(false) }
    var editingServer by remember { mutableStateOf<ServerEntity?>(null) }
    var selectedFilter by remember { mutableIntStateOf(0) } // 0=All, 1=Trusted, 2=Fast<200ms, 3=Community

    val filteredServers = remember(servers, selectedFilter) {
        when (selectedFilter) {
            1 -> servers.filter { it.trustTier == TrustTier.PERSONAL || it.trustTier == TrustTier.TRUSTED_FREE }
            2 -> servers.filter { it.latencyMs in 1..499 }
            3 -> servers.filter { it.trustTier == TrustTier.COMMUNITY }
            else -> servers
        }
    }

    val activeOrSelectedServer = remember(servers, selectedServerId, runtimeState.activeServerId) {
        servers.firstOrNull { it.id == runtimeState.activeServerId }
            ?: servers.firstOrNull { it.id == selectedServerId }
            ?: servers.firstOrNull()
    }

    Scaffold(
        containerColor = Color.Transparent,
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    editingServer = null
                    showAddDialog = true
                },
                containerColor = Sky400,
                contentColor = Color(0xFF090E1A),
                icon = { Icon(Icons.Default.Add, contentDescription = "Add Server") },
                text = { Text("Add Server", fontWeight = FontWeight.SemiBold) }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 92.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "PrismTunnel",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "v1.2.0",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            item {
                ConnectionHeroCard(
                    server = activeOrSelectedServer,
                    runtimeState = runtimeState,
                    adBlockEnabled = adBlockEnabled,
                    onToggleConnection = {
                        if (runtimeState.state == ConnectionState.CONNECTED ||
                            runtimeState.state == ConnectionState.CONNECTING
                        ) {
                            onDisconnect()
                        } else if (activeOrSelectedServer != null) {
                            onConnectRequest(activeOrSelectedServer.id)
                        } else {
                            showAddDialog = true
                        }
                    },
                    onToggleAdBlock = onToggleAdBlock
                )
            }

            // Free & Verified Servers Action Bar
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Slate900),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Free Verified Servers",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                            TextButton(
                                onClick = { showSubscriptionsDialog = true },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Icon(
                                    Icons.Default.RssFeed,
                                    contentDescription = "Sources",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("Sources & Auto")
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = onAddCloudflareWarp,
                                enabled = !isAddingWarp,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                if (isAddingWarp) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(15.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(
                                        Icons.Default.VerifiedUser,
                                        contentDescription = null,
                                        tint = Emerald400,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    if (isAddingWarp) "Registering…" else "+ WARP Free",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }

                            OutlinedButton(
                                onClick = onSyncFreeServers,
                                enabled = !isSyncingFree,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                if (isSyncingFree) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(15.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(
                                        Icons.Default.CloudDownload,
                                        contentDescription = null,
                                        tint = Sky400,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    if (isSyncingFree) "Testing 204…" else "Sync Free",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                        val filterDesc = if (maxLatencyMs > 0) "≤${maxLatencyMs}ms" else "No limit"
                        val autoDesc = if (autoSyncEnabled) {
                            val label = if (autoSyncIntervalMinutes % 60 == 0) "${autoSyncIntervalMinutes / 60}h" else "${autoSyncIntervalMinutes}m"
                            "Auto-fetch: every $label"
                        } else {
                            "Auto-fetch: Off"
                        }
                        Text(
                            text = "HTTP 204 Filter: $filterDesc · $autoDesc · Sources: ${subscriptions.count { it.enabled }}",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Usable Servers (${filteredServers.size}/${servers.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        TextButton(
                            onClick = onVerifyAndPrune,
                            enabled = !isPinging && servers.isNotEmpty()
                        ) {
                            if (isPinging) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = "Verify All",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(if (isPinging) "Verifying…" else "Verify & Prune")
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf("All", "Trusted / Personal", "Fast <500ms", "Community").forEachIndexed { idx, label ->
                            FilterChip(
                                selected = selectedFilter == idx,
                                onClick = { selectedFilter = idx },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }
            }

            if (filteredServers.isEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Slate900),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                Icons.Default.Shield,
                                contentDescription = null,
                                tint = Sky400,
                                modifier = Modifier.size(40.dp)
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                if (servers.isEmpty()) "No servers added yet" else "No servers match this filter",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Tap '+ WARP Free' for Cloudflare WireGuard, 'Sync Free' for HTTP 204-verified public nodes, or 'Add Server' for Outline / WireGuard .conf (Proton VPN, Mullvad, etc.).",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                    }
                }
            } else {
                items(filteredServers, key = { it.id }) { server ->
                    val isSelected = server.id == activeOrSelectedServer?.id
                    val isConnected = runtimeState.state == ConnectionState.CONNECTED &&
                        runtimeState.activeServerId == server.id
                    ServerListItemCard(
                        server = server,
                        traffic = trafficMap[server.id],
                        isSelected = isSelected,
                        isConnected = isConnected,
                        onSelect = { onSelectServer(server.id) },
                        onConnect = { onConnectRequest(server.id) },
                        onEdit = {
                            if (!server.isWireGuard) {
                                editingServer = server
                                showAddDialog = true
                            }
                        },
                        onDelete = { onDeleteServer(server) }
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        AddOrEditServerDialog(
            editingServer = editingServer,
            onDismiss = { showAddDialog = false },
            onSaveKey = { key, name ->
                onAddFromKey(key, name) { showAddDialog = false }
            },
            onSaveManual = { name, host, port, cipher, pass, prefix, editId ->
                onAddManual(name, host, port, cipher, pass, prefix, editId) {
                    showAddDialog = false
                }
            },
            onSaveWireGuardConf = { conf, name ->
                onAddWireGuardConf(conf, name) { showAddDialog = false }
            }
        )
    }

    if (showSubscriptionsDialog) {
        ManageSubscriptionsDialog(
            subscriptions = subscriptions,
            maxLatencyMs = maxLatencyMs,
            autoSyncEnabled = autoSyncEnabled,
            autoSyncIntervalMinutes = autoSyncIntervalMinutes,
            onDismiss = { showSubscriptionsDialog = false },
            onAdd = onAddSubscription,
            onToggle = onToggleSubscription,
            onDelete = onDeleteSubscription,
            onSetMaxLatencyMs = onSetMaxLatencyMs,
            onSetAutoSyncConfig = onSetAutoSyncConfig
        )
    }
}

@Composable
private fun ConnectionHeroCard(
    server: ServerEntity?,
    runtimeState: VpnRuntimeState,
    adBlockEnabled: Boolean,
    onToggleConnection: () -> Unit,
    onToggleAdBlock: (Boolean) -> Unit
) {
    val isConnected = runtimeState.state == ConnectionState.CONNECTED
    val isBusy = runtimeState.state == ConnectionState.CONNECTING ||
        runtimeState.state == ConnectionState.DISCONNECTING

    var elapsedSec by remember(runtimeState.connectedSinceMs, isConnected) { mutableIntStateOf(0) }
    LaunchedEffect(runtimeState.connectedSinceMs, isConnected) {
        while (isConnected && runtimeState.connectedSinceMs > 0) {
            elapsedSec = ((System.currentTimeMillis() - runtimeState.connectedSinceMs) / 1000L).toInt()
            delay(1000L)
        }
        elapsedSec = 0
    }

    val accent = when {
        isConnected -> Emerald400
        isBusy -> Amber400
        else -> Sky400
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Slate900),
        border = BorderStroke(1.dp, if (isConnected) Emerald400.copy(alpha = 0.5f) else Slate800),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(accent)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = when (runtimeState.state) {
                                ConnectionState.CONNECTED -> "CONNECTED · ${formatDuration(elapsedSec)}"
                                ConnectionState.CONNECTING -> "CONNECTING…"
                                ConnectionState.DISCONNECTING -> "DISCONNECTING…"
                                ConnectionState.DISCONNECTED -> "DISCONNECTED"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = accent,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (server != null) "${server.countryFlag} ${server.name}" else "No Server Selected",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (server != null) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "${server.countryName}${if (server.city.isNotBlank()) " · ${server.city}" else ""} · ${if (server.isWireGuard) "WireGuard" else "Outline"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        Text(
                            text = "IP: ${server.displayIpPort}  ·  ISP: ${server.isp}${if (server.asn.isNotBlank()) " (${server.asn})" else ""}",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(Modifier.width(12.dp))

                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.16f))
                        .clickable(onClick = onToggleConnection),
                    contentAlignment = Alignment.Center
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            color = accent,
                            modifier = Modifier.size(28.dp),
                            strokeWidth = 3.dp
                        )
                    } else {
                        Icon(
                            Icons.Default.PowerSettingsNew,
                            contentDescription = if (isConnected) "Disconnect" else "Connect",
                            tint = accent,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                }
            }

            if (runtimeState.lastError != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Error: ${runtimeState.lastError}",
                    color = Rose400,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Spacer(Modifier.height(14.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Slate800.copy(alpha = 0.7f))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                MetricMini("Download", "↓ ${formatBytes(runtimeState.rxBytesPerSec)}/s", Emerald400)
                MetricMini("Upload", "↑ ${formatBytes(runtimeState.txBytesPerSec)}/s", Sky400)
                MetricMini(
                    "HTTP 204",
                    if (server != null && server.latencyMs > 0) "${server.latencyMs} ms" else "—",
                    latencyColor(server?.latencyMs ?: -1)
                )
                MetricMini("Ads Blocked", "${runtimeState.sessionBlockedAds}", Amber400)
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Shield,
                        contentDescription = null,
                        tint = if (adBlockEnabled) Emerald400 else TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "DNS Ad Blocker (Live)",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                }
                Switch(checked = adBlockEnabled, onCheckedChange = onToggleAdBlock)
            }
        }
    }
}

@Composable
private fun MetricMini(label: String, value: String, valueColor: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
        Spacer(Modifier.height(2.dp))
        Text(
            value,
            style = MaterialTheme.typography.labelMedium,
            color = valueColor,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun ServerListItemCard(
    server: ServerEntity,
    traffic: ServerTrafficSummary?,
    isSelected: Boolean,
    isConnected: Boolean,
    onSelect: () -> Unit,
    onConnect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val borderColor = when {
        isConnected -> Emerald400
        isSelected -> Sky400
        else -> Slate800
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = Slate900),
        border = BorderStroke(1.dp, borderColor),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(server.countryFlag, fontSize = 26.sp)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = server.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (server.verified) {
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = "Verified HTTP 204",
                                tint = Emerald400,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TrustBadge(server.trustTier)
                        ProtocolBadge(server.isWireGuard)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "${server.countryName} · ${server.displayIpPort}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "ISP: ${server.isp}${if (server.asn.isNotBlank()) " (${server.asn})" else ""}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Real HTTP 204 latency pill
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(latencyColor(server.latencyMs).copy(alpha = 0.15f))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Speed,
                            contentDescription = null,
                            tint = latencyColor(server.latencyMs),
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (server.latencyMs > 0) "${server.latencyMs} ms" else "—",
                            style = MaterialTheme.typography.labelSmall,
                            color = latencyColor(server.latencyMs),
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Today: ${formatBytes(traffic?.dailyTotal ?: 0L)}  ·  Total: ${formatBytes(traffic?.allTimeTotal ?: 0L)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                    Text(
                        text = if (server.isWireGuard) "WireGuard · ${server.wgClientIpv4}" else "Cipher: ${server.cipher}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary.copy(alpha = 0.75f)
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!isConnected) {
                        TextButton(onClick = onConnect) {
                            Text("Connect", color = Sky400, fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        Text(
                            "ACTIVE",
                            color = Emerald400,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                    }
                    if (!server.isWireGuard) {
                        IconButton(onClick = onEdit, modifier = Modifier.size(34.dp)) {
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = "Edit",
                                tint = TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = "Delete",
                            tint = Rose400,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrustBadge(tier: String) {
    val (label, color) = when (tier) {
        TrustTier.TRUSTED_FREE -> "TRUSTED FREE" to Emerald400
        TrustTier.COMMUNITY -> "COMMUNITY RELAY" to Amber400
        else -> "PERSONAL" to Sky400
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.Bold,
            fontSize = 10.sp
        )
    }
}

@Composable
private fun ProtocolBadge(isWireGuard: Boolean) {
    val label = if (isWireGuard) "WIREGUARD" else "OUTLINE"
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Slate800)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
            fontWeight = FontWeight.Medium,
            fontSize = 10.sp
        )
    }
}

@Composable
private fun ManageSubscriptionsDialog(
    subscriptions: List<SubscriptionEntity>,
    maxLatencyMs: Int,
    autoSyncEnabled: Boolean,
    autoSyncIntervalMinutes: Int,
    onDismiss: () -> Unit,
    onAdd: (String, String) -> Unit,
    onToggle: (SubscriptionEntity) -> Unit,
    onDelete: (SubscriptionEntity) -> Unit,
    onSetMaxLatencyMs: (Int) -> Unit,
    onSetAutoSyncConfig: (Boolean, Int) -> Unit
) {
    var nameInput by remember { mutableStateOf("") }
    var urlInput by remember { mutableStateOf("") }
    var customMinInput by remember(autoSyncIntervalMinutes) {
        mutableStateOf(autoSyncIntervalMinutes.toString())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Slate900,
        title = { Text("Sources, Filter & Auto-Fetch", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 1. Max HTTP 204 Latency Cutoff Filter
                Text(
                    text = "Max HTTP 204 Latency Filter (Sync)",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        500 to "≤500ms",
                        1000 to "≤1s",
                        1500 to "≤1.5s",
                        2500 to "≤2.5s",
                        0 to "No limit"
                    ).forEach { (ms, label) ->
                        FilterChip(
                            selected = maxLatencyMs == ms,
                            onClick = { onSetMaxLatencyMs(ms) },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                // 2. Background Auto-Fetch with Custom Interval
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Slate800)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Auto-Fetch Free Servers",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Runs in background via WorkManager",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                    Switch(
                        checked = autoSyncEnabled,
                        onCheckedChange = { enabled ->
                            val mins = customMinInput.toIntOrNull()?.coerceIn(15, 1440) ?: autoSyncIntervalMinutes
                            onSetAutoSyncConfig(enabled, mins)
                        }
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(15 to "15m", 30 to "30m", 60 to "1h", 180 to "3h", 360 to "6h", 720 to "12h", 1440 to "24h")
                        .forEach { (mins, label) ->
                            FilterChip(
                                selected = autoSyncIntervalMinutes == mins,
                                onClick = {
                                    customMinInput = mins.toString()
                                    onSetAutoSyncConfig(autoSyncEnabled, mins)
                                },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = customMinInput,
                        onValueChange = { customMinInput = it.filter(Char::isDigit) },
                        label = { Text("Custom minutes (≥15)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = {
                            val mins = customMinInput.toIntOrNull()?.coerceIn(15, 1440) ?: 60
                            customMinInput = mins.toString()
                            onSetAutoSyncConfig(true, mins)
                        }
                    ) {
                        Text("Apply")
                    }
                }

                // 3. Subscription Sources
                Text(
                    text = "Subscription Sources",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )

                subscriptions.forEach { sub ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Slate800)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = sub.name,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (sub.lastSyncedAt > 0) {
                                    "Usable: ${sub.usableCount}/${sub.totalFetchedCount}"
                                } else {
                                    sub.url
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(checked = sub.enabled, onCheckedChange = { onToggle(sub) })
                        IconButton(onClick = { onDelete(sub) }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "Remove",
                                tint = Rose400,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("Source Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("Subscription URL (https://...)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        if (urlInput.isNotBlank()) {
                            onAdd(nameInput, urlInput)
                            nameInput = ""
                            urlInput = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Sky400,
                        contentColor = Color(0xFF090E1A)
                    )
                ) {
                    Text("Add Subscription URL", fontWeight = FontWeight.Bold)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddOrEditServerDialog(
    editingServer: ServerEntity?,
    onDismiss: () -> Unit,
    onSaveKey: (String, String) -> Unit,
    onSaveManual: (String, String, Int, String, String, String, Long?) -> Unit,
    onSaveWireGuardConf: (String, String) -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(if (editingServer != null) 1 else 0) }
    var keyInput by remember { mutableStateOf(editingServer?.accessKey.orEmpty()) }
    var keyNameInput by remember { mutableStateOf(editingServer?.name.orEmpty()) }

    var nameInput by remember { mutableStateOf(editingServer?.name.orEmpty()) }
    var hostInput by remember { mutableStateOf(editingServer?.host.orEmpty()) }
    var portInput by remember { mutableStateOf(editingServer?.port?.toString() ?: "443") }
    var cipherInput by remember {
        mutableStateOf(editingServer?.cipher ?: OutlineKeyParser.supportedCiphers.first())
    }
    var passwordInput by remember { mutableStateOf(editingServer?.password.orEmpty()) }
    var prefixInput by remember { mutableStateOf(editingServer?.prefix.orEmpty()) }
    var cipherDropdownExpanded by remember { mutableStateOf(false) }

    var wgConfInput by remember { mutableStateOf("") }
    var wgNameInput by remember { mutableStateOf("") }

    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val confFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()?.let { content ->
                wgConfInput = content
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Slate900,
        title = {
            Text(
                if (editingServer != null) "Edit Server" else "Add VPN Server",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TabRow(selectedTabIndex = selectedTab, containerColor = Slate800) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text("Outline", maxLines = 1) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text("Manual", maxLines = 1) }
                    )
                    Tab(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        text = { Text("WG .conf", maxLines = 1) }
                    )
                }

                when (selectedTab) {
                    0 -> {
                        OutlinedTextField(
                            value = keyInput,
                            onValueChange = { keyInput = it },
                            label = { Text("ss:// or ssconf:// key") },
                            placeholder = { Text("ss://Y2hhY2hhMjA...@1.2.3.4:8388/?outline=1#SG") },
                            minLines = 3,
                            maxLines = 4,
                            trailingIcon = {
                                IconButton(onClick = {
                                    clipboard.getText()?.text?.let { keyInput = it }
                                }) {
                                    Icon(Icons.Default.ContentPaste, contentDescription = "Paste")
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = keyNameInput,
                            onValueChange = { keyNameInput = it },
                            label = { Text("Custom Name (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    1 -> {
                        OutlinedTextField(
                            value = nameInput,
                            onValueChange = { nameInput = it },
                            label = { Text("Server Name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = hostInput,
                                onValueChange = { hostInput = it },
                                label = { Text("IP / Host") },
                                singleLine = true,
                                modifier = Modifier.weight(2f)
                            )
                            OutlinedTextField(
                                value = portInput,
                                onValueChange = { portInput = it.filter(Char::isDigit) },
                                label = { Text("Port") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        ExposedDropdownMenuBox(
                            expanded = cipherDropdownExpanded,
                            onExpandedChange = { cipherDropdownExpanded = !cipherDropdownExpanded }
                        ) {
                            OutlinedTextField(
                                value = cipherInput,
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("Cipher Method") },
                                trailingIcon = {
                                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = cipherDropdownExpanded)
                                },
                                modifier = Modifier
                                    .menuAnchor()
                                    .fillMaxWidth()
                            )
                            ExposedDropdownMenu(
                                expanded = cipherDropdownExpanded,
                                onDismissRequest = { cipherDropdownExpanded = false }
                            ) {
                                OutlineKeyParser.supportedCiphers.forEach { method ->
                                    DropdownMenuItem(
                                        text = { Text(method) },
                                        onClick = {
                                            cipherInput = method
                                            cipherDropdownExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            value = passwordInput,
                            onValueChange = { passwordInput = it },
                            label = { Text("Password / Secret") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = prefixInput,
                            onValueChange = { prefixInput = it },
                            label = { Text("Outline Prefix (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    2 -> {
                        Text(
                            text = "Import WireGuard .conf from Proton VPN Free, Mullvad, IVPN, or your own server.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        OutlinedButton(
                            onClick = { confFilePicker.launch(arrayOf("*/*")) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Pick .conf File")
                        }
                        OutlinedTextField(
                            value = wgConfInput,
                            onValueChange = { wgConfInput = it },
                            label = { Text("Or paste WireGuard .conf") },
                            placeholder = { Text("[Interface]\nPrivateKey = ...\n[Peer]\nPublicKey = ...\nEndpoint = ...") },
                            minLines = 4,
                            maxLines = 6,
                            trailingIcon = {
                                IconButton(onClick = {
                                    clipboard.getText()?.text?.let { wgConfInput = it }
                                }) {
                                    Icon(Icons.Default.ContentPaste, contentDescription = "Paste")
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = wgNameInput,
                            onValueChange = { wgNameInput = it },
                            label = { Text("Custom Name (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    when (selectedTab) {
                        0 -> onSaveKey(keyInput, keyNameInput)
                        1 -> {
                            val port = portInput.toIntOrNull() ?: 443
                            if (hostInput.isNotBlank() && passwordInput.isNotBlank() && port in 1..65535) {
                                onSaveManual(
                                    nameInput,
                                    hostInput,
                                    port,
                                    cipherInput,
                                    passwordInput,
                                    prefixInput,
                                    editingServer?.id
                                )
                            }
                        }
                        2 -> if (wgConfInput.isNotBlank()) {
                            onSaveWireGuardConf(wgConfInput, wgNameInput)
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Sky400, contentColor = Color(0xFF090E1A))
            ) {
                Text("Save", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

private fun latencyColor(ms: Int): Color = when {
    ms <= 0 -> TextSecondary
    ms < 150 -> Emerald400
    ms < 350 -> Amber400
    else -> Rose400
}

private fun formatDuration(totalSec: Int): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format("%02d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
}
