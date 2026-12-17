package com.nikosm.filemanager.data
import com.nikosm.filemanager.i18n.Tr

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.nikosm.filemanager.MainActivity
import com.nikosm.filemanager.R

/**
 * "Sync needs your decision" notifications: posted when a scheduled run with the ASK policy leaves
 * conflicts waiting, cleared as soon as the pair has none left.
 */
object SyncNotify {
    private const val CHANNEL_ID = "sync_conflicts"
    private const val ID_BASE = 4300

    private fun idFor(pairId: String): Int = ID_BASE + (pairId.hashCode() and 0xFFFF)

    fun notify(context: Context, pairId: String, pairName: String, count: Int) {
        val app = context.applicationContext
        if (count <= 0) {
            clear(app, pairId)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = app.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, Tr.t("Sync conflicts"), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = Tr.t("Files waiting for your decision after a sync")
                    setShowBadge(true)
                },
            )
        }
        val open = PendingIntent.getActivity(
            app, 0,
            Intent(app, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP,
            ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = "$pairName: $count file${if (count == 1) "" else "s"} waiting — Keep local, Keep remote or Keep both"
        val n = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_transfer)
            .setContentTitle(Tr.t("Sync needs your decision"))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText("Open the pair on Home to decide what happens to the file${if (count == 1) "" else "s"}."))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(app).notify(idFor(pairId), n) }
    }

    fun clear(context: Context, pairId: String) {
        runCatching { NotificationManagerCompat.from(context.applicationContext).cancel(idFor(pairId)) }
    }
}
