@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.Trash
import com.nikosm.filemanager.data.TrashEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Trash can: items deleted with "Move to Trash", each restorable to where it came from. */
@Composable
fun TrashScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<TrashEntry>?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var confirmEmpty by remember { mutableStateOf(false) }

    LaunchedEffect(tick) {
        entries = withContext(Dispatchers.IO) { store.trashEntries() }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            TopAppBar(
                title = { Text(Tr.t("Trash")) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                },
                actions = {
                    if (!entries.isNullOrEmpty()) {
                        MoreMenu { close ->
                            ActionMenuItem(Tr.t("Empty trash"), Icons.Filled.DeleteSweep) {
                                close()
                                confirmEmpty = true
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        val list = entries
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                list == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                list.isEmpty() -> Text(
                    Tr.t("Trash is empty"),
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(list, key = { it.id }) { entry ->
                        TrashRow(
                            entry = entry,
                            onRestore = {
                                scope.launch {
                                    Trash.restore(context, entry)
                                        .onSuccess { restored ->
                                            val renamed = if (restored.name != entry.name) " as ${restored.name}" else ""
                                            snack.showSnackbar("Restored ${entry.name}$renamed")
                                        }
                                        .onFailure { e ->
                                            snack.showSnackbar("Restore failed: ${e.message ?: e::class.simpleName}")
                                        }
                                    tick++
                                }
                            },
                            onDelete = {
                                scope.launch {
                                    Trash.deleteForever(context, entry)
                                    tick++
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    if (confirmEmpty) {
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text(Tr.t("Empty Trash?")) },
            text = { Text("${entries.orEmpty().size} item(s) are deleted permanently. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmEmpty = false
                    scope.launch {
                        Trash.empty(context)
                        snack.showSnackbar(Tr.t("Trash emptied"))
                        tick++
                    }
                }) { Text(Tr.t("Empty")) }
            },
            dismissButton = { TextButton({ confirmEmpty = false }) { Text(Tr.t("Cancel")) } },
        )
    }
}

@Composable
private fun TrashRow(entry: TrashEntry, onRestore: () -> Unit, onDelete: () -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(entry.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${entry.storageName}:${entry.originalPath} · " +
                        "${if (entry.isDirectory) "Folder" else formatBytes(entry.size)} · ${formatDate(entry.deletedAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }
            IconButton(onClick = onRestore) { Icon(Icons.Filled.Restore, Tr.t("Restore")) }
            IconButton(onClick = onDelete) { Icon(Icons.Filled.DeleteForever, Tr.t("Delete forever")) }
        }
        HorizontalDivider()
    }
}
