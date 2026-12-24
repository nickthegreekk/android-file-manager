@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.PairConfig
import com.nikosm.filemanager.data.SyncScheduler
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.sync.ConflictPolicy
import com.nikosm.filemanager.sync.SyncMode
import java.util.UUID

/**
 * Create a sync pair, or edit an existing one when [editId] is given (same form, prefilled, the
 * pair keeps its id so the sync index and scheduled work stay attached to it). Saving reschedules
 * or cancels the periodic work to match the "Scheduled sync" switch.
 */
@Composable
fun AddPairScreen(onDone: () -> Unit, editId: String? = null) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val storages = remember { store.storages() }
    val existing = remember(editId) { editId?.let { store.pair(it) } }

    var name by remember { mutableStateOf(existing?.name ?: "") }
    var storageId by remember { mutableStateOf(existing?.storageId ?: storages.firstOrNull()?.id ?: "") }
    var remotePath by remember { mutableStateOf(existing?.remotePath ?: "") }
    var localFolder by remember { mutableStateOf(existing?.localFolder ?: "") }
    var mode by remember { mutableStateOf(existing?.mode ?: SyncMode.TWO_WAY) }
    var propagate by remember { mutableStateOf(existing?.propagateDeletes ?: false) }
    var autoSync by remember { mutableStateOf(existing?.autoSync ?: false) }
    var intervalMinutes by remember { mutableStateOf(existing?.intervalMinutes ?: 720) }
    var conflictPolicy by remember { mutableStateOf(existing?.conflictPolicy ?: ConflictPolicy.KEEP_BOTH) }
    // Which folder picker is open: 0 none, 1 server folder, 2 local folder.
    var picker by remember { mutableStateOf(0) }

    val trimmedLocal = localFolder.trim()
    val trimmedRemote = remotePath.trim().trim('/')
    // A leading "/" means a folder in shared phone storage ("/Download/Sync"); without it the
    // folder lives under the app's own external files dir (the original behaviour).
    val localShared = trimmedLocal.startsWith("/")
    val localPath = runCatching { FsPath.of(trimmedLocal) }.getOrNull()
    val localValid = '\\' !in trimmedLocal && localPath != null && !localPath.isRoot
    val remoteParsed = runCatching { FsPath.of(trimmedRemote) }.getOrNull()
    val remoteValid = remoteParsed != null

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (editId != null) Tr.t("Edit sync pair") else Tr.t("New sync pair")) },
                navigationIcon = {
                    IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState()),
        ) {
            if (editId != null && existing == null) {
                Text(Tr.t("Pair not found — it may have been deleted."))
                return@Column
            }
            if (storages.isEmpty()) {
                Text(Tr.t("Add a storage first — a pair needs a server to sync with."))
                return@Column
            }
            OutlinedTextField(name, { name = it }, label = { Text(Tr.t("Name")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text(Tr.t("Storage"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            storages.forEach { s ->
                Row(
                    Modifier.fillMaxWidth().clickable { storageId = s.id }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = storageId == s.id, onClick = { storageId = s.id })
                    Text("${s.name}  (${s.url})", style = MaterialTheme.typography.bodyMedium)
                }
            }
            FolderField(
                label = Tr.t("Folder on the server"),
                value = if (remotePath.isEmpty()) "" else "/$remotePath",
                placeholder = Tr.t("Tap to choose a folder on the server"),
                onClick = { if (storageId.isNotEmpty()) picker = 1 },
                modifier = Modifier.padding(top = 8.dp),
            )
            FolderField(
                label = Tr.t("Local folder"),
                value = localFolder,
                placeholder = Tr.t("Tap to choose a folder on the phone"),
                onClick = { picker = 2 },
                modifier = Modifier.padding(top = 8.dp),
            )
            if (trimmedLocal.isNotEmpty() && !localValid) {
                Text(
                    Tr.t("Local folder must stay inside the chosen storage (no \\\\, no .. escaping it)."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (trimmedRemote.isNotEmpty() && !remoteValid) {
                Text(
                    Tr.t("Server folder must stay inside the storage (no .. climbing out)."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Text(Tr.t("Direction"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(mode == SyncMode.UPLOAD, { mode = SyncMode.UPLOAD }, label = { Text(Tr.t("Upload")) })
                FilterChip(mode == SyncMode.DOWNLOAD, { mode = SyncMode.DOWNLOAD }, label = { Text(Tr.t("Download")) })
                FilterChip(mode == SyncMode.TWO_WAY, { mode = SyncMode.TWO_WAY }, label = { Text("Two-way") })
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = propagate, onCheckedChange = { propagate = it })
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(Tr.t("Propagate deletes"), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        Tr.t("A file deleted on one side is deleted on the other too. Off by default: nothing is ever deleted to resolve a difference."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = autoSync, onCheckedChange = { autoSync = it })
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(Tr.t("Scheduled sync"), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        Tr.t("Runs in the background at the interval below (Wi-Fi only unless changed in Settings)."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (autoSync) {
                IntervalSlider(
                    minutes = intervalMinutes,
                    onChange = { intervalMinutes = it },
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Text(
                Tr.t("When a file changed on both sides"),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(conflictPolicy == ConflictPolicy.NEWER, { conflictPolicy = ConflictPolicy.NEWER }, label = { Text(Tr.t("Newer wins")) })
                FilterChip(conflictPolicy == ConflictPolicy.KEEP_BOTH, { conflictPolicy = ConflictPolicy.KEEP_BOTH }, label = { Text(Tr.t("Keep both")) })
                FilterChip(conflictPolicy == ConflictPolicy.ASK, { conflictPolicy = ConflictPolicy.ASK }, label = { Text(Tr.t("Ask me")) })
            }
            Text(
                conflictPolicy.hint(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                enabled = name.isNotBlank() && storageId.isNotEmpty() && localValid && remoteValid,
                onClick = {
                    val saved = PairConfig(
                        id = existing?.id ?: UUID.randomUUID().toString(),
                        name = name.trim(),
                        storageId = storageId,
                        remotePath = remoteParsed?.toString()?.removePrefix("/") ?: "",
                        localFolder = localPath?.toString()?.let { if (localShared) it else it.removePrefix("/") } ?: "",
                        mode = mode,
                        propagateDeletes = propagate,
                        autoSync = autoSync,
                        intervalMinutes = intervalMinutes,
                        conflictPolicy = conflictPolicy,
                    )
                    store.savePair(saved)
                    if (saved.autoSync) SyncScheduler.schedule(context, saved) else SyncScheduler.cancel(context, saved.id)
                    onDone()
                },
                modifier = Modifier.padding(top = 16.dp),
            ) { Text(if (editId != null) Tr.t("Save changes") else Tr.t("Save pair")) }
        }
    }

    val chosenStorage = storages.firstOrNull { it.id == storageId }
    if (picker == 1 && chosenStorage != null) {
        FolderPickerDialog(
            title = Tr.t("Server folder"),
            subtitle = "${chosenStorage.name} (${chosenStorage.url})",
            open = { FsFactory.open(context, chosenStorage, store.storagePassword(chosenStorage.id)) },
            start = runCatching { FsPath.of(remotePath.trim()) }.getOrNull() ?: FsPath.Root,
            allowRoot = true,
            onDismiss = { picker = 0 },
            onPicked = { picked ->
                remotePath = picked.toString().removePrefix("/")
                picker = 0
            },
        )
    }
    if (picker == 2) {
        AlertDialog(
            onDismissRequest = { picker = 0 },
            title = { Text(Tr.t("Local folder")) },
            text = {
                Column {
                    Text(
                        Tr.t("App files (private)"),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth().clickable { picker = 3 }.padding(vertical = 8.dp),
                    )
                    Text(
                        Tr.t("Under Android/data/.../files. Always available."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        Tr.t("Phone storage (Downloads, DCIM, …)"),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth().clickable {
                            picker = if (FsFactory.hasSharedAccess()) 4 else 5
                        }.padding(vertical = 8.dp),
                    )
                    Text(
                        Tr.t("Any folder on the phone; needs All files access."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { picker = 0 }) { Text(Tr.t("Cancel")) }
                }
            },
            confirmButton = {},
        )
    }
    if (picker == 5) {
        AlertDialog(
            onDismissRequest = { picker = 0 },
            title = { Text(Tr.t("All files access needed")) },
            text = { Text(Tr.t("Syncing a folder in phone storage needs \"All files access\" for this app. Grant it in the settings screen that opens, then choose the folder again.")) },
            confirmButton = {
                TextButton(onClick = {
                    picker = 0
                    FsFactory.openAllFilesSettings(context)
                }) { Text(Tr.t("Open settings")) }
            },
            dismissButton = { TextButton(onClick = { picker = 0 }) { Text(Tr.t("Cancel")) } },
        )
    }
    if (picker == 3) {
        FolderPickerDialog(
            title = Tr.t("App folder"),
            subtitle = Tr.t("Inside the app's folder on the phone (Android/data/.../files)"),
            open = { FsFactory.localRoot(context) },
            start = if (localFolder.startsWith("/")) FsPath.Root else runCatching { FsPath.of(localFolder.trim()) }.getOrNull() ?: FsPath.Root,
            allowRoot = false,
            onDismiss = { picker = 0 },
            onPicked = { picked ->
                localFolder = picked.toString().removePrefix("/")
                picker = 0
            },
        )
    }
    if (picker == 4) {
        FolderPickerDialog(
            title = Tr.t("Phone folder"),
            subtitle = Tr.t("Shared storage, e.g. Download, DCIM, Documents"),
            open = { FsFactory.sharedRoot(context) ?: error(Tr.t("All files access is needed for phone storage")) },
            start = if (localShared) runCatching { FsPath.of(localFolder.trim()) }.getOrNull() ?: FsPath.Root else FsPath.Root,
            allowRoot = false,
            onDismiss = { picker = 0 },
            onPicked = { picked ->
                localFolder = picked.toString()
                picker = 0
            },
        )
    }
}
