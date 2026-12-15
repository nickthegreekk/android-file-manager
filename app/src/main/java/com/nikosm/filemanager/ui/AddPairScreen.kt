@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import com.nikosm.filemanager.data.PairConfig
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.sync.SyncMode
import java.util.UUID

@Composable
fun AddPairScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val storages = remember { store.storages() }

    var name by remember { mutableStateOf("") }
    var storageId by remember { mutableStateOf(storages.firstOrNull()?.id ?: "") }
    var remotePath by remember { mutableStateOf("") }
    var localFolder by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(SyncMode.TWO_WAY) }
    var propagate by remember { mutableStateOf(false) }
    val trimmedLocal = localFolder.trim()
    val trimmedRemote = remotePath.trim().trim('/')
    val localPath = runCatching { FsPath.of(trimmedLocal) }.getOrNull()
    val localValid = !trimmedLocal.startsWith("/") && '\\' !in trimmedLocal &&
        localPath != null && !localPath.isRoot
    val remoteParsed = runCatching { FsPath.of(trimmedRemote) }.getOrNull()
    val remoteValid = remoteParsed != null

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("New sync pair") },
                navigationIcon = {
                    IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState()),
        ) {
            if (storages.isEmpty()) {
                Text("Add a storage first — a pair needs a server to sync with.")
                return@Column
            }
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("Storage", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            storages.forEach { s ->
                Row(
                    Modifier.fillMaxWidth().clickable { storageId = s.id }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = storageId == s.id, onClick = { storageId = s.id })
                    Text("${s.name}  (${s.url})", style = MaterialTheme.typography.bodyMedium)
                }
            }
            OutlinedTextField(
                remotePath, { remotePath = it },
                label = { Text("Folder on the server") },
                placeholder = { Text("e.g. filemanager-test, empty = root") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            OutlinedTextField(
                localFolder, { localFolder = it },
                label = { Text("Local folder (under app files)") },
                placeholder = { Text("e.g. sync") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            if (trimmedLocal.isNotEmpty() && !localValid) {
                Text(
                    "Local folder must be relative (no leading /, no \\, no .. escaping the folder).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (trimmedRemote.isNotEmpty() && !remoteValid) {
                Text(
                    "Server folder must stay inside the storage (no .. climbing out).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Text("Direction", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(mode == SyncMode.UPLOAD, { mode = SyncMode.UPLOAD }, label = { Text("Upload") })
                FilterChip(mode == SyncMode.DOWNLOAD, { mode = SyncMode.DOWNLOAD }, label = { Text("Download") })
                FilterChip(mode == SyncMode.TWO_WAY, { mode = SyncMode.TWO_WAY }, label = { Text("Two-way") })
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = propagate, onCheckedChange = { propagate = it })
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Propagate deletes", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "A file deleted on one side is deleted on the other too. Off by default: nothing is ever deleted to resolve a difference.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Button(
                enabled = name.isNotBlank() && storageId.isNotEmpty() && localValid && remoteValid,
                onClick = {
                    store.savePair(
                        PairConfig(
                            id = UUID.randomUUID().toString(),
                            name = name.trim(),
                            storageId = storageId,
                            remotePath = remoteParsed?.toString()?.removePrefix("/") ?: "",
                            localFolder = localPath?.toString()?.removePrefix("/") ?: "",
                            mode = mode,
                            propagateDeletes = propagate,
                        ),
                    )
                    onDone()
                },
                modifier = Modifier.padding(top = 16.dp),
            ) { Text("Save pair") }
        }
    }
}
