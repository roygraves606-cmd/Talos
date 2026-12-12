package com.example.service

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
import com.example.LocalMindApplication
import com.example.MainActivity
import com.example.R
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground service keeping long-running local inference and autonomous agent workflows
 * resilient under Android background execution limits, with user-visible status & stop action.
 */
class LocalInferenceService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val action = intent?.action

        if (action == ACTION_STOP) {
            isForegroundActive.set(false)
            pendingStop.set(false)
            val fromNotification = intent.getBooleanExtra(EXTRA_CANCEL_WORK, false)
            if (fromNotification) {
                val app = application as? LocalMindApplication
                app?.inferenceEngine?.stopGeneration()
                app?.agentOrchestrator?.cancelCurrentTask()
            }
            // If startForegroundService triggered us before stop, enter foreground briefly
            // inside runCatching so Android never throws ForegroundServiceDidNotStartInTimeException.
            if (!hasCalledStartForeground.get()) {
                val fallback = buildNotification("LocalMind AI", "Finishing task...")
                enterForegroundSafely(fallback)
            }
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            hasCalledStartForeground.set(false)
            stopSelf()
            return START_NOT_STICKY
        }

        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "LocalMind AI Running"
        val detail = intent?.getStringExtra(EXTRA_DETAIL) ?: "Executing local on-device AI task"
        val notification = buildNotification(title, detail)

        val entered = enterForegroundSafely(notification)
        if (!entered) {
            isForegroundActive.set(false)
            hasCalledStartForeground.set(false)
            stopSelf()
            return START_NOT_STICKY
        }

        hasCalledStartForeground.set(true)
        isForegroundActive.set(true)

        if (pendingStop.getAndSet(false)) {
            isForegroundActive.set(false)
            hasCalledStartForeground.set(false)
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isForegroundActive.set(false)
        hasCalledStartForeground.set(false)
        super.onDestroy()
    }

    private fun enterForegroundSafely(notification: android.app.Notification): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, notification)
            }
            true
        }.getOrDefault(false)
    }

    private fun buildNotification(title: String, detail: String) =
        buildStaticNotification(this, title, detail)

    private fun ensureChannel() {
        ensureStaticChannel(this)
    }

    companion object {
        const val CHANNEL_ID = "localmind_inference"
        const val NOTIF_ID = 4101
        const val ACTION_START = "com.example.action.START_LOCAL_INFERENCE"
        const val ACTION_STOP = "com.example.action.STOP_LOCAL_INFERENCE"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_DETAIL = "extra_detail"
        const val EXTRA_CANCEL_WORK = "extra_cancel_work"

        private val isForegroundActive = AtomicBoolean(false)
        private val hasCalledStartForeground = AtomicBoolean(false)
        private val pendingStartRequested = AtomicBoolean(false)
        private val pendingStop = AtomicBoolean(false)

        fun start(context: Context, title: String, detail: String) {
            pendingStop.set(false)
            if (isForegroundActive.get()) {
                updateProgress(context, title, detail)
                return
            }
            pendingStartRequested.set(true)
            val intent = Intent(context, LocalInferenceService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_DETAIL, detail)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure {
                pendingStartRequested.set(false)
            }
        }

        fun updateProgress(context: Context, title: String, detail: String) {
            if (!isForegroundActive.get()) return
            runCatching {
                ensureStaticChannel(context)
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.notify(NOTIF_ID, buildStaticNotification(context, title, detail))
            }
        }

        fun stop(context: Context) {
            if (isForegroundActive.get()) {
                pendingStartRequested.set(false)
                val intent = Intent(context, LocalInferenceService::class.java).apply {
                    action = ACTION_STOP
                    putExtra(EXTRA_CANCEL_WORK, false)
                }
                runCatching { context.startService(intent) }
            } else if (pendingStartRequested.getAndSet(false)) {
                // Start was just dispatched and onStartCommand has not completed yet:
                // let onStartCommand satisfy startForeground() first and then immediately stop itself.
                pendingStop.set(true)
            }
        }

        private fun ensureStaticChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(
                            CHANNEL_ID,
                            context.getString(R.string.notification_channel_inference),
                            NotificationManager.IMPORTANCE_LOW
                        )
                    )
                }
            }
        }

        private fun buildStaticNotification(context: Context, title: String, detail: String) =
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_manage)
                .setContentTitle(title)
                .setContentText(detail)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(
                    PendingIntent.getActivity(
                        context,
                        0,
                        Intent(context, MainActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                )
                .addAction(
                    android.R.drawable.ic_media_pause,
                    "Stop",
                    PendingIntent.getService(
                        context,
                        1,
                        Intent(context, LocalInferenceService::class.java).apply {
                            action = ACTION_STOP
                            putExtra(EXTRA_CANCEL_WORK, true)
                        },
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                )
                .build()
    }
}
