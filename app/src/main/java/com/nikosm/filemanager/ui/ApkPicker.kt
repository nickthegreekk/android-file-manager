@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

import com.nikosm.filemanager.i18n.Tr

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.FsStat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Picks an .apk / .apks file from any storage to install: first the storage (internal, app files,
 * removable volumes, servers), then a folder browser listing subfolders and the APK files of each
 * folder. [onPick] hands the chosen file to the caller (which opens the in-app installer).
 */
@Composable
fun ApkPickerDialog(
    onDismiss: () -> Unit,
    onPick: (storageId: String, path: FsPath) -> Unit,
) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    var storageId by remember { mutableStateOf<String?>(null) }

    val sid = storageId
    if (sid == null) {
        val choices = remember {
            buildList {
                if (FsFactory.hasSharedAccess()) add(FsFactory.STORAGE_LOCAL to Tr.t("Internal storage"))
                add(FsFactory.STORAGE_APP_FILES to Tr.t("App files"))
                for (v in FsFactory.removableVolumes(context)) add(v.id to v.label)
                for (st in store.storages()) add(st.id to st.name)
            }
        }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(Tr.t("Install from another folder…")) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    for ((id, name) in choices) {
                        TextButton(onClick = { storageId = id }) { Text(name) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = onDismiss) { Text(Tr.t("Cancel")) } },
        )
        return
    }

    var fs by remember(sid) { mutableStateOf<Fs?>(null) }
    var connError by remember(sid) { mutableStateOf<String?>(null) }
    var current by remember(sid) { mutableStateOf(FsPath.Root) }
    var entries by remember(sid) { mutableStateOf<List<FsStat>>(emptyList()) }
    var loading by remember(sid) { mutableStateOf(true) }
    var listError by remember(sid) { mutableStateOf<String?>(null) }
    var connectTry by remember(sid) { mutableIntStateOf(0) }
    var reload by remember(sid) { mutableIntStateOf(0) }

    DisposableEffect(sid) { onDispose { FsFactory.close(fs) } }

    LaunchedEffect(sid, connectTry) {
        if (fs == null) {
            connError = null
            loading = true
            try {
                fs = withContext(Dispatchers.IO) { FsFactory.openPrivate(context, store, sid) }
                if (fs == null) connError = Tr.t("storage not available")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                connError = e.message ?: e::class.simpleName
            }
            if (fs == null) loading = false
        }
    }
    LaunchedEffect(fs, current, reload) {
        val f = fs ?: return@LaunchedEffect
        loading = true
        listError = null
        try {
            entries = withContext(Dispatchers.IO) { f.list(current) }
                .filter { it.isDirectory || isApkPackage(it.path.name) }
                .sortedWith(compareBy<FsStat> { !it.isDirectory }.thenBy { it.path.name.lowercase() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            entries = emptyList()
            listError = e.message ?: e::class.simpleName
        }
        loading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Tr.t("Install from another folder…")) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { current.parent?.let { current = it } },
                        enabled = !current.isRoot && fs != null,
                    ) {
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
                val ce = connError
                when {
                    ce != null -> {
                        Text(
                            Tr.t("Could not connect: ") + ce,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = { connError = null; connectTry++ }) { Text(Tr.t("Retry")) }
                    }
                    loading -> Box(
                        Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) { CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp) }
                    listError != null -> ErrorState(
                        message = Tr.t("Could not list this folder: ") + listError,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        onRetry = { reload++ },
                    )
                    entries.isEmpty() -> Text(
                        Tr.t("No APK files here"),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                    else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                        items(entries, key = { it.path.toString() }) { e ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { if (e.isDirectory) current = e.path else onPick(sid, e.path) }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    if (e.isDirectory) Icons.Filled.Folder else Icons.Filled.InsertDriveFile,
                                    null,
                                    tint = if (e.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    e.path.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(Tr.t("Cancel")) } },
    )
}
