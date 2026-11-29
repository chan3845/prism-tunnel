package com.outlinevpn.client.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class ServerSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            val db = OutlineDatabase.getInstance(applicationContext)
            val prefs = VpnPreferences(applicationContext)
            FreeServerRepository.syncAndVerifySubscriptions(
                db = db,
                maxLatencyMs = prefs.maxLatencyMs.value
            )
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}

object ServerSyncScheduler {
    private const val WORK_NAME = "prismtunnel_auto_server_sync"

    fun applySchedule(context: Context, enabled: Boolean, intervalMinutes: Int) {
        val wm = WorkManager.getInstance(context.applicationContext)
        if (!enabled) {
            wm.cancelUniqueWork(WORK_NAME)
            return
        }
        val safeMinutes = intervalMinutes.coerceIn(15, 1440).toLong()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = PeriodicWorkRequestBuilder<ServerSyncWorker>(safeMinutes, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()

        wm.enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }
}

