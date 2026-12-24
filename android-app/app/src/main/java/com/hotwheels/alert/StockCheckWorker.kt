package com.hotwheels.alert

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class StockCheckWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : Worker(appContext, workerParams) {

    override fun doWork(): Result {
        val store = ConfigStore(applicationContext)
        val cfg = store.loadConfig()
        val force = inputData.getBoolean("force", false)
        val timestamp = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())

        if (!force && cfg.activeHoursEnabled && !isWithinActiveHours(cfg.startHour, cfg.endHour)) {
            store.saveLastStatus("[$timestamp] Skipped (outside active hours ${cfg.startHour}:00–${cfg.endHour}:00).")
            return Result.success()
        }

        return try {
            val summary = MultiStoreChecker.runCheck(applicationContext, store)
            store.saveLastStatus("[$timestamp] $summary")
            Result.success()
        } catch (e: Exception) {
            store.saveLastStatus("[$timestamp] Error: ${e.message ?: "Unknown error"}")
            Result.success()
        }
    }

    private fun isWithinActiveHours(startHour: Int, endHour: Int): Boolean {
        val currentHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return if (startHour <= endHour) {
            currentHour in startHour..endHour
        } else {
            currentHour >= startHour || currentHour <= endHour
        }
    }
}
