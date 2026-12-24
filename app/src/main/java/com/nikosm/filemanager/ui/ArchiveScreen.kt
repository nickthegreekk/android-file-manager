@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.InsertDriveFile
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
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Archive browser + extractor. Extraction writes through [Fs] (never java.io.File), so it works for
 * SMB and SFTP archives too, and it refuses entry names that would escape the target folder
 * (zip-slip: absolute paths and `..` segments are skipped).
 */
@Composable
fun ArchiveScreen(
    storageId: String,
    path: FsPath,
    onBack: () -> Unit,
    onOpenKind: ((String, String, FsPath) -> Unit)? = null,
    extractTo: Pair<String, FsPath>? = null,
) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val fs = remember(storageId) { FsFactory.resolve(context, store, storageId) }
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }

    var entries by remember { mutableStateOf<List<ArchiveEntryInfo>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var extracting by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(fs, path) {
        if (fs == null) {
            error = Tr.t("Storage not available")
            loading = false
            return@LaunchedEffect
        }
        try {
            entries = withContext(Dispatchers.IO) { listArchive(fs, path, context.cacheDir) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "Cannot read archive: ${e.message ?: e::class.simpleName}"
        } finally {
            loading = false
        }
    }

    // A tapped entry is pulled out to the temporary folder and opened straight away (text, image,
    // PDF, media, or a nested archive in the archive viewer) — no need to extract the whole archive.
    fun openEntry(entry: ArchiveEntryInfo) {
        if (entry.isDirectory || extracting) return
        val f = fs ?: return
        val cb = onOpenKind ?: return
        extracting = true
        status = "Opening ${entry.name}…"
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val dir = FsFactory.tempRoot(context)
                    val base = entry.name.replace('\\', '/').substringAfterLast('/').ifEmpty { "entry" }
                    val cleaned = base.replace("\u0000", "_").ifEmpty { "entry" }
                    val safe = if (cleaned == "." || cleaned == "..") "entry" else cleaned
                    // Two entries with the same basename in different folders (a.txt, dir/a.txt)
                    // get their own short subfolder in the temp root instead of overwriting.
                    val sub = "e" + (entry.name.hashCode().toUInt().toString(16))
                    val folder = File(dir, sub).apply { mkdirs() }
                    val file = File(folder, safe)
                    if (!extractEntryTo(f, path, context.cacheDir, entry.name, file)) return@withContext null
                    val head = file.inputStream().use { Sniff.readHead(it) }
                    val sniff = Sniff.kindOf(head)
                    val kind = when {
                        isArchive(safe) -> "archive"
                        isVideo(safe) -> "video"
                        isMedia(safe) -> "audio"
                        isImage(safe) -> "image"
                        isPdf(safe) -> "pdf"
                        isText(safe) -> "text"
                        sniff == SniffKind.ARCHIVE -> "archive"
                        sniff == SniffKind.VIDEO -> "video"
                        sniff == SniffKind.AUDIO -> "audio"
                        sniff == SniffKind.IMAGE -> "image"
                        sniff == SniffKind.PDF -> "pdf"
                        sniff == SniffKind.TEXT -> "text"
                        else -> "unknown"
                    }
                    "$sub/$safe" to kind
                }
                status = null
                when {
                    result == null -> snack.showSnackbar(Tr.t("Could not extract that file"))
                    result.second == "unknown" -> snack.showSnackbar(Tr.t("Saved to temporary files:") + " " + result.first)
                    else -> cb(result.second, FsFactory.STORAGE_TEMP, FsPath.of(result.first))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = null
                snack.showSnackbar("ERROR ${e.message ?: e::class.simpleName}")
            } finally {
                extracting = false
            }
        }
    }

    fun extract() {
        val f = fs ?: return
        extracting = true
        status = Tr.t("Extracting…")
        scope.launch {
            try {
                val summary = withContext(Dispatchers.IO) {
                    // A nested archive lives in the temporary folder: its "Extract here" writes to
                    // the folder of the outer archive (extractTo), not into the invisible temp dir.
                    val dest = extractTo
                    val destFs = if (dest != null) {
                        FsFactory.resolve(context, store, dest.first)
                            ?: throw IllegalStateException(Tr.t("Storage not available"))
                    } else {
                        f
                    }
                    extractArchive(f, path, context.cacheDir, destFs = destFs, destParent = dest?.second) { line -> status = line }
                }
                status = summary
                snack.showSnackbar(summary)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "ERROR ${e.message ?: e::class.simpleName}"
            } finally {
                extracting = false
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            TopAppBar(
                title = { Text(path.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) } },
                actions = {
                    TextButton(onClick = { extract() }, enabled = !extracting && !loading && error == null && (storageId != FsFactory.STORAGE_TEMP || extractTo != null)) {
                        Text(if (extracting) Tr.t("Extracting…") else Tr.t("Extract here"))
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
            Box(Modifier.fillMaxSize()) {
                when {
                    loading -> LoadingState()
                    error != null -> ErrorState(
                        title = Tr.t("Could not open that archive"),
                        message = error,
                        actions = { OpenWithFallbackButton(storageId, path) },
                    )
                    entries.isEmpty() -> EmptyState(Tr.t("Empty archive"), icon = Icons.Filled.FolderZip)
                    else -> LazyColumn(Modifier.fillMaxSize()) {
                        items(entries) { entry ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !entry.isDirectory && !extracting && onOpenKind != null) { openEntry(entry) }
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    if (entry.isDirectory) Icons.Filled.Folder else Icons.Filled.InsertDriveFile,
                                    null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(entry.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (entry.size >= 0) {
                                        Text(formatBytes(entry.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}
