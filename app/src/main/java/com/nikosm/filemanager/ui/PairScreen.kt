@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.FsSessions
import com.nikosm.filemanager.data.SqliteSyncIndex
import com.nikosm.filemanager.data.SyncScheduler
import com.nikosm.filemanager.data.SyncGate
import com.nikosm.filemanager.data.SyncStatus
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.sync.SyncAction
import com.nikosm.filemanager.sync.SyncExecutor
import com.nikosm.filemanager.sync.SyncListener
import com.nikosm.filemanager.sync.SyncPair
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val INTERVALS = listOf(15, 60, 360, 720, 1440)

/** Manual sync runs here (main thread for UI state), independent of any screen's lifetime. */
private val syncScope = kotlinx.coroutines.CoroutineScope(
    kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate,
)

private fun intervalLabel(minutes: Int): String = when {
    minutes < 60 -> "${minutes}m"
    minutes < 1440 -> "${minutes / 60}h"
    else -> "${minutes / 1440}d"
}

/** One sync pair: its settings, scheduling, a "Sync now" button, live progress and the last report. */
@Composable
fun PairScreen(pairId: String, onBack: () -> Unit, onEdit: () -> Unit = {}) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    var pair by remember(pairId) { mutableStateOf(store.pair(pairId)) }
    val storage = pair?.let { store.storage(it.storageId) }
    // Coming back from the editor: reload the pair so the screen shows what was saved.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) pair = store.pair(pairId)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<String?>(null) }
    var notes by remember { mutableStateOf(emptyList<String>()) }
    var report by remember { mutableStateOf<String?>(null) }
    var lastStatus by remember(pairId) { mutableStateOf(SyncStatus.read(context, pairId)) }

    fun saveAndReschedule(updated: com.nikosm.filemanager.data.PairConfig) {
        store.savePair(updated)
        if (updated.autoSync) SyncScheduler.schedule(context, updated) else SyncScheduler.cancel(context, updated.id)
        pair = updated
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(pair?.name ?: "Sync pair", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    if (pair != null) {
                        IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, "Edit sync pair") }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState()),
        ) {
            val current = pair
            if (current == null || storage == null) {
                Text("Pair or storage not found.")
                return@Column
            }
            Text("Local folder: ${current.localFolder}", style = MaterialTheme.typography.bodyMedium)
            Text("Server: ${storage.name} (${storage.url})", style = MaterialTheme.typography.bodyMedium)
            Text("Server folder: ${current.remotePath.ifEmpty { "/" }}", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Direction: ${current.mode.label()} · " +
                    if (current.propagateDeletes) "deletes propagate" else "deletes stay where they are",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = current.autoSync,
                    onCheckedChange = { checked -> saveAndReschedule(current.copy(autoSync = checked)) },
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Scheduled sync", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Runs automatically on Wi-Fi (unmetered network) at the interval below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (current.autoSync) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    INTERVALS.forEach { minutes ->
                        FilterChip(
                            selected = current.intervalMinutes == minutes,
                            onClick = { saveAndReschedule(current.copy(intervalMinutes = minutes)) },
                            label = { Text(intervalLabel(minutes)) },
                        )
                    }
                }
            }

            Button(
                enabled = !running,
                onClick = {
                    running = true
                    notes = emptyList()
                    report = null
                    progress = "Starting…"
                    // Runs on the app-wide sync scope, not the composition's: pressing Back must not
                    // cancel a sync in flight. SyncGate serialises this with scheduled SyncWorker runs,
                    // and the remote connection is a private one (not the browsing FsSessions entry).
                    syncScope.launch {
                        try {
                            val summary = withContext(Dispatchers.IO) {
                                val local = FsFactory.localFolder(context, current.localFolder)
                                var remote: com.nikosm.filemanager.fs.Fs? = null
                                val index = SqliteSyncIndex(context, current.id)
                                try {
                                    val remoteFs = FsFactory.open(context, storage, store.String(storage.id))
                                    remote = remoteFs
                                    val syncPair = SyncPair(
                                        id = current.id,
                                        local = local,
                                        localRoot = FsPath.Root,
                                        remote = remoteFs,
                                        remoteRoot = FsPath.of(current.remotePath),
                                        mode = current.mode,
                                        propagateDeletes = current.propagateDeletes,
                                    )
                                    var lastProgressAt = 0L
                                    val result = SyncGate.withPair(current.id) {
                                      SyncExecutor().run(syncPair, index, object : SyncListener {
                                        override fun onAction(action: SyncAction) {
                                            progress = "Plan: $action"
                                        }

                                        override fun onProgress(path: FsPath, done: Long, total: Long) {
                                            val now = System.currentTimeMillis()
                                            if (done == total || now - lastProgressAt > 400) {
                                                lastProgressAt = now
                                                progress = "${path.name}: ${formatBytes(done)} / ${formatBytes(total)}"
                                            }
                                        }

                                        override fun onConflict(path: FsPath, keptAs: FsPath) {
                                            notes = notes + "Conflict on ${path.name} — kept both, copy named ${keptAs.name}"
                                        }
                                    })
                                    }
                                    buildString {
                                        append("Planned ${result.actions.size} action(s), transferred ${result.transferredFiles} file(s), ${formatBytes(result.transferredBytes)}")
                                        append("\nConflicts ${result.conflicts.size} · failures ${result.failures.size} · aborted ${result.aborted ?: "no"}")
                                        result.failures.forEach { append("\nFAIL ${it.path}: ${it.error.message}") }
                                        append("\n" + if (result.isComplete) "Sync complete" else "Sync incomplete")
                                    }
                                } finally {
                                    index.close()
                                    FsFactory.close(remote)
                                }
                            }
                            report = summary
                            Log.i("SyncUI", summary)
                            val stamp = SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date())
                            val line = "Manual run $stamp: " + summary.lineSequence().first()
                            SyncStatus.write(context, pairId, line)
                            lastStatus = line
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            report = "ERROR ${e::class.simpleName}: ${e.message}"
                        } finally {
                            running = false
                            progress = null
                        }
                    }
                },
                modifier = Modifier.padding(vertical = 12.dp),
            ) {
                if (running) {
                    CircularProgressIndicator(
                        Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Text(if (running) "Syncing…" else "Sync now")
            }

            progress?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
            report?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)) }
            lastStatus?.let {
                Text(
                    "Last run: $it",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
