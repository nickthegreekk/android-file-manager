@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

import android.os.Environment
import android.os.StatFs
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.Bookmark
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.FsSessions
import com.nikosm.filemanager.data.MediaIndex
import com.nikosm.filemanager.data.MediaKind
import com.nikosm.filemanager.data.PairConfig
import com.nikosm.filemanager.data.Storage
import com.nikosm.filemanager.data.StorageKind
import com.nikosm.filemanager.data.SyncScheduler
import com.nikosm.filemanager.sync.SyncMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun HomeScreen(
    onOpenStorage: (String) -> Unit,
    onOpenMedia: (MediaKind) -> Unit,
    onAddStorage: () -> Unit,
    onOpenPair: (String) -> Unit,
    onAddPair: () -> Unit,
    onOpenApps: () -> Unit,
    onEditStorage: (String) -> Unit,
    onOpenBookmark: (Bookmark) -> Unit,
) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    var refresh by remember { mutableIntStateOf(0) }
    val storages = remember(refresh) { store.storages() }
    var resumeTick by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val volumes = remember(refresh, resumeTick) { FsFactory.removableVolumes(context) }
    val pairs = remember(refresh) { store.pairs() }
    val bookmarks = remember(refresh) { store.bookmarks() }
    var deleteStorage by remember { mutableStateOf<Storage?>(null) }
    var deletePair by remember { mutableStateOf<PairConfig?>(null) }

    val usage = remember(refresh) {
        val stat = StatFs(Environment.getExternalStorageDirectory().path)
        val total = stat.totalBytes
        val free = stat.availableBytes
        (total - free) to total
    }
    val mediaStats by produceState<Map<MediaKind, Pair<Int, Long>>?>(initialValue = null, refresh) {
        value = withContext(Dispatchers.IO) { MediaIndex.counts(context) }
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Files") }) }) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            item { SectionLabel("On this device") }
            item { StorageUsageCard(usage.first, usage.second) { onOpenStorage(LOCAL_STORAGE_ID) } }
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MediaTile(MediaKind.VIDEO, mediaStats?.get(MediaKind.VIDEO), { onOpenMedia(MediaKind.VIDEO) }, Modifier.weight(1f))
                    MediaTile(MediaKind.IMAGE, mediaStats?.get(MediaKind.IMAGE), { onOpenMedia(MediaKind.IMAGE) }, Modifier.weight(1f))
                    MediaTile(MediaKind.AUDIO, mediaStats?.get(MediaKind.AUDIO), { onOpenMedia(MediaKind.AUDIO) }, Modifier.weight(1f))
                }
            }
            item {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .clickable { onOpenStorage(LOCAL_STORAGE_ID) },
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text("Internal storage", style = MaterialTheme.typography.titleMedium)
                            Text("Photos, downloads, documents — needs All files access", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            item {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .clickable { onOpenStorage(APP_FILES_ID) },
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text("App files", style = MaterialTheme.typography.titleMedium)
                            Text("Folders under Android/data/…/files", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            item {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .clickable { onOpenApps() },
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Apps, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text("Installed apps", style = MaterialTheme.typography.titleMedium)
                            Text("Sizes, back up APK / APK+ (base + splits), install", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            items(volumes, key = { it.id }) { volume ->
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .clickable { onOpenStorage(volume.id) },
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(volume.label, style = MaterialTheme.typography.titleMedium)
                            Text(if (volume.path.isNotEmpty()) "Removable storage · ${volume.path}" else "Removable storage", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            item { SectionLabel("Bookmarks") }
            if (bookmarks.isEmpty()) {
                item { Hint("No bookmarks yet. Open a folder and tap ⋮ → Bookmark this folder.") }
            }
            items(bookmarks, key = { it.id }) { bookmark ->
                val location = when (bookmark.storageId) {
                    LOCAL_STORAGE_ID -> "Internal storage"
                    APP_FILES_ID -> "App files"
                    else -> storages.firstOrNull { it.id == bookmark.storageId }?.name
                        ?: volumes.firstOrNull { it.id == bookmark.storageId }?.label
                        ?: bookmark.storageId
                }
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .clickable { onOpenBookmark(bookmark) },
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.Bookmark,
                            null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(bookmark.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                            Text(
                                "$location:${bookmark.path.toString()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton({
                            store.deleteBookmark(bookmark.id)
                            refresh++
                        }) {
                            Icon(Icons.Filled.DeleteOutline, "Remove bookmark")
                        }
                    }
                }
            }

            item { SectionLabel("Storages") }
            if (storages.isEmpty()) {
                item { Hint("No SMB or SFTP storage yet. Add one to browse and sync a server.") }
            }
            items(storages, key = { it.id }) { storage ->
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .clickable { onOpenStorage(storage.id) },
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (storage.kind == StorageKind.SMB) Icons.Filled.Dns else Icons.Filled.Terminal,
                            null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(30.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(storage.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                            Text(storage.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton({ onEditStorage(storage.id) }) {
                            Icon(Icons.Filled.Edit, "Edit storage")
                        }
                        IconButton({ deleteStorage = storage }) {
                            Icon(Icons.Filled.DeleteOutline, "Delete storage")
                        }
                    }
                }
            }
            item {
                TextButton(onClick = onAddStorage, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Icon(Icons.Filled.Add, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Add storage")
                }
            }

            item { SectionLabel("Sync pairs") }
            if (pairs.isEmpty()) {
                item { Hint("No sync pair yet. A pair keeps one local folder and one server folder in agreement.") }
            }
            items(pairs, key = { it.id }) { pair ->
                val storageName = storages.firstOrNull { it.id == pair.storageId }?.name ?: "?"
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .clickable { onOpenPair(pair.id) },
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Sync, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(pair.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                            Text(
                                "${pair.localFolder} ⇄ $storageName:/${pair.remotePath} · ${pair.mode.label()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                            )
                        }
                        IconButton({ deletePair = pair }) {
                            Icon(Icons.Filled.DeleteOutline, "Delete pair")
                        }
                    }
                }
            }
            item {
                TextButton(
                    onClick = onAddPair,
                    enabled = storages.isNotEmpty(),
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) {
                    Icon(Icons.Filled.Add, null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (storages.isEmpty()) "Add a storage first" else "New sync pair")
                }
            }
        }
    }

    deleteStorage?.let { s ->
        AlertDialog(
            onDismissRequest = { deleteStorage = null },
            title = { Text("Delete storage?") },
            text = { Text("\"${s.name}\" and its saved password are removed from this app. Nothing on the server is touched.") },
            confirmButton = {
                TextButton(onClick = {
                    FsSessions.evict(s.id)
                    if (s.kind == StorageKind.SFTP) com.nikosm.filemanager.data.PinnedHostKeys.forget(context, s.host, s.port)
                    store.deleteStorage(s.id)
                    deleteStorage = null
                    refresh++
                }) { Text("Delete") }
            },
            dismissButton = { TextButton({ deleteStorage = null }) { Text("Cancel") } },
        )
    }
    deletePair?.let { p ->
        AlertDialog(
            onDismissRequest = { deletePair = null },
            title = { Text("Delete sync pair?") },
            text = { Text("\"${p.name}\" is removed from this app. Files on both sides stay where they are.") },
            confirmButton = {
                TextButton(onClick = {
                    SyncScheduler.cancel(context, p.id)
                    store.deletePair(p.id)
                    deletePair = null
                    refresh++
                }) { Text("Delete") }
            },
            dismissButton = { TextButton({ deletePair = null }) { Text("Cancel") } },
        )
    }
}

/** A ring icon with the used percentage, plus the numbers next to it. Tapping opens shared storage. */
@Composable
private fun StorageUsageCard(used: Long, total: Long, onClick: () -> Unit) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val accent = MaterialTheme.colorScheme.primary
    val ratio = if (total > 0) (used.toFloat() / total.coerceAtLeast(1L)).coerceIn(0f, 1f) else 0f
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clickable(onClick = onClick),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(68.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = 8.dp.toPx()
                    drawArc(track, startAngle = -90f, sweepAngle = 360f, useCenter = false, style = Stroke(stroke))
                    drawArc(accent, startAngle = -90f, sweepAngle = ratio * 360f, useCenter = false, style = Stroke(stroke, cap = StrokeCap.Round))
                }
                Text("${(ratio * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.width(16.dp))
            Column {
                Text("Storage", style = MaterialTheme.typography.titleMedium)
                Text("${formatBytes(used)} used of ${formatBytes(total)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${formatBytes(total - used)} free", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun MediaTile(kind: MediaKind, stats: Pair<Int, Long>?, onClick: () -> Unit, modifier: Modifier) {
    Card(modifier.clickable(onClick = onClick)) {
        Column(
            Modifier.padding(vertical = 12.dp, horizontal = 8.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(mediaIcon(kind), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(4.dp))
            Text(kind.label, style = MaterialTheme.typography.titleSmall)
            Text(
                stats?.let { "${it.first} · ${formatBytes(it.second)}" } ?: "…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

fun SyncMode.label(): String = when (this) {
    SyncMode.UPLOAD -> "upload only"
    SyncMode.DOWNLOAD -> "download only"
    SyncMode.TWO_WAY -> "two-way"
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 16.dp, top = 20.dp, bottom = 6.dp),
    )
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
}
