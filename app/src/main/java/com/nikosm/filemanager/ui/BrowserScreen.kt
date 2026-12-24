@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.data.CopyProgress
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import com.nikosm.filemanager.i18n.Tr

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.AddToHomeScreen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.ClipEntry
import com.nikosm.filemanager.data.Compressor
import com.nikosm.filemanager.data.FileClipboard
import com.nikosm.filemanager.data.CopyConflict
import com.nikosm.filemanager.data.FileCopier
import com.nikosm.filemanager.data.FsSessions
import com.nikosm.filemanager.data.PinnedHostKeys
import com.nikosm.filemanager.data.Trash
import com.nikosm.filemanager.data.FsFactory
import android.content.ComponentName
import com.nikosm.filemanager.data.Prefs
import com.nikosm.filemanager.data.ViewMode
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsException
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.FsStat
import com.nikosm.filemanager.fs.WriteMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SortBy(val label: String) {
    NAME(Tr.t("Name")),
    SIZE(Tr.t("Size")),
    DATE(Tr.t("Modified")),
    TYPE(Tr.t("Type")),
}

/**
 * The browser: one folder of one storage. Works identically over SMB, SFTP and the app's own files,
 * because all it knows is [Fs].
 */
@Composable
fun BrowserScreen(
    storageId: String,
    path: FsPath,
    onNavigate: (FsPath) -> Unit,
    onExit: () -> Unit,
    onPlay: (FsPath, Boolean) -> Unit,
    onOpenImage: (FsPath) -> Unit,
    onOpenText: (FsPath) -> Unit,
    onOpenPdf: (FsPath) -> Unit,
    onOpenArchive: (FsPath) -> Unit,
    onInstall: (FsPath) -> Unit,
    tabStrip: @Composable () -> Unit = {},
    onVaultTrash: (() -> Unit)? = null,
    onAddFromStorage: (() -> Unit)? = null,
    onAddToVault: ((List<FsPath>) -> Unit)? = null,
    onMoveToVault: ((FsPath) -> Unit)? = null,
    onCopyFinished: ((CopyProgress) -> Unit)? = null,
    onMoveOutOfVault: ((FsPath) -> Unit)? = null,
    refreshKey: Int = 0,
) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val isSharedStorage = storageId == FsFactory.STORAGE_LOCAL
    var granted by remember { mutableStateOf(FsFactory.hasSharedAccess()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) granted = FsFactory.hasSharedAccess()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val needsPermission = isSharedStorage && !granted
    val storage = remember(storageId) {
        if (storageId == FsFactory.STORAGE_LOCAL || storageId == FsFactory.STORAGE_APP_FILES) null else store.storage(storageId)
    }
    val rootLabel = storageLabel(context, storageId)
    val rootEnabled by Prefs.rootEnabled.collectAsState()
    val readOnlyStorage = storageId == FsFactory.STORAGE_SYSTEM && !rootEnabled
    val fs: Fs? = remember(storageId, granted, rootEnabled) { FsFactory.resolve(context, store, storageId) }

    var entries by remember { mutableStateOf<List<FsStat>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    val viewMode by Prefs.viewMode.collectAsState()
    var sort by remember { mutableStateOf(SortBy.NAME) }
    var ascending by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf(setOf<FsPath>()) }
    var newFolderOpen by remember { mutableStateOf(false) }
    var newTextOpen by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<List<FsPath>?>(null) }
    var menuPath by remember { mutableStateOf<FsPath?>(null) }
    // One long archive operation at a time: its banner text ("Compressing x…" / "Extracting x…").
    var busy by remember { mutableStateOf<String?>(null) }
    var compressAsk by remember { mutableStateOf<List<FsPath>?>(null) }
    var bookmarksTick by remember { mutableIntStateOf(0) }
    var renameTarget by remember { mutableStateOf<FsPath?>(null) }
    var detailsTarget by remember { mutableStateOf<FsPath?>(null) }
    var openWithDialog by remember { mutableStateOf<OpenWithRequest?>(null) }
    var openWithTick by remember { mutableIntStateOf(0) }
    // Scroll position per folder: leaving a folder listing (loading/empty state, or going into a
    // subfolder and coming back) and returning puts the list back where it was.
    val listStates = remember(storageId) { HashMap<String, LazyListState>() }
    val gridStates = remember(storageId) { HashMap<String, LazyGridState>() }
    val listKey = path.toString()
    val pathRef = rememberUpdatedState(path)
    val keyRef = rememberUpdatedState(listKey)
    val scrollKey = BrowserScroll.key(storageId, path)
    // A state created after the browser was closed for a file viewer/editor starts at the
    // position BrowserScroll kept for this folder, so coming back is where the user left it.
    val listState = listStates.getOrPut(listKey) {
        val p = BrowserScroll.list(scrollKey)
        LazyListState(p?.index ?: 0, p?.offset ?: 0)
    }
    val gridState = gridStates.getOrPut(listKey) {
        val p = BrowserScroll.grid(scrollKey)
        LazyGridState(p?.index ?: 0, p?.offset ?: 0)
    }
    LaunchedEffect(listState, scrollKey) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (i, o) -> BrowserScroll.saveList(scrollKey, i, o) }
    }
    LaunchedEffect(gridState, scrollKey) {
        snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
            .collect { (i, o) -> BrowserScroll.saveGrid(scrollKey, i, o) }
    }
    // Also on the way out: the last position is kept even if the collector had not run yet.
    DisposableEffect(listState, scrollKey) {
        onDispose { BrowserScroll.saveList(scrollKey, listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) }
    }
    DisposableEffect(gridState, scrollKey) {
        onDispose { BrowserScroll.saveGrid(scrollKey, gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset) }
    }
    // Which folder the current [entries] belong to: a list is never drawn with the previous
    // folder's entries under the new path — that would clamp its remembered scroll to the top.
    var loadedPath by remember(storageId) { mutableStateOf<String?>(null) }
    val showHidden by Prefs.showHidden.collectAsState()
    val useTrash by Prefs.useTrash.collectAsState()
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val clip = FileClipboard.items
    // Pull-to-refresh: re-lists this folder without blanking the list (loading=true would swap in
    // the full-screen spinner). The pull gesture only fires when the list is scrolled to the top.
    var refreshing by remember(storageId) { mutableStateOf(false) }
    fun refreshFromPull() {
        val f = fs ?: return
        if (refreshing) return
        refreshing = true
        val wantedPath = path
        val wantedKey = listKey
        val pathNow = pathRef
        val keyNow = keyRef
        scope.launch {
            try {
                val list = withContext(Dispatchers.IO) { f.list(wantedPath) }
                // The user may have opened another folder while the refresh was in flight:
                // its listing must not be overwritten with this folder's entries.
                if (pathNow.value == wantedPath && keyNow.value == wantedKey) {
                    entries = list
                    loadedPath = wantedKey
                    error = null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                snack.showSnackbar(Tr.t("Could not refresh this folder:") + " " + (e.message ?: e::class.simpleName))
            } finally {
                refreshing = false
            }
        }
    }
    // Long operations on the screen's scope: leaving the browser cancels them and a .part is removed.
    fun compressEntries(sources: List<FsPath>, wantedName: String?) {
        if (busy != null || sources.isEmpty()) return
        val label = if (sources.size == 1) sources[0].name else "${sources.size} items"
        busy = "Compressing $label…"
        scope.launch {
            val outcome = runCatching { Compressor.zip(context, storageId, sources, wantedName) }
            outcome.onSuccess { r ->
                reload++
                busy = null
                snack.showSnackbar(
                    "Compressed $label → ${r.archive.name} (${r.files} file${if (r.files == 1) "" else "s"}, ${formatBytes(r.bytes)})",
                )
            }.onFailure { e ->
                busy = null
                if (e is CancellationException) throw e
                snack.showSnackbar("Compress failed: ${e.message ?: e::class.simpleName}")
            }
        }
    }

    fun extractEntry(target: FsPath) {
        if (busy != null) return
        val f = fs
        if (f == null) {
            scope.launch { snack.showSnackbar(Tr.t("Storage not available")) }
            return
        }
        busy = "Extracting ${target.name}…"
        scope.launch {
            val outcome = runCatching { extractArchive(f, target, context.cacheDir) { } }
            outcome.onSuccess { msg ->
                reload++
                busy = null
                snack.showSnackbar(msg)
            }.onFailure { e ->
                busy = null
                if (e is CancellationException) throw e
                snack.showSnackbar("Extract failed: ${e.message ?: e::class.simpleName}")
            }
        }
    }
    val copyState by FileCopier.state.collectAsState()
    val copyHidden by FileCopier.hidden.collectAsState()
    var pasteClashes by remember { mutableStateOf<List<ClipEntry>?>(null) }

    // Selection never carries over to another folder or tab; the filter resets on a tab switch.
    LaunchedEffect(storageId, path) { selected = emptySet() }
    LaunchedEffect(storageId) {
        query = ""
        searchOpen = false
    }

    // A finished copy refreshes this listing and reports the outcome. The snackbar is shown
    // before clearing the state: clearing changes the effect key and would cancel it.
    LaunchedEffect(copyState) {
        val cs = copyState
        if (cs != null && !cs.running) {
            reload++
            if (cs.clearClip) FileClipboard.clear()
            onCopyFinished?.invoke(cs)
            val msg = cs.finished ?: Tr.t("Copy finished")
            snack.showSnackbar(msg)
            FileCopier.clear()
        }
    }

    LaunchedEffect(fs, path, reload, needsPermission, refreshKey) {
        if (needsPermission) {
            entries = emptyList()
            error = null
            loading = false
            return@LaunchedEffect
        }
        if (fs == null) {
            loading = false
            error = Tr.t("Storage not found")
            return@LaunchedEffect
        }
        loading = true
        error = null
        try {
            entries = fs.list(path)
            loadedPath = listKey
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e::class.simpleName ?: "error"
        } finally {
            loading = false
        }
    }

    val comparator: Comparator<FsStat> = when (sort) {
        SortBy.NAME -> compareBy { it.path.name.lowercase() }
        SortBy.SIZE -> compareBy { it.size }
        SortBy.DATE -> compareBy { it.mtimeMillis }
        SortBy.TYPE -> compareBy { it.path.name.substringAfterLast('.', "").lowercase() }
    }
    // Sorted/filtered once per list or option change, not on every recomposition (selection
    // taps, banner updates …): a folder with thousands of entries must stay smooth.
    val shown = remember(entries, showHidden, query, sort, ascending) {
        entries
            .filter { showHidden || !it.path.name.startsWith(".") }
            .filter { query.isBlank() || it.path.name.contains(query.trim(), ignoreCase = true) }
            .sortedWith(compareBy<FsStat> { !it.isDirectory }.then(if (ascending) comparator else comparator.reversed()))
    }

    val cutHere: Set<FsPath> = if (FileClipboard.cut && clip.isNotEmpty()) {
        clip.filter { it.storageId == storageId }.map { it.path }.toSet()
    } else {
        emptySet()
    }

    fun toggle(entry: FsStat) {
        selected = if (entry.path in selected) selected - entry.path else selected + entry.path
    }

    /** Opens the file with the app remembered for its extension, or shows the app chooser. */
    fun openWithEntry(entry: FsStat, ask: Boolean = false) {
        val name = entry.path.name
        val ext = extensionOf(name)
        scope.launch {
            val apps = withContext(Dispatchers.IO) { openWithApps(context, name) }
            if (!ask) {
                val saved = Prefs.openWithDefault(context, ext)?.let { ComponentName.unflattenFromString(it) }
                val target = saved?.let { c ->
                    apps.firstOrNull { it.component == c }
                        // An app can answer with a different activity alias between lookups; the
                        // same package is the same app, so keep the choice and refresh the alias.
                        ?: apps.firstOrNull { it.component.packageName == c.packageName }
                }
                if (target != null) {
                    if (saved != null && target.component != saved) {
                        Prefs.setOpenWithDefault(context, ext, target.component.flattenToString(), target.label)
                        openWithTick++
                    }
                    launchOpenWithApp(context, storageId, entry.path, target).onFailure { e ->
                        snack.showSnackbar("Open with failed: ${e.message ?: e::class.simpleName}")
                    }
                    return@launch
                }
                if (saved != null) {
                    // The remembered app is gone (uninstalled): forget it and ask again.
                    Prefs.setOpenWithDefault(context, ext, null)
                    openWithTick++
                }
            }
            openWithDialog = OpenWithRequest(entry.path, apps)
        }
    }

    /** Opens [path] by its name or, when the name says nothing, by the kind sniffed from its bytes. */
    fun dispatchOpen(name: String, path: FsPath, kind: SniffKind?): Boolean {
        when {
            isApkPackage(name) -> onInstall(path)
            isVideo(name) || kind == SniffKind.VIDEO -> onPlay(path, true)
            isImage(name) || kind == SniffKind.IMAGE -> onOpenImage(path)
            isMedia(name) || kind == SniffKind.AUDIO -> onPlay(path, false)
            isPdf(name) || kind == SniffKind.PDF -> onOpenPdf(path)
            isArchive(name) || kind == SniffKind.ARCHIVE -> onOpenArchive(path)
            isText(name) || kind == SniffKind.TEXT -> onOpenText(path)
            else -> return false
        }
        return true
    }

    fun openEntry(entry: FsStat) {
        if (selected.isNotEmpty()) {
            toggle(entry)
            return
        }
        if (entry.isDirectory) {
            onNavigate(entry.path)
        } else if (onAddToVault != null) {
            // Add-to-vault picker: a single tap on a file adds it (folders still browse on tap).
            selected = emptySet()
            onAddToVault(listOf(entry.path))
        } else {
            val name = entry.path.name
            // Office files (docx/xlsx/pptx/odt/ods/…) are ZIP containers: hand them to an installed
            // office app instead of letting the sniffer route them to the archive viewer.
            if (isOfficeDoc(name)) {
                openWithEntry(entry)
                return
            }
            // ".ts" is both MPEG-TS video and TypeScript source: let the content decide.
            if (extensionOf(name) == "ts") {
                scope.launch {
                    val f = fs
                    val kind = if (f != null) withContext(Dispatchers.IO) { Sniff.kind(f, entry.path) } else null
                    if (kind == SniffKind.TEXT) {
                        onOpenText(entry.path)
                    } else if (!dispatchOpen(name, entry.path, null)) {
                        openWithEntry(entry)
                    }
                }
                return
            }
            if (dispatchOpen(name, entry.path, null)) return
            // No known extension: look at the first bytes and open it as what it really is
            // (an MP4 with no ".mp4", a renamed 7z, a text file with a random extension, …).
            scope.launch {
                val f = fs
                val kind = if (f != null) withContext(Dispatchers.IO) { Sniff.kind(f, entry.path) } else null
                if (!dispatchOpen(name, entry.path, kind)) openWithEntry(entry)
            }
        }
    }

    // Remote storages have no Trash: deleting there is permanent (as in every other manager).
    val canTrash = useTrash &&
        (storageId == FsFactory.STORAGE_LOCAL || storageId == FsFactory.STORAGE_APP_FILES || storageId.startsWith("volume:"))

    fun renameEntry(from: FsPath, newName: String) {
        val trimmed = newName.trim()
        if (!isValidEntryName(trimmed)) {
            scope.launch { snack.showSnackbar(Tr.t("Invalid name — cannot be empty, '.' or '..', or contain / or \\")) }
            return
        }
        val parent = from.parent ?: return
        if (trimmed.isEmpty() || trimmed == from.name) return
        scope.launch {
            val failure = try {
                withContext(Dispatchers.IO) { fs?.rename(from, parent.child(trimmed), replace = false) }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: e::class.simpleName ?: "failed"
            }
            if (failure != null) {
                snack.showSnackbar("Could not rename: $failure")
            } else {
                reload++
            }
        }
    }

    val bookmarkHere = remember(storageId, path, bookmarksTick) {
        store.bookmarks().firstOrNull { it.storageId == storageId && it.path == path }
    }

    fun copyChosen(chosen: List<FsStat>, cut: Boolean) {
        val picked = chosen.map { ClipEntry(storageId, it.path) }
        if (picked.isEmpty()) return
        FileClipboard.put(picked, cut = cut)
        selected = emptySet()
        scope.launch {
            snack.showSnackbar(
                if (cut) "Cut ${picked.size} item(s) — switch tab and Paste to move"
                else "Copied ${picked.size} item(s) — switch tab and Paste",
            )
        }
    }

    fun shareChosen(chosen: List<FsStat>) {
        val files = chosen.filter { !it.isDirectory }.map { it.path }
        val skipped = chosen.size - files.size
        if (files.isEmpty()) {
            scope.launch { snack.showSnackbar(Tr.t("Folders cannot be shared")) }
            return
        }
        if (skipped > 0) {
            scope.launch { snack.showSnackbar("$skipped folder(s) skipped — only files can be shared") }
        }
        scope.launch {
            launchShare(context, storageId, files).onFailure { e ->
                snack.showSnackbar("Share failed: ${e.message ?: e::class.simpleName}")
            }
        }
    }

    fun addHomeEntry(entry: FsStat) {
        if (!pinFileShortcut(context, storageId, entry.path)) {
            scope.launch { snack.showSnackbar(Tr.t("Launcher does not support pinned shortcuts")) }
        }
    }

    fun deletePermanently(targets: List<FsPath>) {
        scope.launch {
            var failures = 0
            for (target in targets) {
                try {
                    withContext(Dispatchers.IO) { fs?.delete(target, recursive = true) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("FileManager", "delete failed: $target", e)
                    failures++
                }
            }
            reload++
            if (failures > 0) snack.showSnackbar("$failures of ${targets.size} could not be deleted")
        }
    }

    fun moveToTrash(targets: List<FsPath>) {
        scope.launch {
            val result = Trash.move(context, storageId, rootLabel, targets)
            reload++
            result
                .onSuccess { moved -> if (moved > 0) snack.showSnackbar("Moved $moved item(s) to Trash") }
                .onFailure { e -> snack.showSnackbar("Could not move to Trash: ${e.message ?: e::class.simpleName}") }
        }
    }

    // System Back: leave selection, then climb one folder, and only at the storage root leave
    // the browser for Home.
    BackHandler {
        if (selected.isNotEmpty()) {
            selected = emptySet()
        } else {
            val parent = path.parent
            if (parent != null) onNavigate(parent) else onExit()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            Column(Modifier.statusBarsPadding()) {
            tabStrip()
            TopAppBar(
                windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
                title = {
                    // The folder is shown by the breadcrumb row below; the bar carries only the
                    // selection count while selecting.
                    if (selected.isNotEmpty()) {
                        SelectionTitle(selected.size)
                    }
                },
                navigationIcon = {
                    SelectionNavIcon(
                        selecting = selected.isNotEmpty(),
                        onBack = {
                            val parent = path.parent
                            if (parent != null) onNavigate(parent) else onExit()
                        },
                        onCloseSelection = { selected = emptySet() },
                    )
                },
                actions = {
                    if (selected.isNotEmpty()) {
                        val chosen = entries.filter { it.path in selected }
                        val single = selected.size == 1
                        SelectionActions(
                            onShare = { shareChosen(chosen) },
                            onCopy = { copyChosen(chosen, cut = false) },
                            onCut = { copyChosen(chosen, cut = true) },
                            onDelete = { pendingDelete = selected.toList() },
                            canModify = !readOnlyStorage,
                            more = { close ->
                                if (onAddToVault != null) {
                                    ActionMenuItem(Tr.t("Add to vault"), Icons.Filled.Lock) {
                                        close()
                                        onAddToVault(selected.toList())
                                        selected = emptySet()
                                    }
                                    HorizontalDivider()
                                }
                                if (shown.isNotEmpty()) {
                                    ActionMenuItem(Tr.t("Select all"), Icons.Filled.SelectAll) {
                                        close()
                                        selected = shown.map { it.path }.toSet()
                                    }
                                    HorizontalDivider()
                                }
                                if (!readOnlyStorage) {
                                    ActionMenuItem(Tr.t("Compress (zip)"), Icons.Filled.Archive) {
                                        close()
                                        compressAsk = chosen.map { it.path }
                                    }
                                }
                                if (single && chosen.any { !it.isDirectory }) {
                                    HorizontalDivider()
                                    ActionMenuItem(Tr.t("Open with")) {
                                        close()
                                        chosen.firstOrNull { !it.isDirectory }?.let { openWithEntry(it) }
                                    }
                                }
                                if (single) {
                                    ActionMenuItem(Tr.t("Add to home screen")) {
                                        close()
                                        chosen.firstOrNull()?.let { addHomeEntry(it) }
                                    }
                                }
                            },
                        )
                    } else {
                        if (clip.isNotEmpty() && !readOnlyStorage) {
                            IconButton(
                                enabled = copyState?.running != true,
                                onClick = {
                                    val items = clip.toList()
                                    val moving = FileClipboard.cut
                                    val targetStorage = storageId
                                    val targetDir = path
                                    val destFs = fs
                                    scope.launch {
                                        // Ask before overwriting: a clash is a name already present in the target folder.
                                        val clashes = withContext(Dispatchers.IO) {
                                            items.filter { e ->
                                                if (moving && e.storageId == targetStorage && e.path.parent == targetDir) {
                                                    false
                                                } else if (destFs == null) {
                                                    false
                                                } else {
                                                    try {
                                                        destFs.stat(targetDir.child(e.path.name))
                                                        true
                                                    } catch (ex: CancellationException) {
                                                        throw ex
                                                    } catch (ex: FsException.NotFound) {
                                                        false
                                                    } catch (ex: Exception) {
                                                        true
                                                    }
                                                }
                                            }
                                        }
                                        if (clashes.isEmpty()) {
                                            FileCopier.start(context, items, targetStorage, targetDir, move = moving)
                                        } else {
                                            pasteClashes = clashes
                                        }
                                    }
                                },
                            ) { Icon(Icons.Filled.ContentPaste, "Paste ${clip.size}") }
                        }
                        if (storageId == FsFactory.STORAGE_VAULT) {
                            IconButton(onClick = onExit) { Icon(Icons.Filled.Lock, Tr.t("Lock vault now")) }
                        }
                        IconButton({
                            searchOpen = !searchOpen
                            if (!searchOpen) query = ""
                        }) { Icon(Icons.Filled.Search, Tr.t("Search")) }
                        ViewModeButton(viewMode) { Prefs.setViewMode(context, it) }
                        IconButton({ reload++ }) { Icon(Icons.Filled.Refresh, Tr.t("Refresh")) }
                        MoreMenu { close ->
                            if (storageId == FsFactory.STORAGE_VAULT && onVaultTrash != null) {
                                ActionMenuItem(Tr.t("Vault trash"), Icons.Filled.Delete) {
                                    close()
                                    onVaultTrash()
                                }
                                HorizontalDivider()
                            }
                            MenuHeading(Tr.t("Sort"))
                            SortBy.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option.label + if (option == sort) (if (ascending) "  ↑" else "  ↓") else "") },
                                    onClick = {
                                        if (sort == option) ascending = !ascending else {
                                            sort = option
                                            ascending = true
                                        }
                                        close()
                                    },
                                )
                            }
                            HorizontalDivider()
                            ToggleMenuItem(Tr.t("Show hidden files"), showHidden) {
                                Prefs.setShowHidden(context, !showHidden)
                            }
                            HorizontalDivider()
                            if (shown.isNotEmpty()) {
                                ActionMenuItem(Tr.t("Select all"), Icons.Filled.SelectAll) {
                                    close()
                                    selected = shown.map { it.path }.toSet()
                                }
                                HorizontalDivider()
                            }
                            ActionMenuItem(if (bookmarkHere != null) Tr.t("Remove bookmark") else Tr.t("Bookmark this folder")) {
                                close()
                                val had = bookmarkHere
                                if (had != null) {
                                    store.deleteBookmark(had.id)
                                } else {
                                    store.addBookmark(if (path.isRoot) rootLabel else path.name, storageId, path)
                                }
                                bookmarksTick++
                                scope.launch {
                                    snack.showSnackbar(if (had != null) Tr.t("Bookmark removed") else Tr.t("Bookmarked this folder"))
                                }
                            }
                            HorizontalDivider()
                            ToggleMenuItem(Tr.t("Move deleted items to Trash"), useTrash) {
                                Prefs.setUseTrash(context, !useTrash)
                            }
                        }
                    }
                },
            )
            }
        },
        floatingActionButton = {
            if (selected.isEmpty() && !readOnlyStorage) {
                var fabMenu by remember { mutableStateOf(false) }
                Box {
                    FloatingActionButton(onClick = { fabMenu = true }) {
                        Icon(Icons.Filled.CreateNewFolder, Tr.t("New folder"))
                    }
                    DropdownMenu(fabMenu, onDismissRequest = { fabMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(Tr.t("New folder")) },
                            leadingIcon = { Icon(Icons.Filled.CreateNewFolder, null) },
                            onClick = {
                                fabMenu = false
                                newFolderOpen = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(Tr.t("New text file")) },
                            leadingIcon = { Icon(Icons.Filled.NoteAdd, null) },
                            onClick = {
                                fabMenu = false
                                newTextOpen = true
                            },
                        )
                        if (storageId == FsFactory.STORAGE_VAULT && onAddFromStorage != null) {
                            DropdownMenuItem(
                                text = { Text(Tr.t("Add items")) },
                                leadingIcon = { Icon(Icons.Filled.Add, null) },
                                onClick = {
                                    fabMenu = false
                                    onAddFromStorage()
                                },
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Breadcrumbs(path, rootLabel, onNavigate)
            busy?.let { label ->
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
            if (!copyHidden) copyState?.let { cs ->
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        if (cs.running) {
                            // Name alone on the first line (ellipsized if long); bytes and speed on
                            // their own line so a long file name can never push the speed out of view.
                            Text(
                                "Copying ${cs.currentName.ifEmpty { "…" }}",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val speed = formatSpeed(cs.speedBytesPerSec)
                            val info = buildString {
                                if (cs.totalBytes > 0) append("${formatBytes(cs.doneBytes)} / ${formatBytes(cs.totalBytes)}")
                                if (speed.isNotEmpty()) {
                                    if (isNotEmpty()) append(" · ")
                                    append(speed)
                                }
                            }
                            if (info.isNotEmpty()) {
                                Text(
                                    info,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }
                        } else {
                            Text(
                                cs.finished ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (cs.running) {
                            val frac = if (cs.totalBytes > 0) {
                                (cs.doneBytes.toFloat() / cs.totalBytes).coerceIn(0f, 1f)
                            } else 0f
                            LinearProgressIndicator(
                                progress = { frac },
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { FileCopier.hide() }) { Text(Tr.t("Hide")) }
                                TextButton(onClick = { FileCopier.cancel() }) { Text(Tr.t("Cancel")) }
                            }
                        }
                    }
                }
            }
            if (searchOpen) {
                OutlinedTextField(
                    query,
                    { query = it },
                    placeholder = { Text(Tr.t("Filter this folder")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
            androidx.compose.material3.pulltorefresh.PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = { refreshFromPull() },
                modifier = Modifier.fillMaxSize(),
            ) {
                when {
                    needsPermission -> PermissionPanel { FsFactory.openAllFilesSettings(context) }
                    loading || loadedPath != listKey -> LoadingState()
                    error != null -> {
                        val err = error.orEmpty()
                        if (err.contains("HOST_KEY_CHANGED")) {
                            ErrorState(
                                title = "This server's host key changed",
                                message = "The SSH key ${storage?.host ?: "this server"} presents now is different from the one saved when you first connected. " +
                                    "That can happen after the server is reinstalled or replaced — or it can mean someone is intercepting the connection. " +
                                    "Only trust the new key if you expect this change.",
                                actions = {
                                    Button(onClick = {
                                        val s = storage
                                        if (s != null) {
                                            PinnedHostKeys.forget(context, s.host, s.port)
                                            FsSessions.evict(storageId)
                                            reload++
                                        }
                                    }) { Text(Tr.t("Trust the new key")) }
                                    TextButton({ reload++ }) { Text(Tr.t("Retry")) }
                                },
                            )
                        } else {
                            ErrorState(title = Tr.t("Could not read this folder"), message = err, onRetry = { reload++ })
                        }
                    }

                    shown.isEmpty() -> BoxWithConstraints(Modifier.fillMaxSize()) {
                        // Inside a vertical scroll with no overflow: a non-scrollable empty state
                        // would swallow the pull gesture, so an empty folder could not refresh.
                        val viewportHeight = maxHeight
                        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            Box(Modifier.fillMaxWidth().height(viewportHeight)) {
                                EmptyState(
                                    title = if (query.isNotBlank()) "No file matches \"${query.trim()}\"" else Tr.t("This folder is empty"),
                                    icon = if (query.isNotBlank()) Icons.Filled.SearchOff else Icons.Filled.FolderOpen,
                                )
                            }
                        }
                    }

                    viewMode == ViewMode.GRID3 || viewMode == ViewMode.GRID4 -> LazyVerticalGrid(
                        columns = GridCells.Fixed(if (viewMode == ViewMode.GRID3) 3 else 4),
                        state = gridState,
                        contentPadding = PaddingValues(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(shown, key = { it.path.toString() }) { entry ->
                            Box {
                                GridEntry(
                                    storageId = storageId,
                                    entry = entry,
                                    selected = entry.path in selected,
                                    dimmed = entry.path in cutHere,
                                    onClick = { openEntry(entry) },
                                    onLongSelect = {
                                    if (selected.isEmpty()) selected = setOf(entry.path) else toggle(entry)
                                },
                                onLongMenu = { menuPath = entry.path },
                                )
                                EntryActionMenu(
                                    entry = entry,
                                    expanded = menuPath == entry.path,
                                    readOnly = readOnlyStorage,
                                    onDismiss = { if (menuPath == entry.path) menuPath = null },
                                    onOpenWith = { menuPath = null; openWithEntry(entry) },
                                    onInstall = if (!entry.isDirectory && isApkPackage(entry.path.name)) ({ menuPath = null; onInstall(entry.path) }) else null,
                                    onOpenWithAsk = { menuPath = null; openWithEntry(entry, ask = true) },
                                    openWithTick = openWithTick,
                                    onShare = { menuPath = null; shareChosen(listOf(entry)) },
                                    onPrint = {
                                        menuPath = null
                                        scope.launch {
                                            launchPrint(context, storageId, entry.path).onFailure { e ->
                                                snack.showSnackbar("Print failed: ${e.message ?: e::class.simpleName}")
                                            }
                                        }
                                    },
                                    onCopy = { menuPath = null; copyChosen(listOf(entry), cut = false) },
                                    onCut = { menuPath = null; copyChosen(listOf(entry), cut = true) },
                                    onMoveToVault = if (onMoveToVault != null) ({ menuPath = null; onMoveToVault(entry.path) }) else null,
                                    onMoveOutOfVault = if (onMoveOutOfVault != null) ({ menuPath = null; onMoveOutOfVault(entry.path) }) else null,
                                    onCompress = { menuPath = null; compressEntries(listOf(entry.path), null) },
                                    onExtract = { menuPath = null; extractEntry(entry.path) },
                                    onRename = { menuPath = null; renameTarget = entry.path },
                                    onDetails = { menuPath = null; detailsTarget = entry.path },
                                    onDelete = { menuPath = null; pendingDelete = listOf(entry.path) },
                                    onSelect = { menuPath = null; selected = setOf(entry.path) },
                                    onAddHome = { menuPath = null; addHomeEntry(entry) },
                                )
                            }
                        }
                    }

                    else -> LazyColumn(Modifier.fillMaxSize(), state = listState) {
                        items(shown, key = { it.path.toString() }) { entry ->
                            Box {
                                if (viewMode == ViewMode.LIST) {
                                    CompactListEntry(
                                        storageId = storageId,
                                        entry = entry,
                                        selected = entry.path in selected,
                                        dimmed = entry.path in cutHere,
                                        onClick = { openEntry(entry) },
                                        onLongSelect = {
                                            if (selected.isEmpty()) selected = setOf(entry.path) else toggle(entry)
                                        },
                                        onLongMenu = { menuPath = entry.path },
                                    )
                                } else {
                                ListEntry(
                                    storageId = storageId,
                                    entry = entry,
                                    selected = entry.path in selected,
                                    dimmed = entry.path in cutHere,
                                    onClick = { openEntry(entry) },
                                    onLongSelect = {
                                    if (selected.isEmpty()) selected = setOf(entry.path) else toggle(entry)
                                },
                                onLongMenu = { menuPath = entry.path },
                                )
                                }
                                EntryActionMenu(
                                    entry = entry,
                                    expanded = menuPath == entry.path,
                                    readOnly = readOnlyStorage,
                                    onDismiss = { if (menuPath == entry.path) menuPath = null },
                                    onOpenWith = { menuPath = null; openWithEntry(entry) },
                                    onInstall = if (!entry.isDirectory && isApkPackage(entry.path.name)) ({ menuPath = null; onInstall(entry.path) }) else null,
                                    onOpenWithAsk = { menuPath = null; openWithEntry(entry, ask = true) },
                                    openWithTick = openWithTick,
                                    onShare = { menuPath = null; shareChosen(listOf(entry)) },
                                    onPrint = {
                                        menuPath = null
                                        scope.launch {
                                            launchPrint(context, storageId, entry.path).onFailure { e ->
                                                snack.showSnackbar("Print failed: ${e.message ?: e::class.simpleName}")
                                            }
                                        }
                                    },
                                    onCopy = { menuPath = null; copyChosen(listOf(entry), cut = false) },
                                    onCut = { menuPath = null; copyChosen(listOf(entry), cut = true) },
                                    onMoveToVault = if (onMoveToVault != null) ({ menuPath = null; onMoveToVault(entry.path) }) else null,
                                    onMoveOutOfVault = if (onMoveOutOfVault != null) ({ menuPath = null; onMoveOutOfVault(entry.path) }) else null,
                                    onCompress = { menuPath = null; compressEntries(listOf(entry.path), null) },
                                    onExtract = { menuPath = null; extractEntry(entry.path) },
                                    onRename = { menuPath = null; renameTarget = entry.path },
                                    onDetails = { menuPath = null; detailsTarget = entry.path },
                                    onDelete = { menuPath = null; pendingDelete = listOf(entry.path) },
                                    onSelect = { menuPath = null; selected = setOf(entry.path) },
                                    onAddHome = { menuPath = null; addHomeEntry(entry) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (newTextOpen) {
        var textName by remember { mutableStateOf(Tr.t("New text file.txt")) }
        AlertDialog(
            onDismissRequest = { newTextOpen = false },
            title = { Text(Tr.t("New text file")) },
            text = {
                OutlinedTextField(
                    textName,
                    { textName = it },
                    label = { Text(Tr.t("Name")) },
                    supportingText = { Text(Tr.t("Opened in the editor right away — add an extension like .txt if you want one")) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = isValidEntryName(textName),
                    onClick = {
                        // The name is used exactly as typed: "example" creates "example", not "example.txt".
                        val target = textName.trim()
                        newTextOpen = false
                        scope.launch {
                            val failure = try {
                                withContext(Dispatchers.IO) {
                                    val f = fs
                                    if (f == null) {
                                        Tr.t("Storage not available")
                                    } else {
                                        val dst = path.child(target)
                                        val exists = try {
                                            f.stat(dst)
                                            true
                                        } catch (e: FsException.NotFound) {
                                            false
                                        }
                                        if (exists) {
                                            "A file or folder named $target already exists"
                                        } else {
                                            f.openWrite(dst, WriteMode.Truncate).use { }
                                            null
                                        }
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                e.message ?: e::class.simpleName
                            }
                            if (failure != null) {
                                snack.showSnackbar("Could not create file: $failure")
                            } else {
                                reload++
                                onOpenText(path.child(target))
                            }
                        }
                    },
                ) { Text(Tr.t("Create")) }
            },
            dismissButton = { TextButton({ newTextOpen = false }) { Text(Tr.t("Cancel")) } },
        )
    }

    if (newFolderOpen) {
        var folderName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { newFolderOpen = false },
            title = { Text(Tr.t("New folder")) },
            text = { OutlinedTextField(folderName, { folderName = it }, label = { Text(Tr.t("Name")) }, singleLine = true) },
            confirmButton = {
                TextButton(
                    enabled = isValidEntryName(folderName),
                    onClick = {
                        val target = folderName.trim()
                        newFolderOpen = false
                        scope.launch {
                            val failure = try {
                                withContext(Dispatchers.IO) { fs?.createDirectory(path.child(target)) }
                                null
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                e.message ?: "failed"
                            }
                            if (failure != null) {
                                snack.showSnackbar("Could not create folder: $failure")
                            } else {
                                reload++
                            }
                        }
                    },
                ) { Text(Tr.t("Create")) }
            },
            dismissButton = { TextButton({ newFolderOpen = false }) { Text(Tr.t("Cancel")) } },
        )
    }

    pendingDelete?.let { targets ->
        val n = targets.size
        val plural = if (n == 1) "" else "s"
        val removeSelected = { selected = emptySet() }
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(if (canTrash) "Move $n item$plural to Trash?" else "Delete $n item$plural?") },
            text = {
                Text(
                    if (canTrash) {
                        "You can restore ${if (n == 1) "it" else "them"} from the Trash on the Home screen."
                    } else {
                        Tr.t("Folders are deleted with everything inside them. Remote storages have no Trash, so this cannot be undone.")
                    },
                )
            },
            confirmButton = {
                Row {
                    if (canTrash) {
                        TextButton(onClick = {
                            pendingDelete = null
                            removeSelected()
                            deletePermanently(targets)
                        }) { Text(Tr.t("Delete forever")) }
                    }
                    TextButton(onClick = {
                        pendingDelete = null
                        removeSelected()
                        if (canTrash) moveToTrash(targets) else deletePermanently(targets)
                    }) { Text(if (canTrash) Tr.t("Move to Trash") else Tr.t("Delete")) }
                }
            },
            dismissButton = { TextButton({ pendingDelete = null }) { Text(Tr.t("Cancel")) } },
        )
    }

    renameTarget?.let { target ->
        var newName by remember(target) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(Tr.t("Rename")) },
            text = { OutlinedTextField(newName, { newName = it }, label = { Text(Tr.t("Name")) }, singleLine = true) },
            confirmButton = {
                TextButton(
                    enabled = newName.isNotBlank() && newName.trim() != target.name,
                    onClick = {
                        val n = newName.trim()
                        renameTarget = null
                        renameEntry(target, n)
                    },
                ) { Text(Tr.t("Rename")) }
            },
            dismissButton = { TextButton({ renameTarget = null }) { Text(Tr.t("Cancel")) } },
        )
    }

    pasteClashes?.let { clashes ->
        val names = clashes.joinToString("\n") { "• ${it.path.name}" }
        AlertDialog(
            onDismissRequest = { pasteClashes = null },
            title = { Text(Tr.t("Already exists")) },
            text = {
                Column {
                    Text(
                        if (clashes.size == 1) Tr.t("This item already exists in the folder:")
                        else "These ${clashes.size} items already exist in the folder:",
                    )
                    Text(names, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp, bottom = 8.dp))
                    TextButton(
                        onClick = {
                            val items = clip.toList()
                            pasteClashes = null
                            FileCopier.start(context, items, storageId, path, move = FileClipboard.cut, onConflict = CopyConflict.KEEP_BOTH)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(Tr.t("Keep both (number the new copy)")) }
                    TextButton(
                        onClick = {
                            val items = clip.toList()
                            pasteClashes = null
                            FileCopier.start(context, items, storageId, path, move = FileClipboard.cut, onConflict = CopyConflict.REPLACE)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(Tr.t("Replace existing")) }
                    TextButton(
                        onClick = {
                            val items = clip.toList()
                            pasteClashes = null
                            FileCopier.start(context, items, storageId, path, move = FileClipboard.cut, onConflict = CopyConflict.SKIP)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(Tr.t("Skip existing")) }
                    TextButton(
                        onClick = { pasteClashes = null },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(Tr.t("Cancel")) }
                }
            },
            confirmButton = {},
        )
    }

    compressAsk?.let { paths ->
        val first = entries.firstOrNull { it.path == paths.firstOrNull() }
        val defaultName = remember(paths) {
            if (paths.size == 1) {
                val n = paths.first().name
                val isDir = first?.isDirectory ?: false
                if (isDir) n else n.substringBeforeLast('.', n).ifEmpty { n }
            } else "archive"
        }
        var zipName by remember(paths) { mutableStateOf(defaultName) }
        AlertDialog(
            onDismissRequest = { compressAsk = null },
            title = { Text(if (paths.size == 1) Tr.t("Compress to zip") else "Compress ${paths.size} items to zip") },
            text = {
                Column {
                    OutlinedTextField(
                        zipName, { zipName = it },
                        label = { Text(Tr.t("Archive name (.zip is added)")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        Tr.t("Saved in this folder; the originals stay."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = zipName.isNotBlank() && busy == null,
                    onClick = {
                        val n = zipName.trim()
                        val toZip = paths
                        compressAsk = null
                        selected = emptySet()
                        compressEntries(toZip, n)
                    },
                ) { Text(Tr.t("Compress")) }
            },
            dismissButton = { TextButton(onClick = { compressAsk = null }) { Text(Tr.t("Cancel")) } },
        )
    }

    detailsTarget?.let { target ->
        PropertiesDialog(context, storageId, target) { detailsTarget = null }
    }

    openWithDialog?.let { req ->
        val owName = req.path.name
        OpenWithDialog(
            fileName = owName,
            apps = req.apps,
            showOpenAsText = !isText(owName) && !isImage(owName) && !isMedia(owName) && !isPdf(owName) && !isOfficeDoc(owName),
            onApp = { app, remember ->
                openWithDialog = null
                val owExt = extensionOf(owName)
                if (remember) {
                    Prefs.setOpenWithDefault(context, owExt, app.component.flattenToString(), app.label)
                    openWithTick++
                } else if (Prefs.openWithDefault(context, owExt) != null) {
                    // The switch was turned off: forget the remembered app for this extension.
                    Prefs.setOpenWithDefault(context, owExt, null)
                    openWithTick++
                }
                scope.launch {
                    launchOpenWithApp(context, storageId, req.path, app).onFailure { e ->
                        snack.showSnackbar("Open with failed: ${e.message ?: e::class.simpleName}")
                    }
                }
            },
            onOpenAsText = {
                openWithDialog = null
                onOpenText(req.path)
            },
            onDismiss = { openWithDialog = null },
        )
    }
}
@Composable
private fun Breadcrumbs(path: FsPath, rootName: String, onNavigate: (FsPath) -> Unit) {
    val scroll = rememberScrollState()
    // Deep paths scroll to the end so the current folder is the one visible.
    LaunchedEffect(path) { scroll.animateScrollTo(scroll.maxValue) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Home = the root of this tab's storage; the storage name only appears as the root chip.
        IconButton(onClick = { onNavigate(FsPath.Root) }, modifier = Modifier.size(36.dp)) {
            Icon(
                Icons.Filled.Home,
                contentDescription = rootName,
                tint = if (path.isRoot) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        if (path.isRoot) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                null,
                tint = MaterialTheme.colorScheme.outline,
                modifier = Modifier.size(18.dp),
            )
            Text(
                rootName,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                modifier = Modifier
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.secondaryContainer)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        } else {
            path.segments.forEachIndexed { index, segment ->
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    null,
                    tint = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.size(18.dp),
                )
                val target = FsPath(path.segments.take(index + 1))
                val last = index == path.segments.lastIndex
                Text(
                    segment,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (last) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.small)
                        .background(if (last) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                        .clickable(enabled = !last) { onNavigate(target) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ListEntry(
    storageId: String,
    entry: FsStat,
    selected: Boolean,
    dimmed: Boolean = false,
    onClick: () -> Unit,
    onLongSelect: () -> Unit,
    onLongMenu: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(if (dimmed) 0.4f else 1f)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Holding the icon starts multi-selection.
        Box(
            Modifier
                .size(40.dp)
                .combinedClickable(onClick = onClick, onLongClick = onLongSelect),
            contentAlignment = Alignment.Center,
        ) {
            EntryGlyph(storageId, entry, iconSize = 28.dp, thumbSize = 38.dp)
        }
        Spacer(Modifier.width(6.dp))
        // Holding the name (and its details) opens the action menu.
        Column(
            Modifier.weight(1f).combinedClickable(onClick = onClick, onLongClick = onLongMenu),
        ) {
            Text(entry.path.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (entry.isDirectory) "Folder · ${formatDate(entry.mtimeMillis)}"
                else "${formatBytes(entry.size)} · ${formatDate(entry.mtimeMillis)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        if (selected) Icon(Icons.Filled.Check, Tr.t("Selected"), tint = MaterialTheme.colorScheme.primary)
    }
}

/** Compact single-line list row (view mode "List"): glyph + name, no size/date line. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CompactListEntry(
    storageId: String,
    entry: FsStat,
    selected: Boolean,
    dimmed: Boolean = false,
    onClick: () -> Unit,
    onLongSelect: () -> Unit,
    onLongMenu: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(if (dimmed) 0.4f else 1f)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(30.dp)
                .combinedClickable(onClick = onClick, onLongClick = onLongSelect),
            contentAlignment = Alignment.Center,
        ) {
            EntryGlyph(storageId, entry, iconSize = 22.dp, thumbSize = 28.dp)
        }
        Spacer(Modifier.width(10.dp))
        Text(
            entry.path.name,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .combinedClickable(onClick = onClick, onLongClick = onLongMenu),
        )
        if (selected) Icon(Icons.Filled.Check, Tr.t("Selected"), tint = MaterialTheme.colorScheme.primary)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GridEntry(
    storageId: String,
    entry: FsStat,
    selected: Boolean,
    dimmed: Boolean = false,
    onClick: () -> Unit,
    onLongSelect: () -> Unit,
    onLongMenu: () -> Unit,
) {
    Column(
        Modifier
            .padding(4.dp)
            .alpha(if (dimmed) 0.4f else 1f)
            .fillMaxWidth()
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                MaterialTheme.shapes.medium,
            )
            .clickable(onClick = onClick)
            .padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Holding the icon starts multi-selection.
        Box(
            Modifier
                .size(48.dp)
                .combinedClickable(onClick = onClick, onLongClick = onLongSelect),
            contentAlignment = Alignment.Center,
        ) {
            EntryGlyph(storageId, entry, iconSize = 40.dp, thumbSize = 48.dp)
        }
        Spacer(Modifier.height(4.dp))
        // Holding the name opens the action menu.
        Text(
            entry.path.name,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = onLongMenu)
                .padding(vertical = 4.dp),
        )
    }
}

/**
 * File kind icon, or — for photos and videos — a cached thumbnail when one could be made
 * (see Thumbs: filesDir/thumbs, hash keyed by storage+path+size+mtime, works over SMB/SFTP too).
 */
@Composable
private fun EntryGlyph(storageId: String, entry: FsStat, iconSize: Dp, thumbSize: Dp) {
    if (!entry.isDirectory && (isImage(entry.path.name) || isVideo(entry.path.name))) {
        val thumb = rememberThumb(LocalContext.current, storageId, entry.path, entry.size, entry.mtimeMillis)
        if (thumb != null) {
            Image(
                bitmap = thumb,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(thumbSize).clip(MaterialTheme.shapes.small),
            )
            return
        }
    }
    Icon(
        fileIcon(entry.path.name, entry.isDirectory),
        null,
        tint = if (entry.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(iconSize),
    )
}

/**
 * Long-press menu for one entry: Open with / Share / Copy / Cut / Delete live here, so the top bar
 * keeps the folder controls (search, layout, sort, refresh) instead of turning into a selection
 * toolbar. "Select" enters the multi-item selection mode for bulk actions.
 */
@Composable
private fun EntryActionMenu(
    entry: FsStat,
    expanded: Boolean,
    onDismiss: () -> Unit,
    onOpenWith: () -> Unit,
    onInstall: (() -> Unit)? = null,
    onShare: () -> Unit,
    onPrint: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onCompress: () -> Unit,
    onExtract: () -> Unit,
    onRename: () -> Unit,
    onDetails: () -> Unit,
    onDelete: () -> Unit,
    onSelect: () -> Unit,
    onAddHome: () -> Unit,
    onMoveToVault: (() -> Unit)? = null,
    onMoveOutOfVault: (() -> Unit)? = null,
    readOnly: Boolean = false,
    onOpenWithAsk: (() -> Unit)? = null,
    openWithTick: Int = 0,
) {
    val owCtx = LocalContext.current
    val openWithLabel = remember(entry.path, openWithTick) {
        Prefs.openWithDefaultLabel(owCtx, extensionOf(entry.path.name))
    }
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (onInstall != null) {
            DropdownMenuItem(
                text = { Text(Tr.t("Install")) },
                leadingIcon = { Icon(Icons.Filled.InstallMobile, null) },
                onClick = onInstall,
            )
        }
        if (!entry.isDirectory) {
            DropdownMenuItem(
                text = { Text(if (openWithLabel != null) Tr.t("Open with") + " " + openWithLabel else Tr.t("Open with…")) },
                leadingIcon = { Icon(Icons.Filled.OpenInNew, null) },
                onClick = onOpenWith,
            )
            if (openWithLabel != null) {
                DropdownMenuItem(
                    text = { Text(Tr.t("Open with…")) },
                    leadingIcon = { Icon(Icons.Filled.OpenInNew, null) },
                    onClick = onOpenWithAsk ?: onOpenWith,
                )
            }
        }
        DropdownMenuItem(
            text = { Text(Tr.t("Share")) },
            leadingIcon = { Icon(Icons.Filled.Share, null) },
            enabled = !entry.isDirectory,
            onClick = onShare,
        )
        if (!entry.isDirectory && isPrintable(entry.path.name)) {
            DropdownMenuItem(
                text = { Text(Tr.t("Print")) },
                leadingIcon = { Icon(Icons.Filled.Print, null) },
                onClick = onPrint,
            )
        }
        DropdownMenuItem(
            text = { Text(Tr.t("Copy")) },
            leadingIcon = { Icon(Icons.Filled.ContentCopy, null) },
            onClick = onCopy,
        )
        if (!readOnly) {
            DropdownMenuItem(
                text = { Text(Tr.t("Cut")) },
                leadingIcon = { Icon(Icons.Filled.ContentCut, null) },
                onClick = onCut,
            )
        }
        if (onMoveToVault != null) {
            DropdownMenuItem(
                text = { Text(Tr.t("Move to vault")) },
                leadingIcon = { Icon(Icons.Filled.Lock, null) },
                onClick = onMoveToVault,
            )
        }
        if (onMoveOutOfVault != null) {
            DropdownMenuItem(
                text = { Text(Tr.t("Move out of vault")) },
                leadingIcon = { Icon(Icons.Filled.OpenInNew, null) },
                onClick = onMoveOutOfVault,
            )
        }
        if (!readOnly) {
            DropdownMenuItem(
                text = { Text(Tr.t("Compress (zip)")) },
                leadingIcon = { Icon(Icons.Filled.Archive, null) },
                onClick = onCompress,
            )
        }
        if (!readOnly && !entry.isDirectory && isArchive(entry.path.name)) {
            DropdownMenuItem(
                text = { Text(Tr.t("Extract here")) },
                leadingIcon = { Icon(Icons.Filled.Unarchive, null) },
                onClick = onExtract,
            )
        }
        if (!readOnly) {
            DropdownMenuItem(
                text = { Text(Tr.t("Rename")) },
                leadingIcon = { Icon(Icons.Filled.Edit, null) },
                onClick = onRename,
            )
            DropdownMenuItem(
                text = { Text(Tr.t("Delete")) },
                leadingIcon = { Icon(Icons.Filled.Delete, null) },
                onClick = onDelete,
            )
        }
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text(Tr.t("Select")) },
            leadingIcon = { Icon(Icons.Filled.Check, null) },
            onClick = onSelect,
        )
        DropdownMenuItem(
            text = { Text(Tr.t("Details")) },
            leadingIcon = { Icon(Icons.Filled.Info, null) },
            onClick = onDetails,
        )
        DropdownMenuItem(
            text = { Text(Tr.t("Add to home screen")) },
            leadingIcon = { Icon(Icons.Filled.AddToHomeScreen, null) },
            onClick = onAddHome,
        )
    }
}
