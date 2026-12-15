package com.mcai.local.service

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
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.mcai.local.MainActivity
import com.mcai.local.R
import com.mcai.local.nativebridge.LlamaBridge

class InferenceForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_INFERENCE -> {
                LlamaBridge.nativeStopGeneration()
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_FINISH -> {
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_UPDATE -> {
                val modelName = intent.getStringExtra(EXTRA_MODEL_NAME) ?: "Local GGUF"
                val tokens = intent.getIntExtra(EXTRA_TOKENS, 0)
                val tokPerSec = intent.getDoubleExtra(EXTRA_TOK_PER_SEC, 0.0)
                val notification = buildNotification(
                    modelName = modelName,
                    statusText = "$tokens tokens · %.1f tok/s".format(tokPerSec)
                )
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(NOTIFICATION_ID, notification)
                return START_NOT_STICKY
            }

            else -> {
                val modelName = intent?.getStringExtra(EXTRA_MODEL_NAME) ?: "Local GGUF"
                acquireWakeLock()
                val notification = buildNotification(
                    modelName = modelName,
                    statusText = "Running local inference on device..."
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
                return START_NOT_STICKY
            }
        }
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "MCAI::InferenceWakeLock"
        ).apply {
            acquire(30 * 60 * 1000L) // 30-minute safety cap
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        wakeLock = null
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_desc)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(modelName: String, statusText: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, InferenceForegroundService::class.java).apply {
            action = ACTION_STOP_INFERENCE
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("MC AI · $modelName")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopPending)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "mcai_inference_channel"
        private const val NOTIFICATION_ID = 4041

        const val ACTION_START = "com.mcai.local.action.START_INFERENCE"
        const val ACTION_UPDATE = "com.mcai.local.action.UPDATE_INFERENCE"
        const val ACTION_FINISH = "com.mcai.local.action.FINISH_INFERENCE"
        const val ACTION_STOP_INFERENCE = "com.mcai.local.action.STOP_INFERENCE"

        const val EXTRA_MODEL_NAME = "model_name"
        const val EXTRA_TOKENS = "tokens"
        const val EXTRA_TOK_PER_SEC = "tok_per_sec"

        fun start(context: Context, modelName: String) {
            val intent = Intent(context, InferenceForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_MODEL_NAME, modelName)
            }
            context.startForegroundService(intent)
        }

        fun update(context: Context, modelName: String, tokens: Int, tokPerSec: Double) {
            val intent = Intent(context, InferenceForegroundService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_MODEL_NAME, modelName)
                putExtra(EXTRA_TOKENS, tokens)
                putExtra(EXTRA_TOK_PER_SEC, tokPerSec)
            }
            context.startService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, InferenceForegroundService::class.java).apply {
                action = ACTION_FINISH
            }
            context.startService(intent)
        }
    }
}
