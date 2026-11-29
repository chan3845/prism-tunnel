package com.outlinevpn.client.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Entity(tableName = "servers")
data class ServerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val accessKey: String,
    val host: String,
    val resolvedIp: String = "",
    val port: Int,
    val cipher: String,
    val password: String,
    val prefix: String = "",
    val countryName: String = "Unknown",
    val countryCode: String = "",
    val city: String = "",
    val isp: String = "Unknown ISP",
    val asn: String = "",
    val latencyMs: Int = -1,
    val createdAt: Long = System.currentTimeMillis()
) {
    val displayIpPort: String
        get() = "${resolvedIp.ifBlank { host }}:$port"

    val countryFlag: String
        get() = countryCodeToFlag(countryCode)
}

@Entity(
    tableName = "server_daily_traffic",
    primaryKeys = ["serverId", "date"]
)
data class ServerDailyTrafficEntity(
    val serverId: Long,
    val date: String, // YYYY-MM-DD
    val txBytes: Long = 0,
    val rxBytes: Long = 0
)

@Entity(
    tableName = "app_daily_traffic",
    primaryKeys = ["packageName", "date"]
)
data class AppDailyTrafficEntity(
    val packageName: String,
    val uid: Int,
    val appName: String,
    val date: String, // YYYY-MM-DD
    val txBytes: Long = 0,
    val rxBytes: Long = 0
)

data class ServerTrafficSummary(
    val serverId: Long,
    val dailyTx: Long,
    val dailyRx: Long,
    val totalTx: Long,
    val totalRx: Long
) {
    val dailyTotal: Long get() = dailyTx + dailyRx
    val allTimeTotal: Long get() = totalTx + totalRx
}

data class AppTrafficSummary(
    val packageName: String,
    val uid: Int,
    val appName: String,
    val dailyTx: Long,
    val dailyRx: Long,
    val totalTx: Long,
    val totalRx: Long
) {
    val dailyTotal: Long get() = dailyTx + dailyRx
    val allTimeTotal: Long get() = totalTx + totalRx
}

enum class SplitTunnelMode(val code: Int, val label: String, val description: String) {
    ALL_APPS(0, "All Apps", "Route all apps through Outline VPN"),
    BYPASS_SELECTED(1, "Bypass Selected", "Selected apps bypass VPN directly"),
    ONLY_SELECTED(2, "Only Selected", "Only selected apps route through VPN");

    companion object {
        fun fromCode(code: Int): SplitTunnelMode = entries.firstOrNull { it.code == code } ?: ALL_APPS
    }
}

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    DISCONNECTING
}

data class InstalledAppInfo(
    val packageName: String,
    val uid: Int,
    val label: String,
    val isSystemApp: Boolean
)

fun todayDateKey(): String = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

fun countryCodeToFlag(code: String): String {
    val clean = code.trim().uppercase()
    if (clean.length != 2 || !clean.all { it in 'A'..'Z' }) return "🌐"
    val first = Character.codePointAt(clean, 0) - 0x41 + 0x1F1E6
    val second = Character.codePointAt(clean, 1) - 0x41 + 0x1F1E6
    return String(Character.toChars(first)) + String(Character.toChars(second))
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var idx = 0
    while (value >= 1024.0 && idx < units.lastIndex) {
        value /= 1024.0
        idx++
    }
    return if (idx == 0) "${value.toLong()} B" else String.format("%.2f %s", value, units[idx])
}

