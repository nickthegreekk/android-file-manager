package com.nikosm.filemanager.transfer
import com.nikosm.filemanager.i18n.Tr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.nikosm.filemanager.MainActivity
import com.nikosm.filemanager.R
import com.nikosm.filemanager.data.CopyProgress
import com.nikosm.filemanager.data.FileCopier
import com.nikosm.filemanager.ui.formatBytes
import com.nikosm.filemanager.ui.formatSpeed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps a copy/move alive when the app is in the background: a foreground service mirroring
 * FileCopier's progress into a notification, with a Cancel action and a tap that opens the app.
 * While running the notification is ongoing with a progress bar; when the transfer ends it stays
 * as a plain summary and the service stops.
 */
class TransferService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            FileCopier.cancel()
            return START_NOT_STICKY
        }
        val current = FileCopier.state.value
        if (current == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this,
            NOTIF_ID,
            build(this, current),
            if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        watching?.cancel()
        watching = scope.launch {
                FileCopier.state.collect { state ->
                    if (state == null) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        return@collect
                    }
                    notify(this@TransferService, build(this@TransferService, state))
                    if (!state.running) {
                        // Done (or cancelled/failed): leave the summary as a normal notification.
                        stopForeground(STOP_FOREGROUND_DETACH)
                        stopSelf()
                    }
                }
            }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_CANCEL = "com.nikosm.filemanager.action.CANCEL_TRANSFER"
        private const val CHANNEL_ID = "transfers"
        const val NOTIF_ID = 4101

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, Tr.t("File transfers"), NotificationManager.IMPORTANCE_LOW).apply {
                        description = Tr.t("Progress of file copies and moves")
                        setShowBadge(false)
                    },
                )
            }
        }

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    context.applicationContext,
                    Intent(context.applicationContext, TransferService::class.java),
                )
            }
        }

        fun cancelNotification(context: Context) {
            runCatching { NotificationManagerCompat.from(context.applicationContext).cancel(NOTIF_ID) }
        }

        private fun notify(context: Context, notification: Notification) {
            if (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            NotificationManagerCompat.from(context).notify(NOTIF_ID, notification)
        }

        private fun build(context: Context, state: CopyProgress): Notification {
            val running = state.running
            val move = state.moved
            val pct = if (state.totalBytes > 0) ((state.doneBytes * 100) / state.totalBytes).toInt().coerceIn(0, 100) else 0
            val title = if (running) {
                "${if (move) "Moving" else "Copying"} ${state.currentName.ifEmpty { "…" }}"
            } else {
                state.finished ?: (if (move) Tr.t("Move finished") else Tr.t("Copy finished"))
            }
            val text = if (running) {
                val speed = formatSpeed(state.speedBytesPerSec).let { if (it.isEmpty()) "" else " · $it" }
                "${formatBytes(state.doneBytes)} / ${formatBytes(state.totalBytes)} (${pct}%)$speed"
            } else ""
            val open = PendingIntent.getActivity(
                context, 1,
                Intent(context, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP,
                ),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_transfer)
                .setContentTitle(title)
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setOngoing(running)
                .setAutoCancel(!running)
                .setContentIntent(open)
            if (running) {
                builder.setProgress(100, pct, state.totalBytes <= 0)
                builder.addAction(
                    R.drawable.ic_transfer,
                    Tr.t("Cancel"),
                    PendingIntent.getService(
                        context, 2,
                        Intent(context, TransferService::class.java).setAction(ACTION_CANCEL),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
            }
            return builder.build()
        }
    }
}
