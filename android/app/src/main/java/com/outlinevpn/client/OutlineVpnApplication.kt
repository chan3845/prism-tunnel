package com.outlinevpn.client

import android.app.Application
import com.outlinevpn.client.data.OutlineDatabase
import com.outlinevpn.client.data.ServerSyncScheduler
import com.outlinevpn.client.data.VpnPreferences

class OutlineVpnApplication : Application() {
    lateinit var database: OutlineDatabase
        private set
    lateinit var preferences: VpnPreferences
        private set

    override fun onCreate() {
        super.onCreate()
        database = OutlineDatabase.getInstance(this)
        preferences = VpnPreferences(this)
        if (preferences.autoSyncEnabled.value) {
            ServerSyncScheduler.applySchedule(
                context = this,
                enabled = true,
                intervalMinutes = preferences.autoSyncIntervalMinutes.value
            )
        }
    }
}

