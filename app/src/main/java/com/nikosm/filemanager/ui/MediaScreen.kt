@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import android.media.MediaScannerConnection
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddToHomeScreen
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.ClipEntry
import com.nikosm.filemanager.data.FileClipboard
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.MediaIndex
import com.nikosm.filemanager.data.MediaItem
import com.nikosm.filemanager.data.MediaKind
import com.nikosm.filemanager.data.PlaybackPositions
import com.nikosm.filemanager.data.Prefs
import com.nikosm.filemanager.data.ViewMode
import com.nikosm.filemanager.data.Trash
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun mediaIcon(kind: MediaKind): ImageVector = when (kind) {
    MediaKind.VIDEO -> Icons.Filled.Movie
    MediaKind.IMAGE -> Icons.Filled.PhotoLibrary
    MediaKind.AUDIO -> Icons.Filled.MusicNote
}

private fun mediaKey(item: MediaItem): String =
    item.storageId + ":" + item.path.toString()

private enum class MediaSort(val label: String) {
    DATE_DESC(Tr.t("Newest first")),
    DATE_ASC(Tr.t("Oldest first")),
    SIZE_DESC(Tr.t("Largest first")),
    NAME(Tr.t("Name (A–Z)")),
}

/**
 * All videos / photos / music on the device, via MediaStore, newest first.
 *
 * Gestures match the browser: hold the icon (thumbnail) starts multi-selection, hold the name
 * opens the entry menu (Open with / Share / Copy / Cut / Delete / Select), a plain tap opens the
 * item or toggles it while selecting. Copy/Cut use the shared [FileClipboard], so the Paste button
 * of any browser tab picks the item up.
 */
@Composable
fun MediaScreen(
    kind: MediaKind,
    onOpenImage: (String, FsPath) -> Unit,
    onPlay: (String, FsPath) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var granted by remember { mutableStateOf(FsFactory.hasSharedAccess()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = FsFactory.hasSharedAccess()
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var items by remember { mutableStateOf<List<MediaItem>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var menuKey by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<List<MediaItem>?>(null) }
    val useTrash by Prefs.useTrash.collectAsState()
    var sortBy by remember { mutableStateOf(MediaSort.DATE_DESC) }
    val viewMode by Prefs.viewMode.collectAsState()
    var album by remember { mutableStateOf<String?>(null) }
    var renameItem by remember { mutableStateOf<MediaItem?>(null) }
    var detailsItem by remember { mutableStateOf<MediaItem?>(null) }

    // Photos/Videos/Music lists keep their scroll position across a visit to a viewer for the
    // same reason the browser folder does (BrowserScroll survives this screen leaving composition).
    val scrollKey = "media|${kind.name}|${sortBy.name}|${album ?: ""}"
    val listState = remember(scrollKey) {
        val p = BrowserScroll.list(scrollKey)
        LazyListState(p?.index ?: 0, p?.offset ?: 0)
    }
    val gridState = remember(scrollKey) {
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
    DisposableEffect(listState, scrollKey) {
        onDispose { BrowserScroll.saveList(scrollKey, listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) }
    }
    DisposableEffect(gridState, scrollKey) {
        onDispose { BrowserScroll.saveGrid(scrollKey, gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset) }
    }

    LaunchedEffect(kind, granted, reload) {
        if (!granted) return@LaunchedEffect
        try {
            items = withContext(Dispatchers.IO) { MediaIndex.list(context, kind) }
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e::class.simpleName
        }
    }
    LaunchedEffect(kind) { selected = emptySet() }

    fun openItem(item: MediaItem) {
        if (selected.isNotEmpty()) {
            selected = if (mediaKey(item) in selected) selected - mediaKey(item) else selected + mediaKey(item)
            return
        }
        if (kind == MediaKind.IMAGE) onOpenImage(item.storageId, item.path)
        else onPlay(item.storageId, item.path)
    }

    fun copyItems(chosen: List<MediaItem>, cut: Boolean) {
        if (chosen.isEmpty()) return
        FileClipboard.put(chosen.map { ClipEntry(it.storageId, it.path) }, cut = cut)
        selected = emptySet()
        scope.launch {
            snack.showSnackbar(
                if (cut) "Cut ${chosen.size} item(s) — open a folder tab and Paste to move"
                else "Copied ${chosen.size} item(s) — open a folder tab and Paste",
            )
        }
    }

    fun shareItems(chosen: List<MediaItem>) {
        scope.launch {
            launchShareItems(context, chosen.map { it.storageId to it.path }).onFailure { e ->
                snack.showSnackbar("Share failed: ${e.message ?: e::class.simpleName}")
            }
        }
    }

    // MediaStore keeps stale rows after local renames/deletes/trashes until a rescan.
    fun rescanLocal(storageId: String, paths: List<FsPath>) {
        val root = FsFactory.localRootFor(context, storageId) ?: return
        val files = paths.mapNotNull { p ->
            runCatching { java.io.File(root, p.segments.joinToString("/")).absolutePath }.getOrNull()
        }
        if (files.isNotEmpty()) MediaScannerConnection.scanFile(context, files.toTypedArray(), null, null)
    }

    fun openWithItem(item: MediaItem) {
        scope.launch {
            launchOpenWith(context, item.storageId, item.path).onFailure { e ->
                snack.showSnackbar("Open with failed: ${e.message ?: e::class.simpleName}")
            }
        }
    }

    fun addHomeItem(item: MediaItem) {
        if (!pinFileShortcut(context, item.storageId, item.path)) {
            scope.launch { snack.showSnackbar(Tr.t("Launcher does not support pinned shortcuts")) }
        }
    }

    fun deletePermanently(chosen: List<MediaItem>) {
        scope.launch {
            var failures = 0
            for (item in chosen) {
                try {
                    withContext(Dispatchers.IO) {
                        FsFactory.resolve(context, store, item.storageId)?.delete(item.path, recursive = false)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("FileManager", "delete failed: ${item.path}", e)
                    failures++
                }
            }
            reload++
            for ((sid, group) in chosen.groupBy { it.storageId }) rescanLocal(sid, group.map { it.path })
            if (failures > 0) snack.showSnackbar("$failures of ${chosen.size} could not be deleted")
        }
    }

    fun moveToTrash(chosen: List<MediaItem>) {
        scope.launch {
            var moved = 0
            var failure: Throwable? = null
            for ((storageId, group) in chosen.groupBy { it.storageId }) {
                val label = storageLabel(context, storageId)
                Trash.move(context, storageId, label, group.map { it.path })
                    .onSuccess { moved += it }
                    .onFailure { e -> failure = e }
            }
            reload++
            for ((sid, group) in chosen.groupBy { it.storageId }) rescanLocal(sid, group.map { it.path })
            if (failure != null) {
                snack.showSnackbar("Could not move to Trash: ${failure?.message ?: failure?.let { it::class.simpleName }}")
            } else if (moved > 0) {
                snack.showSnackbar("Moved $moved item(s) to Trash")
            }
        }
    }

    BackHandler {
        if (selected.isNotEmpty()) selected = emptySet() else onBack()
    }

    val current = items
    // Filtering/sorting is memoized: a large library is not re-sorted on every recomposition
    // (selection taps, menu state …).
    val albums = remember(current) { current.orEmpty().mapNotNull { it.bucket }.distinct().sorted() }
    val shown = remember(current, album, sortBy) {
        current.orEmpty()
            .filter { album == null || it.bucket == album }
            .let { list ->
                when (sortBy) {
                    MediaSort.DATE_DESC -> list.sortedByDescending { it.dateMillis }
                    MediaSort.DATE_ASC -> list.sortedBy { it.dateMillis }
                    MediaSort.SIZE_DESC -> list.sortedByDescending { it.size }
                    MediaSort.NAME -> list.sortedBy { it.name.lowercase() }
                }
            }
    }
    // The viewer pages through this list when a photo is opened from here (see PhotoGallery).
    LaunchedEffect(kind, shown) {
        if (kind == MediaKind.IMAGE) {
            PhotoGallery.items = shown.map { PhotoRef(it.storageId, it.path) }
        }
    }
    val showMenu: @Composable (MediaItem, String) -> Unit = { item, key ->
        MediaItemMenu(
            expanded = menuKey == key,
            item = item,
            onDismiss = { menuKey = null },
            onOpenWith = { menuKey = null; openWithItem(item) },
            onShare = { menuKey = null; shareItems(listOf(item)) },
            onPrint = {
                menuKey = null
                scope.launch {
                    launchPrint(context, item.storageId, item.path).onFailure { e ->
                        snack.showSnackbar("Print failed: ${e.message ?: e::class.simpleName}")
                    }
                }
            },
            onCopy = { menuKey = null; copyItems(listOf(item), cut = false) },
            onCut = { menuKey = null; copyItems(listOf(item), cut = true) },
            onRename = { menuKey = null; renameItem = item },
            onDetails = { menuKey = null; detailsItem = item },
            onDelete = { menuKey = null; pendingDelete = listOf(item) },
            onSelect = { menuKey = null; selected = setOf(key) },
            onAddHome = { menuKey = null; addHomeItem(item) },
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            TopAppBar(
                title = {
                    if (selected.isNotEmpty()) SelectionTitle(selected.size) else Text(kind.label)
                },
                navigationIcon = {
                    SelectionNavIcon(
                        selecting = selected.isNotEmpty(),
                        onBack = onBack,
                        onCloseSelection = { selected = emptySet() },
                    )
                },
                actions = {
                    if (selected.isNotEmpty()) {
                        val chosen = current.orEmpty().filter { mediaKey(it) in selected }
                        SelectionActions(
                            onShare = { shareItems(chosen) },
                            onCopy = { copyItems(chosen, cut = false) },
                            onCut = { copyItems(chosen, cut = true) },
                            onDelete = { pendingDelete = chosen },
                            more = { close ->
                                if (shown.isNotEmpty()) {
                                    ActionMenuItem(Tr.t("Select all"), Icons.Filled.SelectAll) {
                                        close()
                                        selected = shown.map { mediaKey(it) }.toSet()
                                    }
                                }
                            },
                        )
                    } else if (current != null) {
                        ViewModeButton(viewMode) { Prefs.setViewMode(context, it) }
                        MoreMenu { close ->
                            MenuHeading(Tr.t("Sort"))
                            MediaSort.entries.forEach { option ->
                                CheckMenuItem(option.label, option == sortBy) {
                                    sortBy = option
                                    close()
                                }
                            }
                            HorizontalDivider()
                            MenuHeading(Tr.t("Album"))
                            CheckMenuItem(Tr.t("All albums"), album == null) {
                                album = null
                                close()
                            }
                            albums.forEach { b ->
                                CheckMenuItem(b, b == album) {
                                    album = b
                                    close()
                                }
                            }
                            if (shown.isNotEmpty()) {
                                HorizontalDivider()
                                ActionMenuItem(Tr.t("Select all"), Icons.Filled.SelectAll) {
                                    close()
                                    selected = shown.map { mediaKey(it) }.toSet()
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
                !granted -> PermissionPanel { FsFactory.openAllFilesSettings(context) }
                error != null -> ErrorState(title = Tr.t("Could not load"), message = error ?: "")
                current == null -> LoadingState()
                shown.isEmpty() -> EmptyState(
                    title = if (album != null) "Nothing in \"$album\"" else "No ${kind.label.lowercase()} found on this device",
                    icon = mediaIcon(kind),
                )
                viewMode == ViewMode.GRID3 || viewMode == ViewMode.GRID4 -> LazyVerticalGrid(
                    columns = GridCells.Fixed(if (viewMode == ViewMode.GRID3) 3 else 4),
                    state = gridState,
                    contentPadding = PaddingValues(8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(shown, key = { mediaKey(it) }) { item ->
                        val key = mediaKey(item)
                        Box {
                            MediaTile(
                                item = item,
                                kind = kind,
                                selected = key in selected,
                                onClick = { openItem(item) },
                                onLongSelect = {
                                    selected = if (selected.isEmpty()) setOf(key)
                                    else if (key in selected) selected - key else selected + key
                                },
                                onLongMenu = { menuKey = key },
                            )
                            showMenu(item, key)
                        }
                    }
                }
                else -> LazyColumn(Modifier.fillMaxSize(), state = listState) {
                    items(shown, key = { mediaKey(it) }) { item ->
                        val key = mediaKey(item)
                        Box {
                            if (viewMode == ViewMode.LIST) {
                                MediaCompactRow(
                                    item = item,
                                    kind = kind,
                                    selected = key in selected,
                                    onClick = { openItem(item) },
                                    onLongSelect = {
                                        selected = if (selected.isEmpty()) setOf(key)
                                        else if (key in selected) selected - key else selected + key
                                    },
                                    onLongMenu = { menuKey = key },
                                )
                            } else {
                                MediaRow(
                                    item = item,
                                    kind = kind,
                                    resumeTick = resumeTick,
                                    selected = key in selected,
                                    onClick = { openItem(item) },
                                    onLongSelect = {
                                        selected = if (selected.isEmpty()) setOf(key)
                                        else if (key in selected) selected - key else selected + key
                                    },
                                    onLongMenu = { menuKey = key },
                                )
                            }
                            showMenu(item, key)
                        }
                        if (viewMode != ViewMode.LIST) HorizontalDivider()
                    }
                }
            }
        }
    }

    pendingDelete?.let { targets ->
        val n = targets.size
        val plural = if (n == 1) "" else "s"
        // Trash is for local storages only; anything from a remote (SMB/SFTP) storage is permanent.
        val canTrash = useTrash && targets.all { isLocalStorageId(it.storageId) }
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(if (canTrash) "Move $n item$plural to Trash?" else "Delete $n item$plural?") },
            text = {
                Text(
                    if (canTrash) "You can restore ${if (n == 1) "it" else "them"} from the Trash on the Home screen."
                    else Tr.t("Remote storages have no Trash, so this cannot be undone."),
                )
            },
            confirmButton = {
                Row {
                    if (canTrash) {
                        TextButton(onClick = {
                            pendingDelete = null
                            selected = emptySet()
                            deletePermanently(targets)
                        }) { Text(Tr.t("Delete forever")) }
                    }
                    TextButton(onClick = {
                        pendingDelete = null
                        selected = emptySet()
                        if (canTrash) moveToTrash(targets) else deletePermanently(targets)
                    }) { Text(if (canTrash) Tr.t("Move to Trash") else Tr.t("Delete")) }
                }
            },
            dismissButton = { TextButton({ pendingDelete = null }) { Text(Tr.t("Cancel")) } },
        )
    }

    renameItem?.let { item ->
        var newName by remember(item) { mutableStateOf(item.name) }
        AlertDialog(
            onDismissRequest = { renameItem = null },
            title = { Text(Tr.t("Rename")) },
            text = { OutlinedTextField(newName, { newName = it }, label = { Text(Tr.t("Name")) }, singleLine = true) },
            confirmButton = {
                TextButton(
                    enabled = isValidEntryName(newName) && newName.trim() != item.name,
                    onClick = {
                        val n = newName.trim()
                        renameItem = null
                        scope.launch {
                            val failure = try {
                                withContext(Dispatchers.IO) {
                                    val parent = item.path.parent ?: FsPath.Root
                                    FsFactory.resolve(context, store, item.storageId)
                                        ?.rename(item.path, parent.child(n), replace = false)
                                }
                                null
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                e.message ?: e::class.simpleName ?: "failed"
                            }
                            reload++
                            rescanLocal(item.storageId, listOfNotNull(item.path, item.path.parent?.child(n)))
                            if (failure != null) snack.showSnackbar("Could not rename: $failure")
                        }
                    },
                ) { Text(Tr.t("Rename")) }
            },
            dismissButton = { TextButton({ renameItem = null }) { Text(Tr.t("Cancel")) } },
        )
    }

    detailsItem?.let { item ->
        PropertiesDialog(context, item.storageId, item.path) { detailsItem = null }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaRow(
    item: MediaItem,
    kind: MediaKind,
    resumeTick: Int,
    selected: Boolean,
    onClick: () -> Unit,
    onLongSelect: () -> Unit,
    onLongMenu: () -> Unit,
) {
    val context = LocalContext.current
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The icon / thumbnail is the multi-select handle.
        Box(
            Modifier
                .size(48.dp)
                .combinedClickable(onClick = onClick, onLongClick = onLongSelect),
            contentAlignment = Alignment.Center,
        ) {
            val thumb = if (kind == MediaKind.IMAGE || kind == MediaKind.VIDEO) {
                rememberThumb(context, item.storageId, item.path, item.size, item.dateMillis)
            } else null
            if (thumb != null) {
                Image(
                    bitmap = thumb,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(44.dp).clip(MaterialTheme.shapes.small),
                )
            } else {
                Icon(mediaIcon(kind), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
            }
        }
        Spacer(Modifier.width(10.dp))
        // The name area is the menu handle.
        Column(
            Modifier.weight(1f).combinedClickable(onClick = onClick, onLongClick = onLongMenu),
        ) {
            Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val meta = buildString {
                append(formatBytes(item.size))
                append(" · ")
                append(formatDate(item.dateMillis))
                item.bucket?.let { append(" · "); append(it) }
                item.durationMillis?.takeIf { it > 0 }?.let {
                    append(" · ")
                    val totalSeconds = it / 1000
                    append("${totalSeconds / 60}:${(totalSeconds % 60).toString().padStart(2, '0')}")
                }
                if (kind != MediaKind.IMAGE && resumeTick >= 0) {
                    PlaybackPositions.label(context, item.storageId, item.path)?.let { append(" · "); append(it) }
                }
            }
            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        if (selected) Icon(Icons.Filled.Check, Tr.t("Selected"), tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun MediaItemMenu(
    expanded: Boolean,
    item: MediaItem,
    onDismiss: () -> Unit,
    onOpenWith: () -> Unit,
    onShare: () -> Unit,
    onPrint: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onRename: () -> Unit,
    onDetails: () -> Unit,
    onDelete: () -> Unit,
    onSelect: () -> Unit,
    onAddHome: () -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(Tr.t("Open with")) },
            leadingIcon = { Icon(Icons.Filled.OpenInNew, null) },
            onClick = onOpenWith,
        )
        DropdownMenuItem(
            text = { Text(Tr.t("Share")) },
            leadingIcon = { Icon(Icons.Filled.Share, null) },
            onClick = onShare,
        )
        if (isPrintable(item.name)) {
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
        DropdownMenuItem(
            text = { Text(Tr.t("Cut")) },
            leadingIcon = { Icon(Icons.Filled.ContentCut, null) },
            onClick = onCut,
        )
        DropdownMenuItem(
            text = { Text(Tr.t("Rename")) },
            leadingIcon = { Icon(Icons.Filled.Edit, null) },
            onClick = onRename,
        )
        DropdownMenuItem(
            text = { Text(Tr.t("Details")) },
            leadingIcon = { Icon(Icons.Filled.Info, null) },
            onClick = onDetails,
        )
        DropdownMenuItem(
            text = { Text(Tr.t("Delete")) },
            leadingIcon = { Icon(Icons.Filled.Delete, null) },
            onClick = onDelete,
        )
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text(Tr.t("Select")) },
            leadingIcon = { Icon(Icons.Filled.Check, null) },
            onClick = onSelect,
        )
        DropdownMenuItem(
            text = { Text(Tr.t("Add to home screen")) },
            leadingIcon = { Icon(Icons.Filled.AddToHomeScreen, null) },
            onClick = onAddHome,
        )
    }
}

/** Compact single-line row (view mode "List"): glyph/thumb + name, no meta line. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaCompactRow(
    item: MediaItem,
    kind: MediaKind,
    selected: Boolean,
    onClick: () -> Unit,
    onLongSelect: () -> Unit,
    onLongMenu: () -> Unit,
) {
    val context = LocalContext.current
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(32.dp)
                .combinedClickable(onClick = onClick, onLongClick = onLongSelect),
            contentAlignment = Alignment.Center,
        ) {
            val thumb = if (kind == MediaKind.IMAGE || kind == MediaKind.VIDEO) {
                rememberThumb(context, item.storageId, item.path, item.size, item.dateMillis)
            } else null
            if (thumb != null) {
                Image(
                    bitmap = thumb,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(30.dp).clip(MaterialTheme.shapes.small),
                )
            } else {
                Icon(mediaIcon(kind), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            item.name,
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

/** Grid tile (view modes "Three icons" / "Four icons"): square thumbnail + name underneath. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaTile(
    item: MediaItem,
    kind: MediaKind,
    selected: Boolean,
    onClick: () -> Unit,
    onLongSelect: () -> Unit,
    onLongMenu: () -> Unit,
) {
    val context = LocalContext.current
    Column(
        Modifier
            .padding(4.dp)
            .fillMaxWidth()
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                MaterialTheme.shapes.medium,
            )
            .clickable(onClick = onClick)
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .combinedClickable(onClick = onClick, onLongClick = onLongSelect)
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val thumb = if (kind == MediaKind.IMAGE || kind == MediaKind.VIDEO) {
                rememberThumb(context, item.storageId, item.path, item.size, item.dateMillis)
            } else null
            if (thumb != null) {
                Image(
                    bitmap = thumb,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(mediaIcon(kind), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            item.name,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = onLongMenu)
                .padding(vertical = 3.dp),
        )
    }
}
