@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Print
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.TextCodec
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.WriteMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_EDIT_BYTES = 2L * 1024 * 1024

/**
 * Above this many characters a single text field cannot lay out the text without freezing the app
 * (a ~1.3 MB encrypted-JSON backup ANR'd the editor); such files open in a read-only, lazy text
 * viewer instead (see PagedTextView).
 */
private const val MAX_EDIT_CHARS = 100_000

/** Characters per lazy text block in the read-only viewer. */
private const val CHUNK_CHARS = 2000

/**
 * Plain-text editor over any [Fs]. Save writes the new text to `name.part` and renames it over the
 * original — the same atomic commit the sync engine uses, so a killed process never leaves a
 * half-written file. Files over 2 MB are refused rather than freezing the UI.
 */
@Composable
fun TextEditorScreen(storageId: String, path: FsPath, onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val fs = remember(storageId) { FsFactory.resolve(context, store, storageId) }
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }

    var text by remember { mutableStateOf("") }
    var encoding by remember { mutableStateOf(TextCodec.Encoding.UTF8) }
    var original by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var reload by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var binaryNotice by remember { mutableStateOf(false) }
    var paged by remember { mutableStateOf(false) }
    var forceText by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var size by remember { mutableLongStateOf(0L) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val dirty = text != original

    LaunchedEffect(fs, path, reload) {
        if (fs == null) {
            error = Tr.t("Storage not available")
            loading = false
            return@LaunchedEffect
        }
        try {
            val loaded = withContext(Dispatchers.IO) {
                val stat = fs.stat(path)
                if (stat.size > MAX_EDIT_BYTES) null else fs.openRead(path).use { it.readBytes() }
            }
            if (loaded == null) {
                error = Tr.t("Too large to edit here (limit 2 MB)")
            } else {
                val decoded = TextCodec.decode(loaded)
                if (!forceText && TextCodec.looksBinary(decoded.text)) {
                    // Encrypted/compressed/binary content: do not dump it into the editor as
                    // garbage (and do not risk the UI with control characters); offer a choice.
                    binaryNotice = true
                } else {
                    binaryNotice = false
                    text = decoded.text
                    encoding = decoded.encoding
                    original = text
                    size = loaded.size.toLong()
                    paged = decoded.text.length > MAX_EDIT_CHARS
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: Tr.t("cannot read file")
        } finally {
            loading = false
        }
    }

    fun save() {
        val f = fs ?: return
        val content = text
        val part = (path.parent ?: FsPath.Root).child(path.name + ".part")
        saving = true
        scope.launch {
            try {
                var savedEncoding = encoding
                val newSize = withContext(Dispatchers.IO) {
                    val enc = TextCodec.encode(content, encoding)
                    f.openWrite(part, WriteMode.Truncate).use { it.write(enc.bytes) }
                    f.rename(part, path, replace = true)
                    savedEncoding = enc.encoding
                    enc.bytes.size.toLong()
                }
                encoding = savedEncoding
                size = newSize
                original = content
                snack.showSnackbar("Saved ${formatBytes(newSize)}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A failed save must not leave <name>.part behind next to the original.
                withContext(NonCancellable) { runCatching { withContext(Dispatchers.IO) { f.delete(part) } } }
                snack.showSnackbar("Could not save: ${e.message ?: e::class.simpleName}")
            } finally {
                saving = false
            }
        }
    }

    // Unsaved edits: Back asks before throwing them away.
    BackHandler(enabled = dirty) { confirmDiscard = true }

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        path.name + (if (dirty) " •" else "") + if (size > 0) "  (${formatBytes(size)})" else "",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { if (dirty) confirmDiscard = true else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back"))
                    }
                },
                actions = {
                    TextButton(onClick = { save() }, enabled = !paged && dirty && !saving) {
                        Text(if (saving) Tr.t("Saving…") else Tr.t("Save"))
                    }
                    MoreMenu { close ->
                        ActionMenuItem(Tr.t("Print"), Icons.Filled.Print) {
                            close()
                            scope.launch {
                                launchPrintText(context, path.name) { text }.onFailure { e ->
                                    snack.showSnackbar("Print failed: ${e.message ?: e::class.simpleName}")
                                }
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                loading -> LoadingState()
                error != null -> ErrorState(
                    message = error,
                    actions = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                error = null
                                loading = true
                                reload++
                            }) { Text(Tr.t("Retry")) }
                            OpenWithFallbackButton(storageId = storageId, path = path)
                        }
                    },
                )
                binaryNotice -> ErrorState(
                    title = Tr.t("This does not look like a text file"),
                    message = Tr.t("It may be an encrypted or binary file. You can still try to view it as text."),
                    actions = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                forceText = true
                                loading = true
                                reload++
                            }) { Text(Tr.t("Show as text")) }
                            OpenWithFallbackButton(storageId = storageId, path = path)
                        }
                    },
                )
                paged -> PagedTextView(text)
                else -> BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .fillMaxSize()
                        .imePadding()
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp),
                )
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(Tr.t("Discard changes?")) },
            text = { Text("Your edits to ${path.name} are not saved.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    onBack()
                }) { Text(Tr.t("Discard")) }
            },
            dismissButton = { TextButton({ confirmDiscard = false }) { Text(Tr.t("Keep editing")) } },
        )
    }
}

/**
 * Splits [text] into chunks for the read-only viewer: at most [CHUNK_CHARS] characters each,
 * preferring a line break in the second half so lines are rarely split.
 */
internal fun chunkText(text: String): List<String> {
    val out = ArrayList<String>()
    val n = text.length
    var start = 0
    while (start < n) {
        var end = minOf(n, start + CHUNK_CHARS)
        if (end < n) {
            val nl = text.lastIndexOf('\n', end - 1)
            if (nl >= start + CHUNK_CHARS / 2) end = nl + 1
        }
        out += text.substring(start, end)
        start = end
    }
    return out
}

/**
 * Read-only viewer for text too large to edit here: lazy Text blocks over [chunkText], so only the
 * visible part is laid out and the screen stays responsive. Editing (and Save) is disabled.
 */
@Composable
private fun PagedTextView(text: String) {
    val chunks = remember(text) { chunkText(text) }
    Column(Modifier.fillMaxSize()) {
        Text(
            Tr.t("Read-only view (file is too large to edit)"),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        )
        LazyColumn(Modifier.fillMaxSize()) {
            items(chunks) { chunk ->
                Text(
                    chunk,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }
    }
}
