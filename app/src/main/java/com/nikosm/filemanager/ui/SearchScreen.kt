@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private data class SearchHit(
    val storageId: String,
    val storageName: String,
    val path: FsPath,
    val isDirectory: Boolean,
)

/**
 * Global search: the query runs at the same time over internal storage, app files, removable
 * volumes and every saved SMB/SFTP storage (each storage up to 20 s / 100 hits). Results stream in
 * as they are found; Stop / Back cancels; local + remote both.
 */
@Composable
fun SearchScreen(onBack: () -> Unit, onOpen: (String, FsPath, Boolean) -> Unit) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf(listOf<SearchHit>()) }
    val statuses = remember { mutableStateMapOf<String, String>() }
    var searching by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }

    val targets: List<Pair<String, String>> = remember {
        val out = ArrayList<Pair<String, String>>()
        out += FsFactory.STORAGE_LOCAL to Tr.t("Internal storage")
        out += FsFactory.STORAGE_APP_FILES to Tr.t("App files")
        FsFactory.removableVolumes(context).forEach { out += it.id to it.label }
        store.storages().forEach { out += it.id to it.name }
        out
    }

    fun startSearch(q: String) {
        activeJob?.cancel()
        hits = emptyList()
        statuses.clear()
        targets.forEach { (sid, _) -> statuses[sid] = Tr.t("searching…") }
        searching = true
        activeJob = scope.launch {
            try {
                coroutineScope {
                    targets.forEach { (sid, label) ->
                        launch(Dispatchers.IO) {
                            var status = Tr.t("no matches")
                            try {
                                val fs = FsFactory.resolve(context, store, sid)
                                if (fs == null) {
                                    status = Tr.t("not available")
                                } else {
                                    var count = 0
                                    val finished = withTimeoutOrNull(20_000) {
                                        searchWalk(fs, FsPath.Root, q) { path, isDir ->
                                            count++
                                            withContext(Dispatchers.Main) {
                                                hits = hits + SearchHit(sid, label, path, isDir)
                                            }
                                        }
                                    } != null
                                    status = when {
                                        !finished -> "$count+ (timed out)"
                                        count > 0 -> "$count found"
                                        else -> Tr.t("no matches")
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                status = "error: ${e.message ?: e::class.simpleName}"
                            }
                            withContext(Dispatchers.Main) { statuses[sid] = status }
                        }
                    }
                }
            } finally {
                searching = false
            }
        }
    }

    LaunchedEffect(query) {
        activeJob?.cancel()
        hits = emptyList()
        statuses.clear()
        searching = false
        val q = query.trim()
        if (q.isEmpty()) return@LaunchedEffect
        delay(350)
        startSearch(q)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                },
                title = {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text(Tr.t("Search all storages")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton({ query = "" }) { Icon(Icons.Filled.Close, Tr.t("Clear")) }
                            }
                        },
                    )
                },
                actions = {
                    if (searching) {
                        TextButton({
                            activeJob?.cancel()
                            searching = false
                            statuses.keys.toList().forEach { k ->
                                if (statuses[k] == Tr.t("searching…")) statuses[k] = "stopped"
                            }
                        }) { Text(Tr.t("Stop")) }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (statuses.isNotEmpty()) {
                val summary = targets.filter { it.first in statuses }
                    .joinToString("  ·  ") { (sid, label) -> "$label: ${statuses[sid]}" }
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            when {
                query.isBlank() -> Text(
                    Tr.t("Type part of a file or folder name. It searches internal storage, app files, volumes and your SMB/SFTP storages at the same time."),
                    modifier = Modifier.padding(24.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                hits.isEmpty() && !searching -> Text(
                    Tr.t("No matches"),
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(24.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(hits, key = { it.storageId + ":" + it.path.toString() }) { hit ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { onOpen(hit.storageId, hit.path, hit.isDirectory) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                fileIcon(hit.path.name, hit.isDirectory),
                                null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(hit.path.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${hit.storageName}:${hit.path.toString()}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

/** Breadth-first name search from [root]: hidden folders skipped (unless the query starts with '.'). */
private suspend fun searchWalk(
    fs: Fs,
    root: FsPath,
    query: String,
    maxDepth: Int = 8,
    limit: Int = 100,
    onHit: suspend (FsPath, Boolean) -> Unit,
) {
    val queue = ArrayDeque<Pair<FsPath, Int>>()
    queue.add(root to 0)
    var found = 0
    while (queue.isNotEmpty() && found < limit) {
        currentCoroutineContext().ensureActive()
        val (dir, depth) = queue.removeFirst()
        val children = try {
            fs.list(dir)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            continue
        }
        for (c in children) {
            val isVaultDir = depth == 0 && c.isDirectory && c.path.segments.size == 1 && c.path.name == com.nikosm.filemanager.vault.VaultManager.DIR_NAME && fs.scheme == "file"
            if (!isVaultDir && c.path.name.contains(query, ignoreCase = true)) {
                onHit(c.path, c.isDirectory)
                found++
                if (found >= limit) return
            }
            if (!isVaultDir && c.isDirectory && depth < maxDepth && !(c.path.name.startsWith(".") && !query.startsWith("."))) {
                queue.add(c.path to depth + 1)
            }
        }
    }
}
