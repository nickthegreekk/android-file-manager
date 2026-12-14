@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.FsSessions
import com.nikosm.filemanager.data.PairConfig
import com.nikosm.filemanager.data.Storage
import com.nikosm.filemanager.data.StorageKind
import com.nikosm.filemanager.sync.SyncMode

@Composable
fun HomeScreen(
    onOpenStorage: (String) -> Unit,
    onAddStorage: () -> Unit,
    onOpenPair: (String) -> Unit,
    onAddPair: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    var refresh by remember { mutableIntStateOf(0) }
    val storages = remember(refresh) { store.storages() }
    val volumes = remember(refresh) { FsFactory.removableVolumes(context) }
    val pairs = remember(refresh) { store.pairs() }
    var deleteStorage by remember { mutableStateOf<Storage?>(null) }
    var deletePair by remember { mutableStateOf<PairConfig?>(null) }

    Scaffold(topBar = { LargeTopAppBar(title = { Text("Files") }) }) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            item { SectionLabel("On this device") }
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
                            Text("Removable storage", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                    store.deletePair(p.id)
                    deletePair = null
                    refresh++
                }) { Text("Delete") }
            },
            dismissButton = { TextButton({ deletePair = null }) { Text("Cancel") } },
        )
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
