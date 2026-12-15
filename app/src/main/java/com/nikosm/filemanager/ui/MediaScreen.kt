@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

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
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import com.nikosm.filemanager.data.Trash
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
    DATE_DESC("Newest first"),
    DATE_ASC("Oldest first"),
    SIZE_DESC("Largest first"),
    NAME("Name (A–Z)"),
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
    var album by remember { mutableStateOf<String?>(null) }
    var renameItem by remember { mutableStateOf<MediaItem?>(null) }
    var detailsItem by remember { mutableStateOf<MediaItem?>(null) }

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
            scope.launch { snack.showSnackbar("Launcher does not support pinned shortcuts") }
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
    val albums = current.orEmpty().mapNotNull { it.bucket }.distinct().sorted()
    val shown = current.orEmpty()
        .filter { album == null || it.bucket == album }
        .let { list ->
            when (sortBy) {
                MediaSort.DATE_DESC -> list.sortedByDescending { it.dateMillis }
                MediaSort.DATE_ASC -> list.sortedBy { it.dateMillis }
                MediaSort.SIZE_DESC -> list.sortedByDescending { it.size }
                MediaSort.NAME -> list.sortedBy { it.name.lowercase() }
            }
        }
    // The viewer pages through this list when a photo is opened from here (see PhotoGallery).
    LaunchedEffect(kind, shown) {
        if (kind == MediaKind.IMAGE) {
            PhotoGallery.items = shown.map { PhotoRef(it.storageId, it.path) }
        }
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            TopAppBar(
                title = { Text(if (selected.isNotEmpty()) "${selected.size} selected" else kind.label) },
                navigationIcon = {
                    IconButton({
                        if (selected.isNotEmpty()) selected = emptySet() else onBack()
                    }) {
                        Icon(
                            if (selected.isNotEmpty()) Icons.Filled.Close else Icons.AutoMirrored.Filled.ArrowBack,
                            "Back",
                        )
                    }
                },
                actions = {
                    if (selected.isNotEmpty()) {
                        val chosen = current.orEmpty().filter { mediaKey(it) in selected }
                        IconButton({ shareItems(chosen) }) { Icon(Icons.Filled.Share, "Share") }
                        IconButton({ copyItems(chosen, cut = false) }) { Icon(Icons.Filled.ContentCopy, "Copy") }
                        IconButton({ copyItems(chosen, cut = true) }) { Icon(Icons.Filled.ContentCut, "Cut") }
                        IconButton({ pendingDelete = chosen }) { Icon(Icons.Filled.Delete, "Delete") }
                    } else if (current != null) {
                        var sortMenu by remember { mutableStateOf(false) }
                        IconButton({ sortMenu = true }) { Icon(Icons.Filled.Sort, "Sort") }
                        DropdownMenu(sortMenu, onDismissRequest = { sortMenu = false }) {
                            MediaSort.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option.label + if (option == sortBy) "  ✓" else "") },
                                    onClick = {
                                        sortBy = option
                                        sortMenu = false
                                    },
                                )
                            }
                        }
                        var albumMenu by remember { mutableStateOf(false) }
                        IconButton({ albumMenu = true }) { Icon(Icons.Filled.FilterList, "Album") }
                        DropdownMenu(albumMenu, onDismissRequest = { albumMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("All albums" + if (album == null) "  ✓" else "") },
                                onClick = {
                                    album = null
                                    albumMenu = false
                                },
                            )
                            albums.forEach { b ->
                                DropdownMenuItem(
                                    text = { Text(b + if (b == album) "  ✓" else "") },
                                    onClick = {
                                        album = b
                                        albumMenu = false
                                    },
                                )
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
                error != null -> Text(error ?: "", modifier = Modifier.align(Alignment.Center).padding(24.dp))
                current == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                shown.isEmpty() -> Text(
                    if (album != null) "Nothing in \"$album\"" else "No ${kind.label.lowercase()} found on this device",
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(shown, key = { mediaKey(it) }) { item ->
                        val key = mediaKey(item)
                        val isSelected = key in selected
                        Box {
                            MediaRow(
                                item = item,
                                kind = kind,
                                resumeTick = resumeTick,
                                selected = isSelected,
                                onClick = { openItem(item) },
                                onLongSelect = {
                                    selected = if (selected.isEmpty()) setOf(key)
                                    else if (key in selected) selected - key else selected + key
                                },
                                onLongMenu = { menuKey = key },
                            )
                            DropdownMenu(expanded = menuKey == key, onDismissRequest = { menuKey = null }) {
                                DropdownMenuItem(
                                    text = { Text("Open with") },
                                    leadingIcon = { Icon(Icons.Filled.OpenInNew, null) },
                                    onClick = { menuKey = null; openWithItem(item) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Share") },
                                    leadingIcon = { Icon(Icons.Filled.Share, null) },
                                    onClick = { menuKey = null; shareItems(listOf(item)) },
                                )
                                if (isPrintable(item.name)) {
                                    DropdownMenuItem(
                                        text = { Text("Print") },
                                        leadingIcon = { Icon(Icons.Filled.Print, null) },
                                        onClick = {
                                            menuKey = null
                                            scope.launch {
                                                launchPrint(context, item.storageId, item.path).onFailure { e ->
                                                    snack.showSnackbar("Print failed: ${e.message ?: e::class.simpleName}")
                                                }
                                            }
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Copy") },
                                    leadingIcon = { Icon(Icons.Filled.ContentCopy, null) },
                                    onClick = { menuKey = null; copyItems(listOf(item), cut = false) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Cut") },
                                    leadingIcon = { Icon(Icons.Filled.ContentCut, null) },
                                    onClick = { menuKey = null; copyItems(listOf(item), cut = true) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Rename") },
                                    leadingIcon = { Icon(Icons.Filled.Edit, null) },
                                    onClick = { menuKey = null; renameItem = item },
                                )
                                DropdownMenuItem(
                                    text = { Text("Details") },
                                    leadingIcon = { Icon(Icons.Filled.Info, null) },
                                    onClick = { menuKey = null; detailsItem = item },
                                )
                                DropdownMenuItem(
                                    text = { Text("Delete") },
                                    leadingIcon = { Icon(Icons.Filled.Delete, null) },
                                    onClick = { menuKey = null; pendingDelete = listOf(item) },
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Select") },
                                    leadingIcon = { Icon(Icons.Filled.Check, null) },
                                    onClick = { menuKey = null; selected = setOf(key) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Add to home screen") },
                                    leadingIcon = { Icon(Icons.Filled.AddToHomeScreen, null) },
                                    onClick = { menuKey = null; addHomeItem(item) },
                                )
                            }
                        }
                        HorizontalDivider()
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
                    else "Remote storages have no Trash, so this cannot be undone.",
                )
            },
            confirmButton = {
                Row {
                    if (canTrash) {
                        TextButton(onClick = {
                            pendingDelete = null
                            selected = emptySet()
                            deletePermanently(targets)
                        }) { Text("Delete forever") }
                    }
                    TextButton(onClick = {
                        pendingDelete = null
                        selected = emptySet()
                        if (canTrash) moveToTrash(targets) else deletePermanently(targets)
                    }) { Text(if (canTrash) "Move to Trash" else "Delete") }
                }
            },
            dismissButton = { TextButton({ pendingDelete = null }) { Text("Cancel") } },
        )
    }

    renameItem?.let { item ->
        var newName by remember(item) { mutableStateOf(item.name) }
        AlertDialog(
            onDismissRequest = { renameItem = null },
            title = { Text("Rename") },
            text = { OutlinedTextField(newName, { newName = it }, label = { Text("Name") }, singleLine = true) },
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
                ) { Text("Rename") }
            },
            dismissButton = { TextButton({ renameItem = null }) { Text("Cancel") } },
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
        if (selected) Icon(Icons.Filled.Check, "Selected", tint = MaterialTheme.colorScheme.primary)
    }
}
