@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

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
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.WriteMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.InputStream

/** zip, tar, tar.gz/tgz, and a plain .gz. RAR is deliberately out of scope. */
fun isArchive(name: String): Boolean {
    val n = name.lowercase()
    return n.endsWith(".zip") || n.endsWith(".tar") || n.endsWith(".tar.gz") || n.endsWith(".tgz") || n.endsWith(".gz")
}

private data class ArchiveEntryInfo(val name: String, val size: Long, val isDirectory: Boolean)

private fun isGzipped(name: String): Boolean {
    val n = name.lowercase()
    return n.endsWith(".tar.gz") || n.endsWith(".tgz")
}

private fun isSingleGz(name: String): Boolean {
    val n = name.lowercase()
    return n.endsWith(".gz") && !isGzipped(name)
}

/** Opens the archive as a stream of entries; the stream is consumed inside the lambda. */
private fun <T> withArchive(fs: Fs, path: FsPath, block: suspend (InputStream) -> T): suspend () -> T = { block(fs.openRead(path)) }

/**
 * Archive browser + extractor. Extraction writes through [Fs] (never java.io.File), so it works for
 * SMB and SFTP archives too, and it refuses entry names that would escape the target folder
 * (zip-slip: absolute paths and `..` segments are skipped).
 */
@Composable
fun ArchiveScreen(storageId: String, path: FsPath, onBack: () -> Unit) {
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
            entries = withContext(Dispatchers.IO) { listArchive(fs, path) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "Cannot read archive: ${e.message ?: e::class.simpleName}"
        } finally {
            loading = false
        }
    }

    fun extract() {
        val f = fs ?: return
        extracting = true
        status = Tr.t("Extracting…")
        scope.launch {
            try {
                val summary = withContext(Dispatchers.IO) {
                    extractArchive(f, path) { line -> status = line }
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
                    TextButton(onClick = { extract() }, enabled = !extracting && !loading && error == null) {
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
                    loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    error != null -> Text(error ?: "", modifier = Modifier.align(Alignment.Center).padding(24.dp))
                    entries.isEmpty() -> Text(Tr.t("Empty archive"), modifier = Modifier.align(Alignment.Center))
                    else -> LazyColumn(Modifier.fillMaxSize()) {
                        items(entries) { entry ->
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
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

private suspend fun listArchive(fs: Fs, path: FsPath): List<ArchiveEntryInfo> {
    val name = path.name
    val out = ArrayList<ArchiveEntryInfo>()
    fs.openRead(path).use { raw ->
        when {
            isSingleGz(name) -> out += ArchiveEntryInfo(name.dropLast(3), -1, false)
            name.lowercase().endsWith(".zip") -> ZipArchiveInputStream(raw).use { zip ->
                while (true) {
                    val entry = zip.nextZipEntry ?: break
                    out += ArchiveEntryInfo(entry.name, entry.size, entry.isDirectory)
                }
            }
            else -> {
                val stream: InputStream = if (isGzipped(name)) GzipCompressorInputStream(BufferedInputStream(raw)) else raw
                TarArchiveInputStream(stream).use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        out += ArchiveEntryInfo(entry.name, entry.size, entry.isDirectory)
                    }
                }
            }
        }
    }
    return out
}

private fun safeRelative(entryName: String): FsPath? {
    val normalized = entryName.replace('\\', '/')
    if (normalized.startsWith("/")) return null
    val parts = normalized.split('/').filter { it.isNotEmpty() && it != "." }
    if (parts.isEmpty() || parts.any { it == ".." }) return null
    return try {
        FsPath(parts)
    } catch (e: IllegalArgumentException) {
        null
    }
}

private suspend fun copyStream(input: InputStream, out: java.io.OutputStream): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        out.write(buffer, 0, n)
        total += n
    }
    return total
}

internal suspend fun extractArchive(fs: Fs, path: FsPath, onProgress: (String) -> Unit): String {
    val name = path.name
    val lower = name.lowercase()
    val parent = path.parent ?: FsPath.Root

    if (isSingleGz(name)) {
        val stem = name.dropLast(3).ifEmpty { name.replace('.', '_') + "_out" }
        val target = parent.child(uniqueExtractName(fs, parent, stem))
        val bytes = fs.openRead(path).use { raw ->
            GzipCompressorInputStream(BufferedInputStream(raw)).use { gz ->
                fs.openWrite(target, WriteMode.Truncate).use { out -> copyStream(gz, out) }
            }
        }
        return "Extracted ${target.name} (${formatBytes(bytes)})"
    }

    val baseName = when {
        lower.endsWith(".tar.gz") -> name.dropLast(7)
        lower.endsWith(".tgz") -> name.dropLast(4)
        else -> name.substringBeforeLast('.', name)
    }
    val safeBase = baseName.ifEmpty { name.replace('.', '_') + "_extracted" }
    val targetRoot = parent.child(uniqueExtractName(fs, parent, safeBase))
    fs.createDirectory(targetRoot)

    var count = 0
    var skipped = 0
    var bytes = 0L
    fs.openRead(path).use { raw ->
        val stream: InputStream = if (isGzipped(name)) GzipCompressorInputStream(BufferedInputStream(raw)) else raw
        if (lower.endsWith(".zip")) {
            ZipArchiveInputStream(stream).use { zip ->
                while (true) {
                    val entry = zip.nextZipEntry ?: break
                    val rel = safeRelative(entry.name)
                    if (rel == null) {
                        skipped++
                        if (!entry.isDirectory) zip.skip(entry.size.coerceAtLeast(0))
                        continue
                    }
                    if (entry.isDirectory) {
                        fs.createDirectory(rel.under(targetRoot))
                    } else {
                        val dest = rel.under(targetRoot)
                        dest.parent?.let { fs.createDirectory(it) }
                        onProgress("Extracting ${entry.name}")
                        fs.openWrite(dest, WriteMode.Truncate).use { out -> bytes += copyStream(zip, out) }
                        count++
                    }
                }
            }
        } else {
            TarArchiveInputStream(stream).use { tar ->
                while (true) {
                    val entry = tar.nextEntry ?: break
                    val rel = safeRelative(entry.name)
                    if (rel == null) {
                        skipped++
                        continue
                    }
                    if (entry.isDirectory) {
                        fs.createDirectory(rel.under(targetRoot))
                    } else {
                        val dest = rel.under(targetRoot)
                        dest.parent?.let { fs.createDirectory(it) }
                        onProgress("Extracting ${entry.name}")
                        fs.openWrite(dest, WriteMode.Truncate).use { out -> bytes += copyStream(tar, out) }
                        count++
                    }
                }
            }
        }
    }
    val skippedNote = if (skipped > 0) ", skipped $skipped unsafe entries" else ""
    return "Extracted $count file(s), ${formatBytes(bytes)} into ${targetRoot.name}/$skippedNote"
}

/** A name in [parent] that is not taken yet: extraction never overwrites an existing entry. */
private suspend fun uniqueExtractName(fs: Fs, parent: FsPath, wanted: String): String {
    val existing = try {
        fs.list(parent).map { it.path.name }.toSet()
    } catch (e: Exception) {
        emptySet()
    }
    if (wanted !in existing) return wanted
    val dot = wanted.lastIndexOf('.')
    val base = if (dot > 0) wanted.substring(0, dot) else wanted
    val ext = if (dot > 0) wanted.substring(dot) else ""
    var i = 2
    while (true) {
        val candidate = "$base ($i)$ext"
        if (candidate !in existing) return candidate
        i++
    }
}
