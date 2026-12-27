package com.musehub.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import org.json.JSONObject

class MuseForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "muse_hub_service"
        const val NOTIF_ID = 1001
        const val ACTION_TOGGLE_PAUSE = "com.musehub.app.ACTION_TOGGLE_PAUSE"
        const val ACTION_STOP = "com.musehub.app.ACTION_STOP"

        fun start(context: Context) {
            val intent = Intent(context, MuseForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MuseForegroundService::class.java))
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var running = false

    private val scanRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            val app = application as MuseHubApp
            app.accountManager.scanAllAwakeAutoAccounts()
            updateNotification()
            val interval = maxOf(1000L, app.store.getAutoApproveConfig().scanIntervalMs)
            handler.postDelayed(this, interval)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as MuseHubApp
        when (intent?.action) {
            ACTION_TOGGLE_PAUSE -> {
                val cur = app.store.getAutoApproveConfig().globalPaused
                app.store.updateAutoApproveConfig(JSONObject().put("globalPaused", !cur))
                app.accountManager.pushConfigToAll()
                app.approvalEngine.reevaluateAll()
                app.notifyUiSync()
            }
            ACTION_STOP -> {
                running = false
                handler.removeCallbacks(scanRunnable)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val notif = buildNotification()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else 0
        ServiceCompat.startForeground(this, NOTIF_ID, notif, fgsType)

        if (!running) {
            running = true
            // Ensure auto-approve accounts are awake
            app.store.getAccounts().filter { it.autoApprove }.forEach { acc ->
                app.accountManager.wakeAccount(acc.id)
            }
            handler.post(scanRunnable)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(scanRunnable)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_service),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_service_desc)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val app = application as MuseHubApp
        val cfg = app.store.getAutoApproveConfig()
        val autoCount = app.store.getAccounts().count { it.autoApprove }
        val pendingCount = app.approvalEngine.getPendingCards().count {
            it.status in listOf("manual", "blocked_safety", "blocked_filter", "failed")
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, MuseForegroundService::class.java).setAction(ACTION_TOGGLE_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, MuseForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val statusText = if (cfg.globalPaused) {
            "Auto-Approve Dijeda"
        } else {
            "Memantau $autoCount akun • $pendingCount menunggu"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_muse)
            .setContentTitle("Muse Auto Approve Postingan")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, if (cfg.globalPaused) "Lanjutkan" else "Jeda", toggleIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }
}
