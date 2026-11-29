package com.outlinevpn.client

import com.outlinevpn.client.data.FreeServerRepository
import com.outlinevpn.client.data.OutlineKeyParser
import com.outlinevpn.client.data.WireGuardConfigParser
import com.outlinevpn.client.data.countryCodeToFlag
import com.outlinevpn.client.data.formatBytes
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class OutlineKeyParserTest {

    @Test
    fun parsesSip002OutlineKeyWithPrefixAndName() {
        val userInfo = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("chacha20-ietf-poly1305:mySecretPass".toByteArray(StandardCharsets.UTF_8))
        val key = "ss://$userInfo@203.0.113.10:8388/?outline=1&prefix=POST%20#Singapore%20Fast"

        val parsed = OutlineKeyParser.parseSsUrl(key)
        assertEquals("Singapore Fast", parsed.name)
        assertEquals("203.0.113.10", parsed.host)
        assertEquals(8388, parsed.port)
        assertEquals("chacha20-ietf-poly1305", parsed.cipher)
        assertEquals("mySecretPass", parsed.password)
        assertEquals("POST ", parsed.prefix)
    }

    @Test
    fun parsesLegacyBase64ShadowsocksKey() {
        val raw = "aes-256-gcm:secret123@198.51.100.42:443"
        val encoded = Base64.getEncoder().encodeToString(raw.toByteArray(StandardCharsets.UTF_8))
        val parsed = OutlineKeyParser.parseSsUrl("ss://$encoded#Tokyo")

        assertEquals("Tokyo", parsed.name)
        assertEquals("198.51.100.42", parsed.host)
        assertEquals(443, parsed.port)
        assertEquals("aes-256-gcm", parsed.cipher)
        assertEquals("secret123", parsed.password)
    }

    @Test
    fun parsesIpv6OutlineKey() {
        val userInfo = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("aes-128-gcm:pass123".toByteArray(StandardCharsets.UTF_8))
        val parsed = OutlineKeyParser.parseSsUrl("ss://$userInfo@[2001:db8::1]:9443/?outline=1#IPv6Node")

        assertEquals("2001:db8::1", parsed.host)
        assertEquals(9443, parsed.port)
        assertEquals("IPv6Node", parsed.name)
    }

    @Test
    fun formatsFlagsAndBytes() {
        assertEquals("🇸🇬", countryCodeToFlag("SG"))
        assertEquals("🌐", countryCodeToFlag(""))
        assertEquals("0 B", formatBytes(0))
        assertEquals("1.00 KB", formatBytes(1024))
        assertEquals("1.50 MB", formatBytes(1572864))
    }

    @Test
    fun parsesBase64AndPlainSubscriptionPayloadsWithCipherFilter() {
        val good1 = "ss://" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString("chacha20-ietf-poly1305:pass1".toByteArray(StandardCharsets.UTF_8)) +
            "@198.51.100.1:443#Good1"
        val dup1 = "ss://" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString("chacha20-ietf-poly1305:pass1".toByteArray(StandardCharsets.UTF_8)) +
            "@198.51.100.1:443#Dup1"
        val unsupported = "ss://" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString("rc4-md5:legacy".toByteArray(StandardCharsets.UTF_8)) +
            "@198.51.100.2:8388#Unsupported"
        val raw = listOf(good1, dup1, unsupported, "vless://ignored").joinToString("\n")
        val b64 = Base64.getEncoder().encodeToString(raw.toByteArray(StandardCharsets.UTF_8))

        val parsed = FreeServerRepository.parseSubscriptionPayload(b64)
        assertEquals(1, parsed.size)
        assertEquals("198.51.100.1", parsed[0].host)
        assertEquals("Good1", parsed[0].name)
    }

    @Test
    fun parsesProtonWireGuardConf() {
        val conf = """
            # ProtonVPN NL-FREE#1
            [Interface]
            PrivateKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
            Address = 10.2.0.2/32, fd00::2/128
            DNS = 10.2.0.1

            [Peer]
            PublicKey = BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=
            AllowedIPs = 0.0.0.0/0
            Endpoint = 185.159.157.1:51820
        """.trimIndent()

        val parsed = WireGuardConfigParser.parse(conf).getOrThrow()
        assertEquals("ProtonVPN NL-FREE#1", parsed.name)
        assertEquals("185.159.157.1", parsed.host)
        assertEquals(51820, parsed.port)
        assertEquals("10.2.0.2", parsed.clientIpv4)
        assertEquals("fd00::2", parsed.clientIpv6)
    }
}

