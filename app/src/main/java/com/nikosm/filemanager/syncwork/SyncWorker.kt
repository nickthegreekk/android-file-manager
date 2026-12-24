package com.nikosm.filemanager.syncwork

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.SqliteSyncIndex
import com.nikosm.filemanager.data.SyncGate
import com.nikosm.filemanager.data.SyncNotify
import com.nikosm.filemanager.data.SyncStatus
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.sync.SyncExecutor
import com.nikosm.filemanager.sync.SyncPair
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One scheduled run of one pair: the same SyncExecutor + SqliteSyncIndex the "Sync now" button
 * uses. WorkManager enforces the Wi-Fi-only constraint and the interval; a failure asks for a
 * retry with WorkManager's backoff instead of giving up silently.
 */
class SyncWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val pairId = inputData.getString(KEY_PAIR_ID) ?: return Result.failure()
        val store = AppStore(applicationContext)
        val pair = store.pair(pairId) ?: return Result.success()
        val storage = store.storage(pair.storageId) ?: return Result.success()

        var remote: Fs? = null
        val index = SqliteSyncIndex(applicationContext, pair.id)
        return try {
            remote = FsFactory.open(applicationContext, storage, store.storagePassword(storage.id))
            val local = FsFactory.localFolder(applicationContext, pair.localFolder)
            val report = SyncGate.withPair(pair.id) {
                SyncExecutor().run(
                    SyncPair(
                        id = pair.id,
                        local = local,
                        localRoot = FsPath.Root,
                        remote = remote,
                        remoteRoot = FsPath.of(pair.remotePath),
                        mode = pair.mode,
                        propagateDeletes = pair.propagateDeletes,
                        conflictPolicy = pair.conflictPolicy,
                    ),
                    index,
                )
            }
            // Paths the ASK policy left alone are remembered so the pair screen can offer the choice.
            // An aborted run says nothing about conflicts, so it must not wipe the pending list.
            if (report.aborted == null) {
                store.replaceConflicts(pair.id, report.unresolvedInfo)
                SyncNotify.notify(applicationContext, pair.id, pair.name, report.unresolved.size)
            }
            val summary = "Scheduled run ${stamp()}: " +
                if (report.isComplete) {
                    "ok — ${report.transferredFiles} file(s), ${report.transferredBytes} bytes" +
                        (if (report.conflicts.isNotEmpty()) ", ${report.conflicts.size} conflict(s)" else "") +
                        (if (report.unresolved.isNotEmpty()) ", ${report.unresolved.size} waiting for you" else "")
                } else {
                    "incomplete — ${report.failures.size} failure(s)" + (report.aborted?.let { " ($it)" } ?: "")
                }
            SyncStatus.write(applicationContext, pair.id, summary)
            Log.i(TAG, "$pairId: $summary")
            if (report.isComplete) Result.success() else Result.retry()
        } catch (e: Exception) {
            val summary = "Scheduled run ${stamp()}: failed — ${e.message ?: e::class.simpleName}"
            SyncStatus.write(applicationContext, pair.id, summary)
            Log.w(TAG, "$pairId: $summary")
            Result.retry()
        } finally {
            runCatching { index.close() }
            FsFactory.close(remote)
        }
    }

    private fun stamp(): String = SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date())

    companion object {
        const val TAG = "SyncWorker"
        const val KEY_PAIR_ID = "pairId"
    }
}
