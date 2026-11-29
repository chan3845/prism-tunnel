package com.outlinevpn.client.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class VpnPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("outline_vpn_prefs", Context.MODE_PRIVATE)

    private val _splitMode = MutableStateFlow(
        SplitTunnelMode.fromCode(prefs.getInt(KEY_SPLIT_MODE, SplitTunnelMode.ALL_APPS.code))
    )
    val splitMode: StateFlow<SplitTunnelMode> = _splitMode.asStateFlow()

    private val _splitPackages = MutableStateFlow(
        prefs.getStringSet(KEY_SPLIT_PACKAGES, emptySet())?.toSet() ?: emptySet()
    )
    val splitPackages: StateFlow<Set<String>> = _splitPackages.asStateFlow()

    private val _adBlockEnabled = MutableStateFlow(prefs.getBoolean(KEY_ADBLOCK_ENABLED, true))
    val adBlockEnabled: StateFlow<Boolean> = _adBlockEnabled.asStateFlow()

    private val _customBlockedDomains = MutableStateFlow(
        prefs.getStringSet(KEY_CUSTOM_ADBLOCK_DOMAINS, emptySet())?.toSet() ?: emptySet()
    )
    val customBlockedDomains: StateFlow<Set<String>> = _customBlockedDomains.asStateFlow()

    private val _totalBlockedAds = MutableStateFlow(prefs.getLong(KEY_TOTAL_BLOCKED_ADS, 0L))
    val totalBlockedAds: StateFlow<Long> = _totalBlockedAds.asStateFlow()

    private val _selectedServerId = MutableStateFlow(prefs.getLong(KEY_SELECTED_SERVER_ID, -1L))
    val selectedServerId: StateFlow<Long> = _selectedServerId.asStateFlow()

    fun setSplitMode(mode: SplitTunnelMode) {
        prefs.edit().putInt(KEY_SPLIT_MODE, mode.code).apply()
        _splitMode.value = mode
    }

    fun toggleSplitPackage(packageName: String) {
        val updated = _splitPackages.value.toMutableSet()
        if (!updated.add(packageName)) {
            updated.remove(packageName)
        }
        prefs.edit().putStringSet(KEY_SPLIT_PACKAGES, updated).apply()
        _splitPackages.value = updated
    }

    fun setAdBlockEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ADBLOCK_ENABLED, enabled).apply()
        _adBlockEnabled.value = enabled
    }

    fun addCustomBlockedDomain(domain: String) {
        val clean = domain.trim().lowercase().removePrefix("http://").removePrefix("https://")
            .substringBefore("/").trimEnd('.')
        if (clean.isBlank() || !clean.contains(".")) return
        val updated = _customBlockedDomains.value + clean
        prefs.edit().putStringSet(KEY_CUSTOM_ADBLOCK_DOMAINS, updated).apply()
        _customBlockedDomains.value = updated
    }

    fun removeCustomBlockedDomain(domain: String) {
        val updated = _customBlockedDomains.value - domain
        prefs.edit().putStringSet(KEY_CUSTOM_ADBLOCK_DOMAINS, updated).apply()
        _customBlockedDomains.value = updated
    }

    fun addBlockedAdsDelta(delta: Long) {
        if (delta <= 0) return
        val next = _totalBlockedAds.value + delta
        prefs.edit().putLong(KEY_TOTAL_BLOCKED_ADS, next).apply()
        _totalBlockedAds.value = next
    }

    fun setSelectedServerId(id: Long) {
        prefs.edit().putLong(KEY_SELECTED_SERVER_ID, id).apply()
        _selectedServerId.value = id
    }

    companion object {
        private const val KEY_SPLIT_MODE = "split_mode"
        private const val KEY_SPLIT_PACKAGES = "split_packages"
        private const val KEY_ADBLOCK_ENABLED = "adblock_enabled"
        private const val KEY_CUSTOM_ADBLOCK_DOMAINS = "custom_adblock_domains"
        private const val KEY_TOTAL_BLOCKED_ADS = "total_blocked_ads"
        private const val KEY_SELECTED_SERVER_ID = "selected_server_id"
    }
}

