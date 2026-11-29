package com.outlinevpn.client.data

data class ParsedWireGuardConfig(
    val name: String,
    val privateKey: String,
    val peerPublicKey: String,
    val host: String,
    val port: Int,
    val clientIpv4: String,
    val clientIpv6: String
)

/**
 * Parses standard WireGuard .conf files (Proton VPN Free, Mullvad, IVPN, WARP, self-hosted).
 */
object WireGuardConfigParser {
    fun parse(rawConf: String, fallbackName: String = ""): Result<ParsedWireGuardConfig> = runCatching {
        var section = ""
        var privateKey = ""
        var peerPublicKey = ""
        var endpoint = ""
        var clientIpv4 = ""
        var clientIpv6 = ""
        var commentName = ""

        for (rawLine in rawConf.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                // Capture helpful comment headers like "# ProtonVPN NL-FREE#1"
                if (commentName.isBlank()) {
                    val c = line.removePrefix("#").trim()
                    if (c.length in 3..48 && !c.startsWith("Key", ignoreCase = true)) {
                        commentName = c
                    }
                }
                continue
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length - 1).trim().lowercase()
                continue
            }
            val eqIdx = line.indexOf('=')
            if (eqIdx <= 0) continue
            val key = line.substring(0, eqIdx).trim().lowercase()
            val value = line.substring(eqIdx + 1).substringBefore("#").trim()

            when (section) {
                "interface" -> when (key) {
                    "privatekey" -> privateKey = value
                    "address" -> {
                        value.split(",").map { it.trim() }.forEach { addr ->
                            val ipOnly = addr.substringBefore("/").trim()
                            if (ipOnly.contains(":")) {
                                if (clientIpv6.isBlank()) clientIpv6 = ipOnly
                            } else if (ipOnly.contains(".")) {
                                if (clientIpv4.isBlank()) clientIpv4 = ipOnly
                            }
                        }
                    }
                }
                "peer" -> when (key) {
                    "publickey" -> peerPublicKey = value
                    "endpoint" -> endpoint = value
                }
            }
        }

        require(privateKey.isNotBlank()) { "Missing [Interface] PrivateKey in WireGuard config" }
        require(peerPublicKey.isNotBlank()) { "Missing [Peer] PublicKey in WireGuard config" }
        require(endpoint.isNotBlank()) { "Missing [Peer] Endpoint in WireGuard config" }

        val (host, port) = splitEndpoint(endpoint)
        require(host.isNotBlank()) { "Invalid Endpoint host" }
        require(port in 1..65535) { "Invalid Endpoint port: $port" }

        val finalName = fallbackName.trim()
            .ifBlank { commentName }
            .ifBlank { "WG · $host:$port" }

        ParsedWireGuardConfig(
            name = finalName,
            privateKey = privateKey,
            peerPublicKey = peerPublicKey,
            host = host,
            port = port,
            clientIpv4 = clientIpv4.ifBlank { "10.2.0.2" },
            clientIpv6 = clientIpv6
        )
    }

    private fun splitEndpoint(endpoint: String): Pair<String, Int> {
        val clean = endpoint.trim()
        if (clean.startsWith("[")) {
            val close = clean.indexOf(']')
            require(close > 1) { "Invalid IPv6 Endpoint" }
            val host = clean.substring(1, close)
            val port = clean.substring(close + 1).removePrefix(":").toInt()
            return host to port
        }
        val colon = clean.lastIndexOf(':')
        require(colon > 0) { "Missing port in Endpoint ($clean)" }
        return clean.substring(0, colon) to clean.substring(colon + 1).toInt()
    }
}

