package com.outlinevpn.client.data

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.TimeUnit

data class ParsedOutlineKey(
    val name: String,
    val host: String,
    val port: Int,
    val cipher: String,
    val password: String,
    val prefix: String = "",
    val rawKey: String
)

object OutlineKeyParser {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    val supportedCiphers = listOf(
        "chacha20-ietf-poly1305",
        "aes-256-gcm",
        "aes-128-gcm",
        "2022-blake3-aes-128-gcm",
        "2022-blake3-aes-256-gcm",
        "2022-blake3-chacha20-poly1305"
    )

    /**
     * Parses ss:// (SIP002 or legacy base64) or ssconf:// (dynamic Outline access key) URLs.
     */
    suspend fun parse(input: String): Result<ParsedOutlineKey> = runCatching {
        val trimmed = input.trim()
        require(trimmed.isNotEmpty()) { "Access key cannot be empty" }

        if (trimmed.startsWith("ssconf://", ignoreCase = true)) {
            return@runCatching fetchDynamicKey(trimmed)
        }
        parseSsUrl(trimmed)
    }

    /**
     * Synchronous parser for ss:// URLs (used in tests and live preview).
     */
    fun parseSsUrl(raw: String): ParsedOutlineKey {
        val trimmed = raw.trim()
        require(trimmed.startsWith("ss://", ignoreCase = true)) {
            "Key must start with ss:// or ssconf://"
        }

        val withoutScheme = trimmed.substring(5)
        val fragmentSplit = withoutScheme.split("#", limit = 2)
        val mainPart = fragmentSplit[0]
        val rawName = if (fragmentSplit.size == 2 && fragmentSplit[1].isNotBlank()) {
            URLDecoder.decode(fragmentSplit[1], StandardCharsets.UTF_8.name())
        } else {
            ""
        }

        val querySplit = mainPart.split("?", limit = 2)
        val authorityPart = querySplit[0].trimEnd('/')
        val queryPart = if (querySplit.size == 2) querySplit[1] else ""
        val prefix = extractPrefixParam(queryPart)

        val (cipher, password, host, port) = if (authorityPart.contains("@")) {
            // SIP002: ss://BASE64(method:password)@host:port/?outline=1#name
            val atIdx = authorityPart.lastIndexOf('@')
            val userInfoRaw = authorityPart.substring(0, atIdx)
            val hostPortRaw = authorityPart.substring(atIdx + 1)

            val decodedUserInfo = if (userInfoRaw.contains(":")) {
                userInfoRaw
            } else {
                decodeBase64Flexible(userInfoRaw)
            }
            val colonIdx = decodedUserInfo.indexOf(':')
            require(colonIdx > 0) { "Invalid Shadowsocks userinfo format" }
            val method = decodedUserInfo.substring(0, colonIdx)
            val pass = decodedUserInfo.substring(colonIdx + 1)
            val (h, p) = splitHostPort(hostPortRaw)
            Quad(method, pass, h, p)
        } else {
            // Legacy: ss://BASE64(method:password@host:port)#name
            val decoded = decodeBase64Flexible(authorityPart)
            val atIdx = decoded.lastIndexOf('@')
            require(atIdx > 0) { "Invalid legacy Shadowsocks key format" }
            val userInfo = decoded.substring(0, atIdx)
            val hostPort = decoded.substring(atIdx + 1)
            val colonIdx = userInfo.indexOf(':')
            require(colonIdx > 0) { "Invalid method:password in key" }
            val method = userInfo.substring(0, colonIdx)
            val pass = userInfo.substring(colonIdx + 1)
            val (h, p) = splitHostPort(hostPort)
            Quad(method, pass, h, p)
        }

        require(host.isNotBlank()) { "Server host cannot be empty" }
        require(port in 1..65535) { "Invalid server port: $port" }
        require(cipher.isNotBlank()) { "Cipher method cannot be empty" }
        require(password.isNotBlank()) { "Password cannot be empty" }

        val finalName = rawName.ifBlank { "$host:$port" }
        return ParsedOutlineKey(
            name = finalName,
            host = host,
            port = port,
            cipher = cipher,
            password = password,
            prefix = prefix,
            rawKey = trimmed
        )
    }

    private suspend fun fetchDynamicKey(ssconfUrl: String): ParsedOutlineKey = withContext(Dispatchers.IO) {
        val httpsUrl = "https://" + ssconfUrl.substring("ssconf://".length)
        val fragmentName = ssconfUrl.substringAfter("#", "")
            .takeIf { it.isNotBlank() }
            ?.let { URLDecoder.decode(it, StandardCharsets.UTF_8.name()) }

        val req = Request.Builder().url(httpsUrl.substringBefore("#")).get().build()
        httpClient.newCall(req).execute().use { resp ->
            require(resp.isSuccessful) { "Failed to fetch dynamic key (HTTP ${resp.code})" }
            val body = resp.body?.string()?.trim().orEmpty()
            if (body.startsWith("ss://", ignoreCase = true)) {
                val parsed = parseSsUrl(body)
                return@withContext parsed.copy(
                    name = fragmentName ?: parsed.name,
                    rawKey = ssconfUrl
                )
            }
            val json = JSONObject(body)
            val host = json.getString("server")
            val port = json.getInt("server_port")
            val password = json.getString("password")
            val method = json.getString("method")
            val prefix = json.optString("prefix", "")
            ParsedOutlineKey(
                name = fragmentName ?: "$host:$port",
                host = host,
                port = port,
                cipher = method,
                password = password,
                prefix = prefix,
                rawKey = ssconfUrl
            )
        }
    }

    private fun extractPrefixParam(query: String): String {
        if (query.isBlank()) return ""
        for (pair in query.split("&")) {
            val kv = pair.split("=", limit = 2)
            if (kv.size == 2 && kv[0].equals("prefix", ignoreCase = true)) {
                return URLDecoder.decode(kv[1], StandardCharsets.UTF_8.name())
            }
        }
        return ""
    }

    private fun splitHostPort(hostPort: String): Pair<String, Int> {
        val clean = hostPort.trimEnd('/')
        if (clean.startsWith("[")) {
            val closeBracket = clean.indexOf(']')
            require(closeBracket > 1) { "Invalid IPv6 host format" }
            val host = clean.substring(1, closeBracket)
            val portStr = clean.substring(closeBracket + 1).removePrefix(":")
            return host to portStr.toInt()
        }
        val colonIdx = clean.lastIndexOf(':')
        require(colonIdx > 0) { "Missing port in host:port ($clean)" }
        val host = clean.substring(0, colonIdx)
        val port = clean.substring(colonIdx + 1).toInt()
        return host to port
    }

    private fun decodeBase64Flexible(input: String): String {
        val cleaned = input.trim().replace('-', '+').replace('_', '/')
        val padded = when (cleaned.length % 4) {
            2 -> "$cleaned=="
            3 -> "$cleaned="
            else -> cleaned
        }
        val bytes = Base64.getDecoder().decode(padded)
        return String(bytes, StandardCharsets.UTF_8)
    }

    fun buildSsUrl(
        name: String,
        host: String,
        port: Int,
        cipher: String,
        password: String,
        prefix: String = ""
    ): String {
        val userInfo = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("$cipher:$password".toByteArray(StandardCharsets.UTF_8))
        val hostFmt = if (host.contains(":") && !host.startsWith("[")) "[$host]" else host
        val query = if (prefix.isNotBlank()) {
            "/?outline=1&prefix=${Uri.encode(prefix)}"
        } else {
            "/?outline=1"
        }
        val fragment = if (name.isNotBlank()) "#${Uri.encode(name)}" else ""
        return "ss://$userInfo@$hostFmt:$port$query$fragment"
    }

    private data class Quad(val a: String, val b: String, val c: String, val d: Int)
}

