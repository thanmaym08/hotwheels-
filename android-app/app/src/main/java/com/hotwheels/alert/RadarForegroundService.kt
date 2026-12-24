package com.hotwheels.alert

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class RadarForegroundService : Service() {

    companion object {
        const val ACTION_SCAN_DONE = "com.hotwheels.alert.ACTION_SCAN_DONE"
        private const val SERVICE_CHANNEL_ID = "hotwheels_radar_service"
        private const val NOTIFICATION_ID = 2001

        fun start(context: Context) {
            val intent = Intent(context, RadarForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RadarForegroundService::class.java))
        }
    }

    private var scheduler: ScheduledExecutorService? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val store = ConfigStore(applicationContext)
        val cfg = store.loadConfig()
        val intervalMinutes = cfg.intervalMinutes.coerceAtLeast(1L)

        ensureChannel()
        val notification = buildStatusNotification("Scanning every ${intervalMinutes}m at ${cfg.addressName}")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        scheduler?.shutdownNow()
        scheduler = Executors.newSingleThreadScheduledExecutor().apply {
            scheduleWithFixedDelay(
                { runTick() },
                0L,
                intervalMinutes,
                TimeUnit.MINUTES,
            )
        }

        return START_STICKY
    }

    private fun runTick() {
        val store = ConfigStore(applicationContext)
        val cfg = store.loadConfig()
        val timestamp = SimpleDateFormat("hh:mm:ss a", Locale.getDefault()).format(Date())

        if (cfg.activeHoursEnabled && !isWithinActiveHours(cfg.startHour, cfg.endHour)) {
            val msg = "[$timestamp] Paused (outside active hours ${cfg.startHour}:00–${cfg.endHour}:00)"
            store.saveLastStatus(msg)
            updateNotification(msg)
            sendBroadcast(Intent(ACTION_SCAN_DONE))
            return
        }

        try {
            val summary = MultiStoreChecker.runCheck(applicationContext, store)
            val full = "[$timestamp] $summary"
            store.saveLastStatus(full)
            updateNotification("Every ${cfg.intervalMinutes}m • $summary")
        } catch (e: Exception) {
            val err = "[$timestamp] Error: ${e.message ?: "Scan failed"}"
            store.saveLastStatus(err)
            updateNotification(err)
        }
        sendBroadcast(Intent(ACTION_SCAN_DONE))
    }

    private fun isWithinActiveHours(startHour: Int, endHour: Int): Boolean {
        val currentHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return if (startHour <= endHour) {
            currentHour in startHour..endHour
        } else {
            currentHour >= startHour || currentHour <= endHour
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                SERVICE_CHANNEL_ID,
                "Live Race Timer Service",
                NotificationManager.IMPORTANCE_LOW,
            )
            manager.createNotificationChannel(channel)
        }
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildStatusNotification(text))
    }

    private fun buildStatusNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, SERVICE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_car_placeholder)
            .setContentTitle("Hot Wheels Live Radar Active")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pending)
            .build()
    }

    override fun onDestroy() {
        scheduler?.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
