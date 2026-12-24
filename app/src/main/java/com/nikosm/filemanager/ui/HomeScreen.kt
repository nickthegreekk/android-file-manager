@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import android.os.Environment
import android.os.StatFs
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.Bookmark
import com.nikosm.filemanager.data.ClipEntry
import com.nikosm.filemanager.data.CopyConflict
import com.nikosm.filemanager.fs.FsException
import com.nikosm.filemanager.data.FileClipboard
import com.nikosm.filemanager.data.FileCopier
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.FsSessions
import com.nikosm.filemanager.data.MediaIndex
import com.nikosm.filemanager.data.MediaKind
import com.nikosm.filemanager.data.UpdateCheck
import com.nikosm.filemanager.data.UpdateChecker
import com.nikosm.filemanager.data.compareVersions
import com.nikosm.filemanager.data.PairConfig
import com.nikosm.filemanager.data.Storage
import com.nikosm.filemanager.data.StorageKind
import com.nikosm.filemanager.data.SyncScheduler
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.sync.SyncMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun HomeScreen(
    onOpenStorageAnalysis: () -> Unit,
    onOpenVault: () -> Unit,
    onOpenImmich: () -> Unit,
    onOpenStorage: (String) -> Unit,
    onOpenMedia: (MediaKind) -> Unit,
    onAddStorage: () -> Unit,
    onOpenPair: (String) -> Unit,
    onEditPair: (String) -> Unit,
    onAddPair: () -> Unit,
    onOpenApps: () -> Unit,
    onEditStorage: (String) -> Unit,
    onOpenBookmark: (Bookmark) -> Unit,
    onOpenTrash: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    tabStrip: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    var refresh by remember { mutableIntStateOf(0) }
    val storages = remember(refresh) { store.storages() }
    var resumeTick by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Silent update check at most once a day; About then shows the cached answer at once.
    LaunchedEffect(resumeTick) { UpdateChecker.checkIfDue(context) }
    val volumes = remember(refresh, resumeTick) { FsFactory.removableVolumes(context) }
    val pairs = remember(refresh) { store.pairs() }
    // Pending-conflict counts per pair, queried off the main thread (never inside composition).
    val waitingByPair by produceState(initialValue = emptyMap<String, Int>(), pairs, resumeTick) {
        value = withContext(Dispatchers.IO) {
            pairs.associate { it.id to store.conflicts(it.id).size }
        }
    }
    val bookmarks = remember(refresh) { store.bookmarks() }
    LaunchedEffect(bookmarks) { updateBookmarkShortcuts(context, bookmarks) }
    var deleteStorage by remember { mutableStateOf<Storage?>(null) }
    var deletePair by remember { mutableStateOf<PairConfig?>(null) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val copyState by FileCopier.state.collectAsState()
    val clip = FileClipboard.items
    var aboutOpen by remember { mutableStateOf(false) }
    var pasteClash by remember { mutableStateOf<List<ClipEntry>?>(null) }
    var pasteClashStorage by remember { mutableStateOf<String?>(null) }
    var homeMenu by remember { mutableStateOf<HomeMenu?>(null) }
    var bookmarksOpen by rememberSaveable { mutableStateOf(false) }
    var storagesOpen by rememberSaveable { mutableStateOf(false) }
    var pairsOpen by rememberSaveable { mutableStateOf(false) }

    // A paste started from a Home card reports its outcome here.
    LaunchedEffect(copyState) {
        val cs = copyState
        if (cs != null && !cs.running) {
            refresh++
            if (cs.clearClip) FileClipboard.clear()
            val msg = cs.finished ?: Tr.t("Copy finished")
            snack.showSnackbar(msg)
            FileCopier.clear()
        }
    }

    fun pasteInto(storageId: String) {
        if (FileClipboard.items.isEmpty()) return
        if (FileCopier.busy) {
            scope.launch { snack.showSnackbar(Tr.t("A transfer is already running — wait for it or cancel it")) }
            return
        }
        val items = FileClipboard.items.toList()
        val moving = FileClipboard.cut
        scope.launch {
            // Same rule as the browser's Paste: ask before overwriting a name already at the root.
            val clashes = withContext(Dispatchers.IO) {
                val fs = FsFactory.resolve(context, store, storageId)
                if (fs == null) items else items.filter { e ->
                    if (moving && e.storageId == storageId && e.path.parent == FsPath.Root) {
                        false
                    } else {
                        try {
                            fs.stat(FsPath.Root.child(e.path.name))
                            true
                        } catch (ex: kotlinx.coroutines.CancellationException) {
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
                FileCopier.start(context, items, storageId, FsPath.Root, move = moving)
            } else {
                pasteClashStorage = storageId
                pasteClash = clashes
            }
        }
    }

    val usageState by produceState<Pair<Long, Long>?>(initialValue = null, refresh) {
        value = withContext(Dispatchers.IO) {
            val stat = StatFs(Environment.getExternalStorageDirectory().path)
            val total = stat.totalBytes
            val free = stat.availableBytes
            (total - free) to total
        }
    }
    val usage = usageState ?: (0L to 0L)
    val mediaStats by produceState<Map<MediaKind, Pair<Int, Long>>?>(initialValue = null, refresh) {
        value = withContext(Dispatchers.IO) { MediaIndex.counts(context) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            Column(Modifier.statusBarsPadding()) {
                tabStrip()
                TopAppBar(
                    windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
                    title = { Text(Tr.t("Files")) },
                    actions = {
                        IconButton({ onOpenSearch() }) { Icon(Icons.Filled.Search, Tr.t("Search")) }
                        IconButton({ onOpenTrash() }) { Icon(Icons.Filled.DeleteSweep, Tr.t("Trash")) }
                        MoreMenu { close ->
                            ActionMenuItem(Tr.t("Settings")) {
                                close()
                                onOpenSettings()
                            }
                            ActionMenuItem(Tr.t("About")) {
                                close()
                                aboutOpen = true
                            }
                        }
                    },
                )
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            item { SectionTitle(Tr.t("On this device")) }
            item {
                StorageUsageCard(
                    used = usage.first,
                    total = usage.second,
                    onClick = onOpenStorageAnalysis,
                    onLongClick = { homeMenu = HomeMenu.PasteTarget(LOCAL_STORAGE_ID, Tr.t("Internal storage")) },
                )
            }
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MediaTile(MediaKind.VIDEO, mediaStats?.get(MediaKind.VIDEO), { onOpenMedia(MediaKind.VIDEO) }, Modifier.weight(1f))
                    MediaTile(MediaKind.IMAGE, mediaStats?.get(MediaKind.IMAGE), { onOpenMedia(MediaKind.IMAGE) }, Modifier.weight(1f))
                    MediaTile(MediaKind.AUDIO, mediaStats?.get(MediaKind.AUDIO), { onOpenMedia(MediaKind.AUDIO) }, Modifier.weight(1f))
                }
            }
            item {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .combinedClickable(
                            onClick = { onOpenStorage(LOCAL_STORAGE_ID) },
                            onLongClick = { homeMenu = HomeMenu.PasteTarget(LOCAL_STORAGE_ID, Tr.t("Internal storage")) },
                        ),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(Tr.t("Internal storage"), style = MaterialTheme.typography.titleMedium)
                            Text(Tr.t("Photos, downloads, documents — needs All files access"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            item {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .clickable { onOpenVault() },
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Lock, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(Tr.t("Vault"), style = MaterialTheme.typography.titleMedium)
                            Text(Tr.t("Encrypted folder — open with password or fingerprint"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            item {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .clickable { onOpenImmich() },
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.PhotoLibrary, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(Tr.t("Immich"), style = MaterialTheme.typography.titleMedium)
                            Text(
                                Tr.t("Photos and videos from your Immich server — sign in to browse"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            item {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .combinedClickable(
                            onClick = { onOpenStorage(APP_FILES_ID) },
                            onLongClick = { homeMenu = HomeMenu.PasteTarget(APP_FILES_ID, Tr.t("App files")) },
                        ),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(Tr.t("App files"), style = MaterialTheme.typography.titleMedium)
                            Text(Tr.t("Folders under Android/data/…/files"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            item {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .clickable { onOpenStorage(FsFactory.STORAGE_SYSTEM) },
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.SdStorage, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(Tr.t("System storage"), style = MaterialTheme.typography.titleMedium)
                            Text(
                                Tr.t("Device root (/) — system partitions, read-only"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            item {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .clickable { onOpenApps() },
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Apps, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(Tr.t("Installed apps"), style = MaterialTheme.typography.titleMedium)
                            Text(Tr.t("Sizes, back up APK / APK+ (base + splits), install"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            items(volumes, key = { it.id }) { volume ->
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .combinedClickable(
                            onClick = { onOpenStorage(volume.id) },
                            onLongClick = { homeMenu = HomeMenu.PasteTarget(volume.id, volume.label) },
                        ),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(volume.label, style = MaterialTheme.typography.titleMedium)
                            Text(if (volume.path.isNotEmpty()) "Removable storage · ${volume.path}" else Tr.t("Removable storage"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            item { CollapsibleHeader(Tr.t("Bookmarks"), bookmarks.size, bookmarksOpen) { bookmarksOpen = !bookmarksOpen } }
            if (bookmarks.isEmpty()) {
                item { Hint(Tr.t("No bookmarks yet. Open a folder and tap ⋮ → Bookmark this folder.")) }
            }
            if (bookmarksOpen) {
            items(bookmarks, key = { it.id }) { bookmark ->
                val location = when (bookmark.storageId) {
                    LOCAL_STORAGE_ID -> Tr.t("Internal storage")
                    APP_FILES_ID -> Tr.t("App files")
                    FsFactory.STORAGE_VAULT -> Tr.t("Vault")
                    FsFactory.STORAGE_SYSTEM -> Tr.t("System storage")
                    com.nikosm.filemanager.data.ImmichApi.STORAGE_ID -> "Immich"
                    else -> storages.firstOrNull { it.id == bookmark.storageId }?.name
                        ?: volumes.firstOrNull { it.id == bookmark.storageId }?.label
                        ?: bookmark.storageId
                }
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .combinedClickable(
                            onClick = { onOpenBookmark(bookmark) },
                            onLongClick = { homeMenu = HomeMenu.BookmarkMenu(bookmark) },
                        ),
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.Bookmark,
                            null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(bookmark.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                            Text(
                                "$location:${bookmark.path.toString()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            }

            item { CollapsibleHeader(Tr.t("Storages"), storages.size, storagesOpen) { storagesOpen = !storagesOpen } }
            if (storages.isEmpty()) {
                item { Hint(Tr.t("No SMB or SFTP storage yet. Add one to browse and sync a server.")) }
            }
            if (storagesOpen) {
            items(storages, key = { it.id }) { storage ->
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .combinedClickable(
                            onClick = { onOpenStorage(storage.id) },
                            onLongClick = { homeMenu = HomeMenu.StorageMenu(storage) },
                        ),
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (storage.kind == StorageKind.SMB) Icons.Filled.Dns else Icons.Filled.Terminal,
                            null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(30.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(storage.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                            Text(storage.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton({ onEditStorage(storage.id) }) {
                            Icon(Icons.Filled.Edit, Tr.t("Edit storage"))
                        }
                    }
                }
            }
            }
            if (storages.isEmpty() || storagesOpen) {
            item {
                TextButton(onClick = onAddStorage, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Icon(Icons.Filled.Add, null)
                    Spacer(Modifier.width(8.dp))
                    Text(Tr.t("Add storage"))
                }
            }
            }

            item { CollapsibleHeader(Tr.t("Sync pairs"), pairs.size, pairsOpen) { pairsOpen = !pairsOpen } }
            if (pairs.isEmpty()) {
                item { Hint(Tr.t("No sync pair yet. A pair keeps one local folder and one server folder in agreement.")) }
            }
            if (pairsOpen) {
            items(pairs, key = { it.id }) { pair ->
                val storageName = storages.firstOrNull { it.id == pair.storageId }?.name ?: "?"
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .combinedClickable(
                            onClick = { onOpenPair(pair.id) },
                            onLongClick = { homeMenu = HomeMenu.PairMenu(pair) },
                        ),
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Sync, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(pair.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                            val waiting = waitingByPair[pair.id] ?: 0
                            val localLabel = if (pair.localFolder.startsWith("/")) "Phone${pair.localFolder}" else pair.localFolder
                            Text(
                                "$localLabel ⇄ $storageName:/${pair.remotePath} · ${pair.mode.label()}" +
                                    if (waiting > 0) " · $waiting waiting" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                            )
                        }
                    }
                }
            }
            }
            if (pairs.isEmpty() || pairsOpen) {
            item {
                TextButton(
                    onClick = onAddPair,
                    enabled = storages.isNotEmpty(),
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) {
                    Icon(Icons.Filled.Add, null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (storages.isEmpty()) Tr.t("Add a storage first") else Tr.t("New sync pair"))
                }
            }
            }
        }
    }

    deleteStorage?.let { s ->
        AlertDialog(
            onDismissRequest = { deleteStorage = null },
            title = { Text(Tr.t("Delete storage?")) },
            text = { Text("\"${s.name}\" and its saved password are removed from this app. Nothing on the server is touched.") },
            confirmButton = {
                TextButton(onClick = {
                    FsSessions.evict(s.id)
                    if (s.kind == StorageKind.SFTP) com.nikosm.filemanager.data.PinnedHostKeys.forget(context, s.host, s.port)
                    store.deleteStorage(s.id)
                    deleteStorage = null
                    refresh++
                }) { Text(Tr.t("Delete")) }
            },
            dismissButton = { TextButton({ deleteStorage = null }) { Text(Tr.t("Cancel")) } },
        )
    }
    deletePair?.let { p ->
        AlertDialog(
            onDismissRequest = { deletePair = null },
            title = { Text(Tr.t("Delete sync pair?")) },
            text = { Text("\"${p.name}\" is removed from this app. Files on both sides stay where they are.") },
            confirmButton = {
                TextButton(onClick = {
                    SyncScheduler.cancel(context, p.id)
                    store.deletePair(p.id)
                    deletePair = null
                    refresh++
                }) { Text(Tr.t("Delete")) }
            },
            dismissButton = { TextButton({ deletePair = null }) { Text(Tr.t("Cancel")) } },
        )
    }

    pasteClash?.let { clashes ->
        val target = pasteClashStorage
        val names = clashes.joinToString("\n") { "• ${it.path.name}" }
        AlertDialog(
            onDismissRequest = { pasteClash = null; pasteClashStorage = null },
            title = { Text(Tr.t("Already exists")) },
            text = {
                Column {
                    Text(
                        if (clashes.size == 1) Tr.t("This item already exists in the folder:")
                        else "These ${clashes.size} items already exist in the folder:",
                    )
                    Text(names, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp, bottom = 8.dp))
                    fun start(conflict: CopyConflict) {
                        val items = FileClipboard.items.toList()
                        pasteClash = null
                        pasteClashStorage = null
                        if (target != null) {
                            FileCopier.start(context, items, target, FsPath.Root, move = FileClipboard.cut, onConflict = conflict)
                        }
                    }
                    TextButton(onClick = { start(CopyConflict.KEEP_BOTH) }, modifier = Modifier.fillMaxWidth()) {
                        Text(Tr.t("Keep both (number the new copy)"))
                    }
                    TextButton(onClick = { start(CopyConflict.REPLACE) }, modifier = Modifier.fillMaxWidth()) {
                        Text(Tr.t("Replace existing"))
                    }
                    TextButton(onClick = { start(CopyConflict.SKIP) }, modifier = Modifier.fillMaxWidth()) {
                        Text(Tr.t("Skip existing"))
                    }
                    TextButton(onClick = { pasteClash = null; pasteClashStorage = null }, modifier = Modifier.fillMaxWidth()) {
                        Text(Tr.t("Cancel"))
                    }
                }
            },
            confirmButton = {},
        )
    }

    if (aboutOpen) {
        val version = remember { UpdateChecker.currentVersion(context) }
        var update by remember { mutableStateOf<UpdateCheck?>(UpdateChecker.cached(context)) }
        LaunchedEffect(Unit) { update = UpdateChecker.checkIfDue(context) }
        val openUri = LocalUriHandler.current
        AlertDialog(
            onDismissRequest = { aboutOpen = false },
            title = { Text(Tr.t("About")) },
            text = {
                Column {
                    Text(Tr.t("File Manager"), style = MaterialTheme.typography.titleMedium)
                    Text("Version $version", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(Tr.t("Open source · GNU General Public License v3.0"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    when (val u = update) {
                        null -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(Tr.t("Checking for updates…"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        is UpdateCheck.UpToDate -> Text(
                            if (compareVersions(u.latest, u.current) < 0)
                                "Up to date — this build (${u.current}) is newer than the latest release (${u.latest})"
                            else "Up to date — ${u.latest} is the latest release",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        is UpdateCheck.Available -> Column {
                            Text("Update available: ${u.latest}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            Row {
                                TextButton(onClick = { openUri.openUri(u.apkUrl ?: u.pageUrl) }) {
                                    Text(if (u.apkUrl != null) Tr.t("Download APK") else Tr.t("Open release"))
                                }
                                TextButton(onClick = { openUri.openUri(u.pageUrl) }) { Text(Tr.t("Release page")) }
                            }
                        }
                        is UpdateCheck.Failed ->
                            Text("Could not check for updates: ${u.message}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = { openUri.openUri(UpdateChecker.REPO_URL) }) {
                        Text(Tr.t("GitHub — source code & releases"))
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(Tr.t("Made by"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(4.dp))
                    Text(Tr.t("Claude"), style = MaterialTheme.typography.bodyLarge)
                    Text(Tr.t("Nikos"), style = MaterialTheme.typography.bodyLarge)
                }
            },
            confirmButton = { TextButton(onClick = { aboutOpen = false }) { Text(Tr.t("Close")) } },
        )
    }

    homeMenu?.let { menu ->
        val dismiss = { homeMenu = null }
        val title = when (menu) {
            is HomeMenu.BookmarkMenu -> menu.bookmark.name
            is HomeMenu.StorageMenu -> menu.storage.name
            is HomeMenu.PairMenu -> menu.pair.name
            is HomeMenu.PasteTarget -> menu.title
        }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(title) },
            text = {
                Column {
                    when (menu) {
                        is HomeMenu.BookmarkMenu -> {
                            MenuRow(Tr.t("Open")) { dismiss(); onOpenBookmark(menu.bookmark) }
                            MenuRow(Tr.t("Remove bookmark")) {
                                store.deleteBookmark(menu.bookmark.id)
                                dismiss()
                                refresh++
                            }
                        }
                        is HomeMenu.StorageMenu -> {
                            MenuRow(Tr.t("Open")) { dismiss(); onOpenStorage(menu.storage.id) }
                            if (clip.isNotEmpty()) {
                                MenuRow(if (FileClipboard.cut) Tr.t("Move here (Paste)") else Tr.t("Paste here")) {
                                    dismiss()
                                    pasteInto(menu.storage.id)
                                }
                            }
                            MenuRow(Tr.t("Edit storage")) { dismiss(); onEditStorage(menu.storage.id) }
                            MenuRow(Tr.t("Delete storage")) { dismiss(); deleteStorage = menu.storage }
                        }
                        is HomeMenu.PairMenu -> {
                            MenuRow(Tr.t("Open")) { dismiss(); onOpenPair(menu.pair.id) }
                            MenuRow(Tr.t("Edit sync pair")) { dismiss(); onEditPair(menu.pair.id) }
                            MenuRow(Tr.t("Delete sync pair")) { dismiss(); deletePair = menu.pair }
                        }
                        is HomeMenu.PasteTarget -> {
                            MenuRow(Tr.t("Open")) { dismiss(); onOpenStorage(menu.storageId) }
                            if (clip.isNotEmpty()) {
                                MenuRow(if (FileClipboard.cut) Tr.t("Move here (Paste)") else Tr.t("Paste here")) {
                                    dismiss()
                                    pasteInto(menu.storageId)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = dismiss) { Text(Tr.t("Cancel")) } },
        )
    }
}

/** What a long press on a Home card offers. */
private sealed interface HomeMenu {
    data class BookmarkMenu(val bookmark: Bookmark) : HomeMenu
    data class StorageMenu(val storage: Storage) : HomeMenu
    data class PairMenu(val pair: PairConfig) : HomeMenu
    data class PasteTarget(val storageId: String, val title: String) : HomeMenu
}

@Composable
private fun MenuRow(text: String, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
    )
}

/** A ring icon with the used percentage, plus the numbers next to it. Tapping opens shared storage. */
@Composable
private fun StorageUsageCard(used: Long, total: Long, onClick: () -> Unit, onLongClick: () -> Unit) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val accent = MaterialTheme.colorScheme.primary
    val ratio = if (total > 0) (used.toFloat() / total.coerceAtLeast(1L)).coerceIn(0f, 1f) else 0f
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(68.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = 8.dp.toPx()
                    drawArc(track, startAngle = -90f, sweepAngle = 360f, useCenter = false, style = Stroke(stroke))
                    drawArc(accent, startAngle = -90f, sweepAngle = ratio * 360f, useCenter = false, style = Stroke(stroke, cap = StrokeCap.Round))
                }
                Text("${(ratio * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.width(16.dp))
            Column {
                Text(Tr.t("Storage"), style = MaterialTheme.typography.titleMedium)
                Text("${formatBytes(used)} used of ${formatBytes(total)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${formatBytes(total - used)} free", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun MediaTile(kind: MediaKind, stats: Pair<Int, Long>?, onClick: () -> Unit, modifier: Modifier) {
    Card(modifier.clickable(onClick = onClick)) {
        Column(
            Modifier.padding(vertical = 12.dp, horizontal = 8.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(mediaIcon(kind), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
            Spacer(Modifier.height(4.dp))
            Text(kind.label, style = MaterialTheme.typography.titleSmall)
            Text(
                stats?.let { "${it.first} · ${formatBytes(it.second)}" } ?: "…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

fun SyncMode.label(): String = when (this) {
    SyncMode.UPLOAD -> Tr.t("upload only")
    SyncMode.DOWNLOAD -> Tr.t("download only")
    SyncMode.TWO_WAY -> "two-way"
}

/** A Home section title that folds its list: tap to expand/collapse, item count shown while closed. */
@Composable
private fun CollapsibleHeader(title: String, count: Int, expanded: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = count > 0, onClick = onToggle)
            .padding(start = 20.dp, end = 16.dp, top = 20.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        if (count > 0) {
            Text(
                "$count",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Icon(
                if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
}
