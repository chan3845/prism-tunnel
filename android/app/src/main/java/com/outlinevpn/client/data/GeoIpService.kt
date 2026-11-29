package com.outlinevpn.client.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import outlineengine.Outlineengine
import java.net.InetAddress
import java.util.concurrent.TimeUnit

data class ServerGeoInfo(
    val resolvedIp: String,
    val countryName: String,
    val countryCode: String,
    val city: String,
    val isp: String,
    val asn: String
)

object GeoIpService {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    /**
     * Resolves host to IP and looks up Country, City, ISP, and ASN metadata.
     */
    suspend fun lookupServer(host: String): ServerGeoInfo? = withContext(Dispatchers.IO) {
        val ip = runCatching { InetAddress.getByName(host).hostAddress }.getOrNull() ?: host

        // Primary: ipwho.is (HTTPS, free, returns country, country_code, city, connection.isp, connection.asn)
        fetchFromIpWhoIs(ip) ?: fetchFromIpApi(ip) ?: ServerGeoInfo(
            resolvedIp = ip,
            countryName = "Unknown",
            countryCode = "",
            city = "",
            isp = "Unknown ISP",
            asn = ""
        )
    }

    private fun fetchFromIpWhoIs(ip: String): ServerGeoInfo? = runCatching {
        val req = Request.Builder().url("https://ipwho.is/$ip").get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val json = JSONObject(resp.body?.string().orEmpty())
            if (!json.optBoolean("success", false)) return null
            val conn = json.optJSONObject("connection")
            val isp = conn?.optString("isp").orEmpty()
                .ifBlank { conn?.optString("org").orEmpty() }
                .ifBlank { "Unknown ISP" }
            val asnNum = conn?.optInt("asn", 0) ?: 0
            ServerGeoInfo(
                resolvedIp = json.optString("ip", ip),
                countryName = json.optString("country", "Unknown"),
                countryCode = json.optString("country_code", ""),
                city = json.optString("city", ""),
                isp = isp,
                asn = if (asnNum > 0) "AS$asnNum" else ""
            )
        }
    }.getOrNull()

    private fun fetchFromIpApi(ip: String): ServerGeoInfo? = runCatching {
        val req = Request.Builder()
            .url("http://ip-api.com/json/$ip?fields=status,country,countryCode,city,isp,as,query")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val json = JSONObject(resp.body?.string().orEmpty())
            if (json.optString("status") != "success") return null
            ServerGeoInfo(
                resolvedIp = json.optString("query", ip),
                countryName = json.optString("country", "Unknown"),
                countryCode = json.optString("countryCode", ""),
                city = json.optString("city", ""),
                isp = json.optString("isp", "Unknown ISP"),
                asn = json.optString("as", "").substringBefore(" ")
            )
        }
    }.getOrNull()

    /**
     * Measures real TCP handshake latency to the Outline server via the Go engine.
     */
    suspend fun measureLatencyMs(host: String, port: Int, timeoutMs: Int = 3000): Int =
        withContext(Dispatchers.IO) {
            runCatching {
                Outlineengine.measureLatencyMs(host, port.toLong(), timeoutMs.toLong()).toInt()
            }.getOrDefault(-1)
        }
}

