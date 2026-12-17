@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.FsStat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A folder-browsing dialog over any [Fs] (a server share or the app's local folder): shows only
 * the folders of the current directory, lets you step into them, go up, create a new folder, and
 * confirm the folder you are in. The [Fs] comes from [open] (called once, on IO, closed on dismiss).
 */
@Composable
fun FolderPickerDialog(
    title: String,
    subtitle: String? = null,
    open: suspend () -> Fs,
    start: FsPath,
    allowRoot: Boolean,
    onDismiss: () -> Unit,
    onPicked: (FsPath) -> Unit,
) {
    var fs by remember { mutableStateOf<Fs?>(null) }
    var connectError by remember { mutableStateOf<String?>(null) }
    var listError by remember { mutableStateOf<String?>(null) }
    var opError by remember { mutableStateOf<String?>(null) }
    var current by remember { mutableStateOf(start) }
    var dirs by remember { mutableStateOf<List<FsStat>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var connectTry by remember { mutableIntStateOf(0) }
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    DisposableEffect(Unit) { onDispose { FsFactory.close(fs) } }

    LaunchedEffect(connectTry) {
        if (fs != null) {
            @Suppress("UNUSED_EXPRESSION") Unit
        } else {
            loading = true
            connectError = null
            try {
                fs = withContext(Dispatchers.IO) { open() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                connectError = e.message ?: e::class.simpleName
            }
            if (fs == null) loading = false
        }
    }

    LaunchedEffect(fs, current, reload) {
        val f = fs ?: return@LaunchedEffect
        loading = true
        listError = null
        try {
            dirs = withContext(Dispatchers.IO) { f.list(current) }
                .filter { it.isDirectory }
                .sortedBy { it.path.name.lowercase() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            dirs = emptyList()
            listError = e.message ?: e::class.simpleName
        }
        loading = false
    }

    fun go(target: FsPath) {
        opError = null
        creating = false
        newName = ""
        current = target
    }

    fun createFolder() {
        val f = fs ?: return
        val name = newName.trim()
        if (!isValidEntryName(name)) {
            opError = Tr.t("That name is not allowed.")
            return
        }
        busy = true
        opError = null
        scope.launch {
            try {
                val created = current.child(name)
                withContext(Dispatchers.IO) { f.createDirectory(created) }
                newName = ""
                creating = false
                current = created
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                opError = "Could not create the folder: ${e.message ?: e::class.simpleName}"
            }
            busy = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(title)
                subtitle?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { current.parent?.let { go(it) } }, enabled = !current.isRoot && fs != null) {
                        Icon(Icons.Filled.KeyboardArrowUp, Tr.t("Up one folder"))
                    }
                    Text(
                        "/" + current.toString().trimStart('/'),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                val cErr = connectError
                when {
                    cErr != null -> {
                        Text(
                            "Could not connect: $cErr",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = { connectError = null; connectTry++ }) { Text(Tr.t("Retry")) }
                    }

                    loading -> Box(
                        Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) { CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp) }

                    else -> {
                        if (creating) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    newName,
                                    { newName = it },
                                    label = { Text(Tr.t("New folder name")) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                TextButton(enabled = newName.isNotBlank() && !busy, onClick = { createFolder() }) {
                                    Text(Tr.t("Create"))
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                        opError?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        val lErr = listError
                        if (lErr != null) {
                            Text(
                                "Could not list this folder: $lErr",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            TextButton(onClick = { reload++ }) { Text(Tr.t("Retry")) }
                        }
                        if (lErr == null && dirs.isEmpty()) {
                            Text(
                                Tr.t("No folders here."),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 12.dp),
                            )
                        }
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                            items(dirs, key = { it.path.toString() }) { d ->
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = !busy) { go(d.path) }
                                        .padding(vertical = 10.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Filled.Folder,
                                        null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        d.path.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(top = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(enabled = !busy, onClick = { creating = !creating; opError = null }) {
                                Icon(Icons.Filled.CreateNewFolder, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(Tr.t("New folder"))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = fs != null && !loading && listError == null && (allowRoot || !current.isRoot) && !busy,
                onClick = { onPicked(current) },
            ) { Text(Tr.t("Use this folder")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(Tr.t("Cancel")) } },
    )
}

/** A read-only path field: tapping anywhere on it opens the folder picker. */
@Composable
fun FolderField(
    label: String,
    value: String,
    placeholder: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            placeholder = { Text(placeholder) },
            trailingIcon = { Icon(Icons.Filled.FolderOpen, null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Box(
            Modifier
                .matchParentSize()
                .clickable(enabled = enabled, onClickLabel = label) { onClick() },
        )
    }
}
