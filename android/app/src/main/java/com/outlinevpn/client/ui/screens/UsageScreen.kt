package com.outlinevpn.client.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.outlinevpn.client.data.AppTrafficSummary
import com.outlinevpn.client.data.ServerEntity
import com.outlinevpn.client.data.ServerTrafficSummary
import com.outlinevpn.client.data.formatBytes
import com.outlinevpn.client.ui.theme.Emerald400
import com.outlinevpn.client.ui.theme.Rose400
import com.outlinevpn.client.ui.theme.Sky400
import com.outlinevpn.client.ui.theme.Slate800
import com.outlinevpn.client.ui.theme.Slate900
import com.outlinevpn.client.ui.theme.TextSecondary

@Composable
fun UsageScreen(
    servers: List<ServerEntity>,
    serverTraffic: List<ServerTrafficSummary>,
    appTraffic: List<AppTrafficSummary>,
    onResetStats: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = By Server, 1 = By App
    val serverMap = remember(servers) { servers.associateBy { it.id } }
    val trafficMap = remember(serverTraffic) { serverTraffic.associateBy { it.serverId } }

    val totalServerToday = remember(serverTraffic) { serverTraffic.sumOf { it.dailyTotal } }
    val totalServerAllTime = remember(serverTraffic) { serverTraffic.sumOf { it.allTimeTotal } }

    val totalAppToday = remember(appTraffic) { appTraffic.sumOf { it.dailyTotal } }
    val totalAppAllTime = remember(appTraffic) { appTraffic.sumOf { it.allTimeTotal } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Traffic Usage",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            TextButton(onClick = onResetStats) {
                Text("Reset", color = Rose400)
            }
        }

        Spacer(Modifier.height(8.dp))

        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            listOf("By Server", "By App").forEachIndexed { idx, label ->
                SegmentedButton(
                    selected = selectedTab == idx,
                    onClick = { selectedTab = idx },
                    shape = SegmentedButtonDefaults.itemShape(idx, 2),
                    label = { Text(label) }
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // Summary card
        Card(
            colors = CardDefaults.cardColors(containerColor = Slate900),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Today (Daily)", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = formatBytes(if (selectedTab == 0) totalServerToday else totalAppToday),
                        style = MaterialTheme.typography.titleMedium,
                        color = Emerald400,
                        fontWeight = FontWeight.Bold
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("All-Time Total", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = formatBytes(if (selectedTab == 0) totalServerAllTime else totalAppAllTime),
                        style = MaterialTheme.typography.titleMedium,
                        color = Sky400,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        if (selectedTab == 0) {
            val maxServerTotal = (serverTraffic.maxOfOrNull { it.allTimeTotal } ?: 1L).coerceAtLeast(1L)
            if (servers.isEmpty()) {
                EmptyUsageCard("Add a server and connect to see per-server daily & total traffic.")
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(servers, key = { it.id }) { server ->
                        val stats = trafficMap[server.id]
                        val dailyTotal = stats?.dailyTotal ?: 0L
                        val allTimeTotal = stats?.allTimeTotal ?: 0L
                        val ratio = (allTimeTotal.toFloat() / maxServerTotal.toFloat()).coerceIn(0f, 1f)

                        Card(
                            colors = CardDefaults.cardColors(containerColor = Slate900),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${server.countryFlag} ${server.name}",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = formatBytes(allTimeTotal),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = Sky400,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text(
                                    text = "${server.displayIpPort} · ${server.isp}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary,
                                    fontFamily = FontFamily.Monospace
                                )
                                Spacer(Modifier.height(8.dp))
                                LinearProgressIndicator(
                                    progress = { ratio },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp),
                                    color = Sky400,
                                    trackColor = Slate800
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Daily: ${formatBytes(dailyTotal)} (↓${formatBytes(stats?.dailyRx ?: 0)} ↑${formatBytes(stats?.dailyTx ?: 0)})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Emerald400
                                    )
                                    Text(
                                        text = "Total: ↓${formatBytes(stats?.totalRx ?: 0)} ↑${formatBytes(stats?.totalTx ?: 0)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            val maxAppTotal = (appTraffic.maxOfOrNull { it.allTimeTotal } ?: 1L).coerceAtLeast(1L)
            if (appTraffic.isEmpty()) {
                EmptyUsageCard("No per-app traffic recorded yet. Connect to a server and use apps to see per-app usage.")
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(appTraffic, key = { it.packageName }) { app ->
                        val ratio = (app.allTimeTotal.toFloat() / maxAppTotal.toFloat()).coerceIn(0f, 1f)
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Slate900),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = app.appName,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = app.packageName,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = TextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Text(
                                        text = formatBytes(app.allTimeTotal),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = Sky400,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                LinearProgressIndicator(
                                    progress = { ratio },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp),
                                    color = Emerald400,
                                    trackColor = Slate800
                                )
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Today: ${formatBytes(app.dailyTotal)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Emerald400
                                    )
                                    Text(
                                        text = "Total: ↓${formatBytes(app.totalRx)} · ↑${formatBytes(app.totalTx)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyUsageCard(message: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Slate900),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary,
            modifier = Modifier.padding(20.dp)
        )
    }
}

