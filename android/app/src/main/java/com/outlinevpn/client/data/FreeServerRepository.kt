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

    // Cloudflare WARP Anycast IPv4 endpoints & alternate UDP ports for high availability
    private val warpCandidateEndpoints = listOf(
        "engage.cloudflareclient.com:2408",
        "162.159.192.1:2408",
        "162.159.193.1:500",
        "162.159.195.1:4500",
        "188.114.96.1:2408",
        "188.114.97.1:1701",
        "188.114.98.1:854",
        "188.114.99.1:2408"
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
        ),
        SubscriptionEntity(
            name = "MatinGhanbari Filtered SS (GitHub)",
            url = "https://raw.githubusercontent.com/MatinGhanbari/v2ray-configs/main/subscriptions/filtered/subs/ss.txt",
            enabled = true
        )
    )

    suspend fun ensureDefaultSubscriptions(dao: SubscriptionDao) {
        val existing = dao.getAllOnce()
        val hasOnlyLegacy = existing.isNotEmpty() && existing.all { it.url in legacyDeadUrls }
        if (hasOnlyLegacy) {
            existing.forEach { dao.delete(it) }
            defaultSubscriptions.forEach { dao.insert(it) }
            return
        }
        if (existing.isEmpty()) {
            defaultSubscriptions.forEach { dao.insert(it) }
            return
        }
        // Add any newly introduced default feeds without duplicating existing URLs
        val existingUrls = existing.map { it.url }.toSet()
        defaultSubscriptions.filter { it.url !in existingUrls }.forEach { dao.insert(it) }
    }

    /**
     * Registers a free, legitimate Cloudflare WARP WireGuard profile and tests
     * multiple Anycast endpoints + alternate UDP ports concurrently (HTTP 204),
     * returning up to 4 fastest verified WARP endpoints for high availability.
     */
    suspend fun registerAndVerifyWarpPool(): Result<List<ServerEntity>> = withContext(Dispatchers.IO) {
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
            val defaultHost = obj.optString("endpointHost", "engage.cloudflareclient.com")
            val defaultPort = obj.optInt("endpointPort", 2408)
            val clientIPv4 = obj.optString("clientIPv4", "172.16.0.2")
            val clientIPv6 = obj.optString("clientIPv6", "")

            val candidates = (listOf("$defaultHost:$defaultPort") + warpCandidateEndpoints).distinct()
            val verifiedJson = Outlineengine.verifyWireGuardEndpointsJSON(
                privateKey,
                peerPublicKey,
                clientIPv4,
                clientIPv6,
                candidates.joinToString(","),
                5500L
            )
            val verifiedArr = runCatching { JSONArray(verifiedJson) }.getOrDefault(JSONArray())
            val now = System.currentTimeMillis()
            val results = ArrayList<ServerEntity>()

            if (verifiedArr.length() > 0) {
                val limit = minOf(verifiedArr.length(), 4)
                for (i in 0 until limit) {
                    val item = verifiedArr.getJSONObject(i)
                    val ep = item.getString("endpoint")
                    val latency = item.getInt("latencyMs")
                    val host = ep.substringBeforeLast(":")
                    val port = ep.substringAfterLast(":").toIntOrNull() ?: 2408
                    val geo = GeoIpService.lookupServer(host)

                    results.add(
                        ServerEntity(
                            name = "Cloudflare WARP #${i + 1} (:$port)",
                            protocol = ProtocolType.WIREGUARD,
                            trustTier = TrustTier.TRUSTED_FREE,
                            host = host,
                            resolvedIp = geo?.resolvedIp ?: host,
                            port = port,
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
                            verified = true,
                            lastVerifiedAt = now
                        )
                    )
                }
            } else {
                // Fallback if UDP endpoints are temporarily blocked on current network
                val geo = GeoIpService.lookupServer(defaultHost)
                results.add(
                    ServerEntity(
                        name = "Cloudflare WARP (Free)",
                        protocol = ProtocolType.WIREGUARD,
                        trustTier = TrustTier.TRUSTED_FREE,
                        host = defaultHost,
                        resolvedIp = geo?.resolvedIp ?: defaultHost,
                        port = defaultPort,
                        wgPrivateKey = privateKey,
                        wgPeerPublicKey = peerPublicKey,
                        wgClientIpv4 = clientIPv4,
                        wgClientIpv6 = clientIPv6,
                        countryName = geo?.countryName ?: "Cloudflare Anycast",
                        countryCode = geo?.countryCode ?: "",
                        city = geo?.city ?: "",
                        isp = geo?.isp?.takeIf { it != "Unknown ISP" } ?: "Cloudflare, Inc.",
                        asn = geo?.asn?.ifBlank { "AS13335" } ?: "AS13335",
                        latencyMs = -1,
                        verified = false,
                        lastVerifiedAt = now
                    )
                )
            }
            results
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
    fun parseSubscriptionPayload(rawBody: String, maxCandidates: Int = 80): List<ParsedOutlineKey> {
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
        return allValid.shuffled().take(maxCandidates)
    }

    /**
     * Fetches enabled subscriptions, tests candidates concurrently with REAL HTTP 204
     * probes in Go (24 workers), filters by maxLatencyMs (if > 0), and saves ONLY
     * verified usable servers to the database.
     */
    suspend fun syncAndVerifySubscriptions(
        db: OutlineDatabase,
        maxCandidatesPerSource: Int = 80,
        maxUsablePerSource: Int = 25,
        maxLatencyMs: Int = 0
    ): SubscriptionSyncResult = withContext(Dispatchers.IO) {
        ensureDefaultSubscriptions(db.subscriptionDao())
        val enabledSubs = db.subscriptionDao().getEnabledOnce()
        var totalFetched = 0
        var totalUsable = 0
        val probeTimeoutMs = if (maxLatencyMs in 300..4500) maxLatencyMs.toLong() else 4500L

        for (sub in enabledSubs) {
            val body = fetchUrlText(sub.url) ?: continue
            val candidates = parseSubscriptionPayload(body, maxCandidates = maxCandidatesPerSource)
            totalFetched += candidates.size
            if (candidates.isEmpty()) {
                db.subscriptionDao().updateSyncStats(sub.id, System.currentTimeMillis(), 0, 0)
                continue
            }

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

            val verifiedJson = Outlineengine.verifyOutlineBatchJSON(jsonArr.toString(), probeTimeoutMs, 24L)
            val verifiedArr = runCatching { JSONArray(verifiedJson) }.getOrDefault(JSONArray())

            db.serverDao().deleteCommunityBySource(sub.url)

            val now = System.currentTimeMillis()
            var keptForSource = 0

            for (i in 0 until verifiedArr.length()) {
                if (keptForSource >= maxUsablePerSource) break
                val item = verifiedArr.getJSONObject(i)
                val idx = item.getString("id").toIntOrNull() ?: continue
                val latencyMs = item.getInt("latencyMs")
                if (maxLatencyMs > 0 && latencyMs > maxLatencyMs) continue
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
            .header("User-Agent", "PrismTunnel/1.1")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string()
        }
    }.getOrNull()
}
