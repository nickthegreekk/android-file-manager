package com.nikosm.filemanager.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.nikosm.filemanager.syncwork.SyncWorker
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Enqueues / cancels the periodic sync work for a pair. */
object SyncScheduler {

    private const val MIN_INTERVAL_MINUTES = 15

    fun workName(pairId: String): String = "sync-$pairId"

    fun schedule(context: Context, pair: PairConfig) {
        val minutes = pair.intervalMinutes.coerceAtLeast(MIN_INTERVAL_MINUTES).toLong()
        val network = if (Prefs.syncWifiOnly.value) NetworkType.UNMETERED else NetworkType.CONNECTED
        val request = PeriodicWorkRequestBuilder<SyncWorker>(minutes, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(network).build(),
            )
            .setInputData(workDataOf(SyncWorker.KEY_PAIR_ID to pair.id))
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            workName(pair.id),
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    fun cancel(context: Context, pairId: String) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(workName(pairId))
    }
}

/** Last run summary per pair, shown in the pair screen. */
object SyncStatus {
    private const val FILE = "sync_status"

    fun write(context: Context, pairId: String, text: String) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(pairId, text).apply()
    }

    fun read(context: Context, pairId: String): String? =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(pairId, null)
}

/**
 * One run per pair at a time: "Sync now" on the pair screen and a scheduled [SyncWorker] run take
 * the same lock, so the two never touch the same folders or the SQLite index concurrently.
 */
object SyncGate {
    private val locks = ConcurrentHashMap<String, Mutex>()

    suspend fun <T> withPair(pairId: String, block: suspend () -> T): T =
        locks.getOrPut(pairId) { Mutex() }.withLock { block() }
}
