package com.outlinevpn.client.data

import com.outlinevpn.client.vpn.VpnStateHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import outlineengine.Outlineengine
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.TimeUnit

data class SubscriptionSyncResult(
    val fetchedCandidates: Int,
    val verifiedUsable: Int,
    val sourcesProcessed: Int
)

object FreeServerRepository {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    // Ciphers supported by Outline SDK Shadowsocks engine
    private val outlineAeadCiphers = setOf(
        "chacha20-ietf-poly1305",
        "aes-256-gcm",
        "aes-128-gcm",
        "chacha20-poly1305"
    )

    private val legacyDeadUrls = setOf(
        "https://raw.githubusercontent.com/barry-far/V2ray-Configs/main/Splitted-By-Protocol/ss.txt",
        "https://raw.githubusercontent.com/Epodonios/v2ray-configs/main/Splitted-By-Protocol/ss.txt"
    )

    val defaultSubscriptions = listOf(
        SubscriptionEntity(
            name = "Barry-Far Shadowsocks (GitHub)",
            url = "https://raw.githubusercontent.com/barry-far/V2ray-config/main/Splitted-By-Protocol/ss.txt",
            enabled = true
        ),
        SubscriptionEntity(
            name = "V2RayAggregator Shadowsocks (GitHub)",
            url = "https://raw.githubusercontent.com/mahdibland/V2RayAggregator/master/sub/splitted/ss.txt",
            enabled = true
        ),
        SubscriptionEntity(
            name = "SoliSpirit Shadowsocks (GitHub)",
            url = "https://raw.githubusercontent.com/SoliSpirit/v2ray-configs/main/Protocols/ss.txt",
            enabled = true
        )
    )

    suspend fun ensureDefaultSubscriptions(dao: SubscriptionDao) {
        val existing = dao.getAllOnce()
        // Automatically migrate legacy 404 URLs from earlier builds
        val hasOnlyLegacy = existing.isNotEmpty() && existing.all { it.url in legacyDeadUrls }
        if (hasOnlyLegacy) {
            existing.forEach { dao.delete(it) }
            defaultSubscriptions.forEach { dao.insert(it) }
            return
        }
        if (existing.isEmpty()) {
            defaultSubscriptions.forEach { dao.insert(it) }
        }
    }

    /**
     * Registers a fresh, free, legitimate Cloudflare WARP WireGuard profile.
     * If VPN is currently connected, routes registration THROUGH the active VPN tunnel
     * so ISP blocks on api.cloudflareclient.com are bypassed automatically.
     */
    suspend fun registerAndVerifyWarp(): Result<ServerEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val rawJson = try {
                VpnStateHolder.registerWarpViaActiveTunnel()
                    ?: Outlineengine.registerWarpAccountJSON()
            } catch (e: Exception) {
                val msg = e.message.orEmpty()
                if (msg.contains("connection reset", ignoreCase = true) ||
                    msg.contains("timeout", ignoreCase = true) ||
                    msg.contains("EOF", ignoreCase = true)
                ) {
                    throw IllegalStateException(
                        "Cloudflare WARP API is blocked by your ISP. Connect to any Outline/Free server first, then tap '+ WARP Free' again to register through the tunnel."
                    )
                }
                throw e
            }

            val obj = JSONObject(rawJson)
            val privateKey = obj.getString("privateKey")
            val peerPublicKey = obj.getString("peerPublicKey")
            val endpointHost = obj.optString("endpointHost", "engage.cloudflareclient.com")
            val endpointPort = obj.optInt("endpointPort", 2408)
            val clientIPv4 = obj.optString("clientIPv4", "172.16.0.2")
            val clientIPv6 = obj.optString("clientIPv6", "")
            val endpoint = "$endpointHost:$endpointPort"

            val latency = Outlineengine.verifyWireGuardServer(
                privateKey,
                peerPublicKey,
                endpoint,
                clientIPv4,
                clientIPv6,
                1280L,
                7000L
            ).toInt()

            val geo = GeoIpService.lookupServer(endpointHost)

            ServerEntity(
                name = "Cloudflare WARP (Free)",
                protocol = ProtocolType.WIREGUARD,
                trustTier = TrustTier.TRUSTED_FREE,
                host = endpointHost,
                resolvedIp = geo?.resolvedIp ?: endpointHost,
                port = endpointPort,
                wgPrivateKey = privateKey,
                wgPeerPublicKey = peerPublicKey,
                wgClientIpv4 = clientIPv4,
                wgClientIpv6 = clientIPv6,
                countryName = geo?.countryName ?: "Cloudflare Anycast",
                countryCode = geo?.countryCode ?: "",
                city = geo?.city ?: "",
                isp = geo?.isp?.takeIf { it != "Unknown ISP" } ?: "Cloudflare, Inc.",
                asn = geo?.asn?.ifBlank { "AS13335" } ?: "AS13335",
                latencyMs = latency,
                verified = latency > 0,
                lastVerifiedAt = System.currentTimeMillis()
            )
        }
    }

    /**
     * Performs a REAL end-to-end HTTP 204 connectivity check through the server
     * (proving actual working internet, not just TCP port reachability).
     */
    suspend fun verifyServerEndToEnd(server: ServerEntity, timeoutMs: Int = 5500): Int =
        withContext(Dispatchers.IO) {
            runCatching {
                if (server.isWireGuard) {
                    Outlineengine.verifyWireGuardServer(
                        server.wgPrivateKey,
                        server.wgPeerPublicKey,
                        "${server.host}:${server.port}",
                        server.wgClientIpv4,
                        server.wgClientIpv6,
                        1280L,
                        timeoutMs.toLong()
                    ).toInt()
                } else {
                    Outlineengine.verifyOutlineServer(
                        server.host,
                        server.port.toLong(),
                        server.cipher,
                        server.password,
                        server.prefix,
                        timeoutMs.toLong()
                    ).toInt()
                }
            }.getOrDefault(-1)
        }

    /**
     * Parses a raw subscription body (plain ss:// lines or Base64-encoded list)
     * into deduplicated Outline-compatible ParsedOutlineKey candidates.
     */
    fun parseSubscriptionPayload(rawBody: String, maxCandidates: Int = 60): List<ParsedOutlineKey> {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return emptyList()

        val text = if (!trimmed.contains("ss://", ignoreCase = true)) {
            runCatching {
                val cleanB64 = trimmed.replace("\n", "").replace("\r", "").trim()
                String(Base64.getDecoder().decode(cleanB64), StandardCharsets.UTF_8)
            }.getOrDefault(trimmed)
        } else {
            trimmed
        }

        val seen = HashSet<String>()
        val allValid = ArrayList<ParsedOutlineKey>()

        for (line in text.lineSequence()) {
            val l = line.trim()
            if (!l.startsWith("ss://", ignoreCase = true)) continue
            val parsed = runCatching { OutlineKeyParser.parseSsUrl(l) }.getOrNull() ?: continue
            if (parsed.cipher.lowercase() !in outlineAeadCiphers) continue
            val dedupKey = "${parsed.host}:${parsed.port}:${parsed.cipher}:${parsed.password}"
            if (seen.add(dedupKey)) {
                allValid.add(parsed)
            }
        }
        if (allValid.size <= maxCandidates) return allValid
        // Sample across the feed so we don't only test the oldest top lines
        return allValid.shuffled().take(maxCandidates)
    }

    /**
     * Fetches enabled subscriptions, tests candidates concurrently with REAL HTTP 204
     * probes in Go, and saves ONLY verified usable servers to the database.
     */
    suspend fun syncAndVerifySubscriptions(
        db: OutlineDatabase,
        maxCandidatesPerSource: Int = 55,
        maxUsablePerSource: Int = 15
    ): SubscriptionSyncResult = withContext(Dispatchers.IO) {
        ensureDefaultSubscriptions(db.subscriptionDao())
        val enabledSubs = db.subscriptionDao().getEnabledOnce()
        var totalFetched = 0
        var totalUsable = 0

        for (sub in enabledSubs) {
            val body = fetchUrlText(sub.url) ?: continue
            val candidates = parseSubscriptionPayload(body, maxCandidates = maxCandidatesPerSource)
            totalFetched += candidates.size
            if (candidates.isEmpty()) {
                db.subscriptionDao().updateSyncStats(sub.id, System.currentTimeMillis(), 0, 0)
                continue
            }

            // Build JSON batch for concurrent Go HTTP 204 verification
            val jsonArr = JSONArray()
            candidates.forEachIndexed { idx, c ->
                jsonArr.put(
                    JSONObject().apply {
                        put("id", idx.toString())
                        put("host", c.host)
                        put("port", c.port)
                        put("cipher", c.cipher)
                        put("password", c.password)
                        put("prefix", c.prefix)
                    }
                )
            }

            val verifiedJson = Outlineengine.verifyOutlineBatchJSON(jsonArr.toString(), 4500L, 20L)
            val verifiedArr = runCatching { JSONArray(verifiedJson) }.getOrDefault(JSONArray())

            // Replace previous community servers from this source with ONLY verified usable ones
            db.serverDao().deleteCommunityBySource(sub.url)

            val now = System.currentTimeMillis()
            val countToKeep = minOf(verifiedArr.length(), maxUsablePerSource)
            var keptForSource = 0

            for (i in 0 until countToKeep) {
                val item = verifiedArr.getJSONObject(i)
                val idx = item.getString("id").toIntOrNull() ?: continue
                val latencyMs = item.getInt("latencyMs")
                val cand = candidates.getOrNull(idx) ?: continue

                val geo = GeoIpService.lookupServer(cand.host)
                val displayName = cand.name.takeIf { it.isNotBlank() && it != "${cand.host}:${cand.port}" }
                    ?: "${geo?.countryName ?: "Free Node"} #${keptForSource + 1}"

                db.serverDao().insert(
                    ServerEntity(
                        name = displayName,
                        protocol = ProtocolType.OUTLINE,
                        trustTier = TrustTier.COMMUNITY,
                        sourceUrl = sub.url,
                        accessKey = cand.rawKey,
                        host = cand.host,
                        resolvedIp = geo?.resolvedIp ?: cand.host,
                        port = cand.port,
                        cipher = cand.cipher,
                        password = cand.password,
                        prefix = cand.prefix,
                        countryName = geo?.countryName ?: "Unknown",
                        countryCode = geo?.countryCode ?: "",
                        city = geo?.city ?: "",
                        isp = geo?.isp ?: "Community Relay",
                        asn = geo?.asn ?: "",
                        latencyMs = latencyMs,
                        verified = true,
                        lastVerifiedAt = now
                    )
                )
                keptForSource++
            }

            totalUsable += keptForSource
            db.subscriptionDao().updateSyncStats(sub.id, now, keptForSource, candidates.size)
        }

        SubscriptionSyncResult(
            fetchedCandidates = totalFetched,
            verifiedUsable = totalUsable,
            sourcesProcessed = enabledSubs.size
        )
    }

    private fun fetchUrlText(url: String): String? = runCatching {
        val req = Request.Builder()
            .url(url.trim())
            .header("User-Agent", "PrismTunnel/1.0")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string()
        }
    }.getOrNull()
}
