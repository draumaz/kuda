package xyz.draumaz.kuda.tracking

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import xyz.draumaz.kuda.KudaApp
import xyz.draumaz.kuda.data.KudaApiClient
import java.util.concurrent.TimeUnit

class SyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? KudaApp ?: return Result.failure()
        return try {
            val settings = app.settingsStore.current()
            if (settings.serverUrl.isBlank() || settings.authToken.isBlank()) {
                app.tracker.recordSyncResult(false, "Server not configured")
                return Result.success()
            }
            val api = KudaApiClient(settings.serverUrl, settings.authToken)
            val deviceId = app.settingsStore.getOrCreateDeviceId()
            val battery = readBattery(applicationContext)
            var totalSent = 0

            while (true) {
                val batch = app.localDb.readBatch(500)
                if (batch.isEmpty()) break
                val res = api.pushPoints(deviceId, settings.deviceName, battery, batch)
                if (res.isFailure) {
                    val msg = res.exceptionOrNull()?.message ?: "Upload failed"
                    app.tracker.recordSyncResult(false, "Error: $msg")
                    return Result.retry()
                }
                app.localDb.deleteByIds(batch.map { it.id })
                totalSent += batch.size
                if (batch.size < 500) break
            }

            val status = if (totalSent > 0) "Synced $totalSent points" else "Up to date"
            app.tracker.recordSyncResult(true, status)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            app.tracker.recordSyncResult(false, "Error: ${e.message ?: "unknown"}")
            Result.retry()
        }
    }

    private fun readBattery(context: Context): Int? {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return if (level >= 0 && scale > 0) (level * 100) / scale else null
    }

    companion object {
        private const val PERIODIC_NAME = "kuda_sync_periodic"
        private const val IMMEDIATE_NAME = "kuda_sync_now"

        private fun constraints(wifiOnly: Boolean) = Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()

        fun enqueueNow(context: Context, wifiOnly: Boolean = false) =
            scheduleUpload(context, wifiOnly, immediate = true)

        fun scheduleUpload(context: Context, wifiOnly: Boolean, immediate: Boolean) {
            // Keep the first deadline even if more fixes arrive before it.
            val req = OneTimeWorkRequestBuilder<SyncWorker>()
                .setInitialDelay(if (immediate) 0L else 2L, TimeUnit.MINUTES)
                .setConstraints(constraints(wifiOnly))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_NAME,
                if (immediate) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                req,
            )
        }

        fun ensurePeriodicScheduled(context: Context, wifiOnly: Boolean = false) {
            val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints(wifiOnly))
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                req,
            )
        }

        fun cancelPeriodic(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_NAME)
        }
    }
}
