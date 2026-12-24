@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.Redo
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.Prefs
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

    var value by remember { mutableStateOf(TextFieldValue("")) }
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
    val dirty = value.text != original
    // Editor options (persisted in Prefs): text size, line wrap, line numbers.
    val editorTextSize by Prefs.editorTextSize.collectAsState()
    val wrapLines by Prefs.editorWrap.collectAsState()
    val lineNumbers by Prefs.editorLineNumbers.collectAsState()
    // Find in text.
    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var matchIdx by remember { mutableIntStateOf(0) }
    var replaceWith by remember { mutableStateOf("") }
    // Undo / redo history: a snapshot of the field before each change. A quick burst of typing
    // (single characters within 700 ms) counts as one step.
    val undoStack = remember { mutableStateListOf<TextFieldValue>() }
    val redoStack = remember { mutableStateListOf<TextFieldValue>() }
    var lastTypingAt by remember { mutableLongStateOf(0L) }
    val needle = query.trim()
    val matches = remember(value.text, needle) { findMatches(value.text, needle) }
    // The current match can disappear or move when the text changes: keep its index valid.
    LaunchedEffect(matches) {
        if (matchIdx !in matches.indices) matchIdx = 0
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    val density = LocalDensity.current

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
                    value = TextFieldValue(decoded.text)
                    encoding = decoded.encoding
                    original = decoded.text
                    size = loaded.size.toLong()
                    paged = decoded.text.length > MAX_EDIT_CHARS
                    // A reloaded file starts with a fresh history.
                    undoStack.clear()
                    redoStack.clear()
                    lastTypingAt = 0L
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
        val content = value.text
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

    fun revealMatch(start: Int) {
        val lr = layout ?: return
        val clamped = start.coerceIn(0, value.text.length)
        val line = try {
            lr.getLineForOffset(clamped)
        } catch (e: Exception) {
            return
        }
        val margin = with(density) { 24.dp.toPx() }
        val top = lr.getLineTop(line)
        val bottom = lr.getLineBottom(line)
        val viewTop = vScroll.value.toFloat()
        val viewBottom = (vScroll.value + vScroll.viewportSize).toFloat()
        if (vScroll.viewportSize > 0 && (top < viewTop + margin || bottom > viewBottom - margin)) {
            val target = (top - margin).coerceAtLeast(0f).toInt()
            scope.launch { vScroll.animateScrollTo(target) }
        }
        if (!wrapLines) {
            val box = try {
                lr.getBoundingBox(clamped)
            } catch (e: Exception) {
                null
            }
            if (box != null && hScroll.viewportSize > 0) {
                val m = with(density) { 48.dp.toPx() }
                val viewLeft = hScroll.value
                val viewRight = viewLeft + hScroll.viewportSize
                if (box.left < viewLeft + m || box.right > viewRight - m) {
                    val target = (box.left - m).coerceAtLeast(0f).toInt()
                    scope.launch { hScroll.animateScrollTo(target) }
                }
            }
        }
    }

    fun gotoMatch(step: Int) {
        val ms = matches
        if (ms.isEmpty()) return
        val next = ((matchIdx + step) % ms.size + ms.size) % ms.size
        matchIdx = next
        val start = ms[next]
        val end = (start + needle.length).coerceAtMost(value.text.length)
        value = value.copy(selection = TextRange(start, end))
        revealMatch(start)
    }

    // A new search term selects and scrolls to its first match.
    LaunchedEffect(needle, searchOpen) {
        if (searchOpen && matches.isNotEmpty()) {
            matchIdx = 0
            val start = matches[0]
            value = value.copy(selection = TextRange(start, (start + needle.length).coerceAtMost(value.text.length)))
            revealMatch(start)
        }
    }

    fun pushUndo() {
        if (undoStack.size >= 100) undoStack.removeAt(0)
        undoStack.add(value)
        redoStack.clear()
        lastTypingAt = 0L
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        redoStack.add(value)
        value = undoStack.removeAt(undoStack.lastIndex)
        lastTypingAt = 0L
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        undoStack.add(value)
        value = redoStack.removeAt(redoStack.lastIndex)
        lastTypingAt = 0L
    }

    fun replaceCurrent() {
        val ms = matches
        if (ms.isEmpty()) return
        val s0 = value.text
        val start = ms[matchIdx.coerceIn(ms.indices)]
        val end = (start + needle.length).coerceAtMost(s0.length)
        val nv = s0.replaceRange(start, end, replaceWith)
        pushUndo()
        val pos = (start + replaceWith.length).coerceAtMost(nv.length)
        value = TextFieldValue(nv, TextRange(pos))
        val nm = findMatches(nv, needle)
        matchIdx = nm.indexOfFirst { it >= pos }.let { if (it < 0) 0 else it }
        revealMatch(nm.getOrNull(matchIdx) ?: pos)
    }

    fun replaceAll() {
        val ms = matches
        if (ms.isEmpty()) return
        val s0 = value.text
        val sb = StringBuilder(s0.length)
        var last = 0
        for (m in ms) {
            sb.append(s0, last, m)
            sb.append(replaceWith)
            last = (m + needle.length).coerceAtMost(s0.length)
        }
        sb.append(s0, last, s0.length)
        val n = ms.size
        pushUndo()
        value = TextFieldValue(sb.toString(), TextRange(0))
        matchIdx = 0
        scope.launch { snack.showSnackbar(Tr.t("Replaced") + " " + n) }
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
                    if (!paged && !binaryNotice) {
                        IconButton(onClick = { undo() }, enabled = undoStack.isNotEmpty()) {
                            Icon(Icons.AutoMirrored.Filled.Undo, Tr.t("Undo"))
                        }
                        IconButton(onClick = { redo() }, enabled = redoStack.isNotEmpty()) {
                            Icon(Icons.AutoMirrored.Filled.Redo, Tr.t("Redo"))
                        }
                    }
                    TextButton(onClick = { save() }, enabled = !paged && dirty && !saving) {
                        Text(if (saving) Tr.t("Saving…") else Tr.t("Save"))
                    }
                    MoreMenu { close ->
                        if (!paged && !binaryNotice) {
                            ActionMenuItem(Tr.t("Find in text"), Icons.Filled.Search) {
                                close()
                                searchOpen = true
                            }
                        }
                        if (!loading && error == null && !binaryNotice) {
                            ActionMenuItem(Tr.t("Print"), Icons.Filled.Print) {
                                close()
                                scope.launch {
                                    launchPrintText(context, path.name) { value.text }.onFailure { e ->
                                        snack.showSnackbar("Print failed: ${e.message ?: e::class.simpleName}")
                                    }
                                }
                            }
                        }
                        if (!paged && !binaryNotice) {
                            ToggleMenuItem(Tr.t("Wrap lines"), checked = wrapLines) {
                                close()
                                Prefs.setEditorWrap(context, !wrapLines)
                            }
                            ToggleMenuItem(Tr.t("Line numbers"), checked = lineNumbers) {
                                close()
                                Prefs.setEditorLineNumbers(context, !lineNumbers)
                            }
                            MenuHeading(Tr.t("Text size"))
                            for ((label, size) in EDITOR_SIZES) {
                                CheckMenuItem("${Tr.t(label)}  ($size)", checked = editorTextSize == size) {
                                    close()
                                    Prefs.setEditorTextSize(context, size)
                                }
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            val editing = !loading && error == null && !binaryNotice && !paged
            if (searchOpen && editing) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text(Tr.t("Find in text")) },
                            singleLine = true,
                            modifier = Modifier.weight(1f).padding(vertical = 4.dp),
                        )
                        Text(
                            if (matches.isEmpty()) "0/0" else "${matchIdx + 1}/${matches.size}",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                        IconButton(onClick = { gotoMatch(-1) }, enabled = matches.isNotEmpty()) {
                            Icon(Icons.Filled.KeyboardArrowUp, Tr.t("Previous match"))
                        }
                        IconButton(onClick = { gotoMatch(1) }, enabled = matches.isNotEmpty()) {
                            Icon(Icons.Filled.KeyboardArrowDown, Tr.t("Next match"))
                        }
                        IconButton(onClick = { searchOpen = false; query = "" }) {
                            Icon(Icons.Filled.Close, Tr.t("Close"))
                        }
                    }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = replaceWith,
                        onValueChange = { replaceWith = it },
                        placeholder = { Text(Tr.t("Replace with")) },
                        singleLine = true,
                        modifier = Modifier.weight(1f).padding(vertical = 4.dp),
                    )
                    TextButton(onClick = { replaceCurrent() }, enabled = matches.isNotEmpty()) {
                        Text(Tr.t("Replace"))
                    }
                    TextButton(onClick = { replaceAll() }, enabled = matches.isNotEmpty()) {
                        Text(Tr.t("Replace all"))
                    }
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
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
                    paged -> PagedTextView(value.text)
                    else -> {
                        val lineStarts = remember(value.text) {
                            buildList { add(0); for (i in value.text.indices) if (value.text[i] == '\n') add(i + 1) }
                        }
                        val gutterDp = if (lineNumbers) {
                            (lineStarts.size.toString().length * editorTextSize * 0.68f + 14f).dp
                        } else {
                            0.dp
                        }
                        val fontSize = editorTextSize.sp
                        val baseStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = fontSize,
                            lineHeight = (editorTextSize * 1.35f).sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        val highlight = remember(needle, matchIdx) {
                            highlightTransformation(needle, matchIdx)
                        }
                        val textModifier = Modifier
                            .fillMaxWidth()
                            .padding(start = gutterDp, end = 12.dp, top = 8.dp, bottom = 8.dp)
                            .then(if (wrapLines) Modifier else Modifier.horizontalScroll(hScroll))
                        Box(Modifier.fillMaxSize().imePadding().verticalScroll(vScroll)) {
                            Box(Modifier.fillMaxWidth()) {
                                BasicTextField(
                                    value = value,
                                    onValueChange = { nv ->
                                        val old = value
                                        if (nv.text != old.text) {
                                            val now = System.currentTimeMillis()
                                            val typing = now - lastTypingAt < 700 &&
                                                kotlin.math.abs(nv.text.length - old.text.length) <= 1
                                            if (!typing) {
                                                if (undoStack.size >= 100) undoStack.removeAt(0)
                                                undoStack.add(old)
                                            }
                                            redoStack.clear()
                                            lastTypingAt = now
                                        }
                                        value = nv
                                    },
                                    textStyle = baseStyle,
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    visualTransformation = highlight,
                                    onTextLayout = { layout = it },
                                    modifier = textModifier,
                                )
                                if (lineNumbers) {
                                    val lr = layout
                                    if (lr != null) {
                                        val gutterColor = MaterialTheme.colorScheme.onSurfaceVariant
                                        Canvas(
                                            Modifier
                                                .width(gutterDp)
                                                .height(with(density) { lr.size.height.toDp() } + 8.dp)
                                                .padding(top = 8.dp),
                                        ) {
                                            val paint = android.graphics.Paint().apply {
                                                color = gutterColor.toArgb()
                                                textSize = fontSize.toPx()
                                                textAlign = android.graphics.Paint.Align.RIGHT
                                                isAntiAlias = true
                                            }
                                            val right = this.size.width - 6.dp.toPx()
                                            lineStarts.forEachIndexed { idx, off ->
                                                val vline = try {
                                                    lr.getLineForOffset(off)
                                                } catch (e: Exception) {
                                                    0
                                                }
                                                val baseline = try {
                                                    lr.getLineBaseline(vline)
                                                } catch (e: Exception) {
                                                    0f
                                                }
                                                drawContext.canvas.nativeCanvas.drawText(
                                                    (idx + 1).toString(),
                                                    right,
                                                    baseline,
                                                    paint,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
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

/** Editor text-size choices shown in the menu: label (localised on use) and size in sp. */
private val EDITOR_SIZES = listOf("Small" to 12, "Medium" to 14, "Large" to 18, "Extra large" to 22)

/** Case-insensitive, non-overlapping match start offsets of [query] in [text]. */
internal fun findMatches(text: String, query: String): List<Int> {
    if (query.isEmpty() || text.isEmpty()) return emptyList()
    val out = ArrayList<Int>()
    val lowerText = text.lowercase()
    val lowerQuery = query.lowercase()
    if (lowerText.length == text.length && lowerQuery.length == query.length) {
        var from = 0
        while (true) {
            val i = lowerText.indexOf(lowerQuery, from)
            if (i < 0) break
            out += i
            from = i + lowerQuery.length
        }
        return out
    }
    var i = text.indexOf(query, 0, ignoreCase = true)
    while (i >= 0) {
        out += i
        i = text.indexOf(query, i + query.length, ignoreCase = true)
    }
    return out
}

/**
 * Colours every occurrence of [query] in the editor text; the occurrence with index [currentIndex]
 * (the one the find bar is on) gets a stronger highlight. The matches are recomputed from the text
 * being laid out, so an edit or a replace never points the highlight at a stale offset. Offset
 * mapping is unchanged, so editing is unaffected.
 */
private fun highlightTransformation(query: String, currentIndex: Int): VisualTransformation {
    if (query.isEmpty()) return VisualTransformation.None
    return object : VisualTransformation {
        override fun filter(text: AnnotatedString): TransformedText {
            val ms = findMatches(text.text, query)
            if (ms.isEmpty()) return TransformedText(text, OffsetMapping.Identity)
            val spans = ms.mapIndexed { i, start ->
                val end = (start + query.length).coerceAtMost(text.text.length)
                AnnotatedString.Range(
                    SpanStyle(background = if (i == currentIndex) Color(0x99FF9800) else Color(0x66FFEB3B)),
                    start,
                    end,
                )
            }
            return TransformedText(AnnotatedString(text.text, spans), OffsetMapping.Identity)
        }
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
