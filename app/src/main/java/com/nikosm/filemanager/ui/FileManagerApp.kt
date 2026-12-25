package com.nikosm.filemanager.ui
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.delay
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.AppStore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.mutableStateListOf
import com.nikosm.filemanager.data.FileCopier
import androidx.compose.runtime.collectAsState
import com.nikosm.filemanager.i18n.Tr

import android.util.Base64
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.compose.ui.platform.LocalContext
import com.nikosm.filemanager.data.ClipEntry
import com.nikosm.filemanager.data.FileClipboard
import com.nikosm.filemanager.data.MediaKind
import com.nikosm.filemanager.data.StorageCategory
import com.nikosm.filemanager.data.SessionStore
import com.nikosm.filemanager.data.Prefs
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.ImmichApi
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.ui.theme.FileManagerTheme
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

const val LOCAL_STORAGE_ID = "local"      // shared storage root (needs all-files access)
const val APP_FILES_ID = "appfiles"        // the app's own external files dir

/** Path in the route as base64url, so folder names with '/', '%', '?' or spaces cannot break it. */
private fun encodePath(path: FsPath): String =
    Base64.encodeToString(path.toString().toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

private fun decodePath(encoded: String?): FsPath {
    if (encoded.isNullOrEmpty()) return FsPath.Root
    return try {
        FsPath.of(String(Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8))
    } catch (e: Exception) {
        FsPath.Root
    }
}

@Composable
fun FileManagerApp(
    openStorage: String? = null,
    openPath: String? = null,
    openAsFolder: Boolean = false,
    incoming: Incoming? = null,
    launchToken: Long = 0L,
) {
    val nav = rememberNavController()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Restore the last session once: browser tabs + clipboard, and start on the last folder
    // (the "browse" destination) unless there was none. See SessionStore.
    val restored = remember { SessionStore.load(context) }
    val restoredTabs: List<SavedTab> = remember {
        restored.tabs.mapNotNull { t ->
            val p = try {
                FsPath.of(t.path)
            } catch (e: Exception) {
                null
            }
            if (p == null) null else SavedTab(t.storageId, p, t.name, t.apps)
        }
    }
    val tabs = remember {
        val t = BrowserTabs()
        if (restoredTabs.isNotEmpty()) t.restore(restoredTabs, restored.active)
        if (FileClipboard.items.isEmpty() && restored.clip.isNotEmpty()) {
            val entries = restored.clip.mapNotNull { c ->
                try {
                    ClipEntry(c.storageId, FsPath.of(c.path))
                } catch (e: Exception) {
                    null
                }
            }
            if (entries.isNotEmpty()) FileClipboard.put(entries, cut = restored.cut)
        }
        t
    }
    val appsState = remember { AppsScreenState(context.applicationContext) }
    DisposableEffect(appsState) { onDispose { appsState.dispose() } }
    val startDestination = remember { if (restoredTabs.isNotEmpty()) "browse" else "home" }
    // Items waiting for the vault to be unlocked before they are moved in ("Move to vault").
    val vaultMoveQueue = remember { mutableStateListOf<ClipEntry>() }
    // Items copied into the vault from the picker; after a successful copy, ask about the originals.
    var vaultCopied by remember { mutableStateOf<List<ClipEntry>>(emptyList()) }
    var askRemoveOriginals by remember { mutableStateOf<List<ClipEntry>?>(null) }
    var vaultOutPaths by remember { mutableStateOf<List<FsPath>>(emptyList()) }
    var vaultOutStorage by remember { mutableStateOf<String?>(null) }
    var vaultExported by remember { mutableStateOf<List<FsPath>>(emptyList()) }
    var askRemoveEncrypted by remember { mutableStateOf<List<FsPath>?>(null) }
    var vaultRefresh by remember { mutableIntStateOf(0) }
    // A file another app shared in: the user picks the storage, then the folder, it is saved to.
    var incomingPending by remember { mutableStateOf<Incoming?>(null) }
    var incomingStorage by remember { mutableStateOf<String?>(null) }
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var pendingVaultLock by remember { mutableStateOf(false) }
    val vaultTransfer by FileCopier.vaultTransfer.collectAsState()

    // Copy/move/export results are handled here, not in a screen's callback: a vault copy that
    // finishes while another screen (Home, media …) is open still asks the right question, and
    // the copied/exported flags never stay behind to fire on an unrelated transfer.
    LaunchedEffect(Unit) {
        FileCopier.finished.collect { cs ->
            if (vaultCopied.isNotEmpty()) {
                val copied = vaultCopied
                vaultCopied = emptyList()
                if (!cs.failed) askRemoveOriginals = copied
            }
            if (vaultExported.isNotEmpty()) {
                val exported = vaultExported
                vaultExported = emptyList()
                if (!cs.failed) askRemoveEncrypted = exported
            }
        }
    }

    // Leaving the vault (or the idle timer) asks to lock it. While a copy/move that touches the
    // vault is running the lock waits: locking mid-transfer would make FileCopier's vault
    // reads/writes fail with "vault locked". The lock happens as soon as the transfer ends.
    fun lockVault() {
        if (FileCopier.vaultTransfer.value) pendingVaultLock = true
        else com.nikosm.filemanager.vault.VaultManager.lock()
    }
    LaunchedEffect(vaultTransfer, pendingVaultLock) {
        if (pendingVaultLock && !vaultTransfer) {
            pendingVaultLock = false
            com.nikosm.filemanager.vault.VaultManager.lock()
        }
    }

    val navRoute = nav.currentBackStackEntryAsState().value?.destination?.route
    // Leaving the vault (any route except the browser/viewers/vault screens) locks it.
    LaunchedEffect(navRoute) {
        val r = navRoute ?: return@LaunchedEffect
        val keepsVault = r.startsWith("browse") || r.startsWith("image") || r.startsWith("text") || r.startsWith("pdf") ||
            r.startsWith("play") || r.startsWith("archive") || r.startsWith("vault")
        if (!keepsVault && com.nikosm.filemanager.vault.VaultManager.isUnlocked()) {
            lockVault()
        }
    }
    val vaultUnlocked by com.nikosm.filemanager.vault.VaultManager.unlocked.collectAsState()
    val activeTabStorage = tabs.active?.storageId
    // Lock the vault as soon as the active tab is not the vault (tab switch, back to Home, close).
    LaunchedEffect(activeTabStorage, tabs.tabs.size) {
        if (activeTabStorage != FsFactory.STORAGE_VAULT && com.nikosm.filemanager.vault.VaultManager.isUnlocked()) {
            lockVault()
        }
    }
    // Persist tabs + clipboard on every change.
    val tabSnapshot = tabs.tabs.toList()
    val activeIndex = tabSnapshot.indexOfFirst { it.id == tabs.activeId }
    val clipSnapshot = FileClipboard.items.toList()
    val clipCut = FileClipboard.cut
    LaunchedEffect(tabSnapshot, activeIndex, clipSnapshot, clipCut) {
        SessionStore.save(
            context,
            SessionStore.State(
                tabs = tabSnapshot.map { SessionStore.Tab(it.storageId, it.path.toString(), it.name, it.apps) },
                active = activeIndex,
                clip = clipSnapshot.map { SessionStore.Tab(it.storageId, it.path.toString()) },
                cut = clipCut,
            ),
        )
    }

    // Back out of the browser to Home (browse can be the start destination after a restore).
    val leaveBrowser: () -> Unit = {
        if (!nav.popBackStack()) {
            nav.navigate("home") { launchSingleTop = true }
        }
    }
    // Back to the Home (main) screen: pop to it if it is on the stack, else start it with a clean stack.
    val goHome: () -> Unit = {
        if (!nav.popBackStack("home", inclusive = false)) {
            nav.navigate("home") {
                popUpTo(nav.graph.id) { inclusive = true }
                launchSingleTop = true
            }
        }
    }
    // The "Main" tab chip: back to the Home screen.
    val openMain: () -> Unit = { goHome() }

    // Vault auto-lock after a few minutes without any touch: go Home (leaving the vault locks it).
    val vaultLockMinutes by Prefs.vaultLockMinutes.collectAsState()
    LaunchedEffect(vaultUnlocked, vaultLockMinutes) {
        // 0 = never auto-lock (the vault still locks when leaving it, switching tabs or backgrounding).
        if (!vaultUnlocked || vaultLockMinutes <= 0) return@LaunchedEffect
        lastTouch = System.currentTimeMillis()
        while (true) {
            delay(5_000L)
            if (System.currentTimeMillis() - lastTouch >= vaultLockMinutes * 60_000L) {
                // Wait for a vault transfer to finish instead of breaking it (see lockVault).
                if (FileCopier.vaultTransfer.value) continue
                goHome()
                break
            }
        }
    }
    // A launcher shortcut carries the file to open in the launch intent. Each launch intent has
    // its own token, so a later shortcut / share arriving through onNewIntent is handled again.
    var shortcutHandledToken by rememberSaveable { mutableLongStateOf(Long.MIN_VALUE) }
    LaunchedEffect(launchToken) {
        if (shortcutHandledToken != launchToken && openStorage != null && openPath != null) {
            shortcutHandledToken = launchToken
            val p = try {
                FsPath.of(openPath)
            } catch (e: Exception) {
                FsPath.Root
            }
            val enc = encodePath(p)
            val route = when {
                isImage(p.name) -> "image?storage=$openStorage&path=$enc"
                isText(p.name) -> "text?storage=$openStorage&path=$enc"
                isPdf(p.name) -> "pdf?storage=$openStorage&path=$enc"
                isMedia(p.name) -> "play?storage=$openStorage&path=$enc&video=${if (isVideo(p.name)) 1 else 0}"
                isArchive(p.name) -> "archive?storage=$openStorage&path=$enc"
                isApkPackage(p.name) -> "install?storage=$openStorage&path=$enc"
                else -> {
                    tabs.open(openStorage, if (openAsFolder) p else p.parent ?: FsPath.Root)
                    "browse"
                }
            }
            nav.navigate(route) { launchSingleTop = true }
        }
    }

    // Files shared into the app are saved to the last folder (or Download on a fresh start);
    // a file opened from another app (archive or APK) is copied into app files — archives go to
    // the archive viewer, APK / APKS / APK+ go to the installer screen.
    var incomingHandledToken by rememberSaveable { mutableLongStateOf(Long.MIN_VALUE) }
    LaunchedEffect(launchToken) {
        if (incoming != null && incomingHandledToken != launchToken) {
            incomingHandledToken = launchToken
            if (incoming.archive) {
                val path = copyIncomingArchive(context, incoming.uris.first())
                if (path != null) {
                    // The MIME type is authoritative: a package-archive opened from another app
                    // goes to the installer even when its DISPLAY_NAME lacks .apk (e.g. "download"
                    // or a hash). Fall back to the extension when the MIME type is missing.
                    val route = if (incoming.mimeType?.equals("application/vnd.android.package-archive", ignoreCase = true) == true || isApkPackage(path.name)) "install" else "archive"
                    nav.navigate("$route?storage=$APP_FILES_ID&path=${encodePath(path)}")
                } else {
                    Toast.makeText(context, Tr.t("Could not open that file"), Toast.LENGTH_LONG).show()
                }
            } else {
                // Ask where to save it instead of dropping it into whichever folder is open.
                incomingStorage = null
                incomingPending = incoming
            }
        }
    }
    FileManagerTheme {
        NavHost(
            navController = nav,
            startDestination = startDestination,
            modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent()
                        lastTouch = System.currentTimeMillis()
                    }
                }
            },
        ) {
            composable("home") {
                HomeScreen(
                    onOpenVault = { nav.navigate("vault") },
                    onOpenImmich = { nav.navigate("immich") },
                    onOpenStorage = { id ->
                        tabs.open(id)
                        nav.navigate("browse")
                    },
                    onOpenStorageAnalysis = { nav.navigate("storage") },
                    onOpenMedia = { kind -> nav.navigate("media?kind=${kind.name}") },
                    onAddStorage = { nav.navigate("addStorage") },
                    onOpenPair = { id -> nav.navigate("pair?id=$id") },
                    onEditPair = { id -> nav.navigate("addPair?edit=$id") },
                    onAddPair = { nav.navigate("addPair") },
                    onOpenApps = {
                        tabs.openApps()
                        nav.navigate("browse")
                    },
                    onEditStorage = { id -> nav.navigate("addStorage?edit=$id") },
                    onOpenBookmark = { bookmark ->
                        tabs.open(bookmark.storageId, bookmark.path)
                        nav.navigate("browse")
                    },
                    onOpenTrash = { nav.navigate("trash") },
                    onOpenSearch = { nav.navigate("search") },
                    onOpenSettings = { nav.navigate("settings") },
                    tabStrip = {
                        BrowserTabStrip(
                            tabs = tabs,
                            mainActive = true,
                            onSelect = { nav.navigate("browse") { launchSingleTop = true } },
                            onCreated = { nav.navigate("browse") { launchSingleTop = true } },
                        )
                    },
                )
            }
            composable(
                route = "media?kind={kind}",
                arguments = listOf(navArgument("kind") { type = NavType.StringType }),
            ) { entry ->
                val kind = try {
                    MediaKind.valueOf(entry.arguments?.getString("kind") ?: MediaKind.VIDEO.name)
                } catch (e: Exception) {
                    MediaKind.VIDEO
                }
                MediaScreen(
                    kind = kind,
                    onOpenImage = { sid, file -> nav.navigate("image?storage=$sid&path=${encodePath(file)}&gallery=1") },
                    onPlay = { sid, file -> nav.navigate("play?storage=$sid&path=${encodePath(file)}&video=${if (kind == MediaKind.VIDEO) 1 else 0}") },
                    onBack = { nav.popBackStack() },
                )
            }
            composable("storage") {
                StorageScreen(
                    onBack = { nav.popBackStack() },
                    onOpenCategory = { cat -> nav.navigate("storageFiles?category=${cat.name}") },
                    onOpenLarge = { nav.navigate("storageFiles") },
                    onOpenSystem = {
                        tabs.open(FsFactory.STORAGE_SYSTEM)
                        nav.navigate("browse")
                    },
                )
            }
            composable(
                route = "storageFiles?category={category}",
                arguments = listOf(navArgument("category") { type = NavType.StringType; defaultValue = "" }),
            ) { entry ->
                val catName = entry.arguments?.getString("category").orEmpty()
                val cat = StorageCategory.entries.firstOrNull { it.name == catName }
                StorageFilesScreen(
                    category = cat,
                    onBack = { nav.popBackStack() },
                    onOpenFolder = { storageId, path ->
                        tabs.open(storageId, path)
                        nav.navigate("browse")
                    },
                )
            }
            composable(
                route = "addStorage?edit={edit}",
                arguments = listOf(navArgument("edit") { type = NavType.StringType; defaultValue = "" }),
            ) { entry ->
                AddStorageScreen(
                    onDone = { nav.popBackStack() },
                    editId = entry.arguments?.getString("edit")?.takeIf { it.isNotEmpty() },
                )
            }
            composable("settings") {
                SettingsScreen(
                    tabs = tabs,
                    onBack = { nav.popBackStack() },
                    onOpenPair = { id -> nav.navigate("pair?id=$id") },
                    onOpenVaultSettings = { nav.navigate("vaultSettings") },
                    onOpenVaultPassword = { nav.navigate("vaultPassword") },
                    onOpenVaultTrash = { nav.navigate("vaultTrash") },
                    onOpenBackup = { nav.navigate("backup") },
                )
            }
            composable("backup") { BackupScreen(onBack = { nav.popBackStack() }) }
            composable("vaultSettings") {
                VaultSettingsScreen(onBack = { nav.popBackStack() }, onOpenVault = { nav.navigate("vault") })
            }
            composable("vaultPassword") {
                VaultPasswordScreen(onBack = { nav.popBackStack() }, onOpenVault = { nav.navigate("vault") })
            }
            composable("vaultTrash") {
                VaultTrashScreen(onBack = { nav.popBackStack() }, onOpenVault = { nav.navigate("vault") })
            }
            composable("vaultAdd") {
                VaultAddScreen(onDone = { nav.popBackStack() }, onAdded = { vaultCopied = it })
            }
            composable("search") {
                SearchScreen(
                    onBack = { nav.popBackStack() },
                    onOpen = { sid, path, isDir ->
                        tabs.open(sid, if (isDir) path else path.parent ?: FsPath.Root)
                        nav.navigate("browse")
                    },
                )
            }
            composable("trash") {
                TrashScreen(onBack = { nav.popBackStack() })
            }
            composable("immich") {
                ImmichScreen(
                    onBack = { nav.popBackStack() },
                    onOpenImage = { file -> nav.navigate("image?storage=${ImmichApi.STORAGE_ID}&path=${encodePath(file)}") },
                    onOpenVideo = { file -> nav.navigate("play?storage=${ImmichApi.STORAGE_ID}&path=${encodePath(file)}&video=1") },
                )
            }
            composable("vault") {
                VaultScreen(
                    onBack = { goHome() },
                    onOpen = {
                        tabs.open(FsFactory.STORAGE_VAULT, FsPath.Root)
                        nav.navigate("browse") {
                            popUpTo("vault") { inclusive = true }
                            launchSingleTop = true
                        }
                        if (vaultMoveQueue.isNotEmpty()) {
                            val entries = vaultMoveQueue.toList()
                            vaultMoveQueue.clear()
                            if (!FileCopier.busy) {
                                FileCopier.start(context, entries, FsFactory.STORAGE_VAULT, FsPath.Root, move = true)
                            }
                        }
                    },
                )
            }
            composable("browse") {
                val tab = tabs.active
                // Read the current destination here (snapshot state) so a screen that is being
                // navigated away from does not act on the vault lock it just triggered.
                val here = nav.currentBackStackEntryAsState().value?.destination?.route
                if (tab == null) {
                    // No tab left (last one was closed): back to Home.
                    LaunchedEffect(Unit) { leaveBrowser() }
                } else if (tab.apps) {
                    // The Apps screen as a tab, with the same tab strip and top bar as a folder.
                    AppsScreen(
                        state = appsState,
                        onBack = { leaveBrowser() },
                        onInstall = { sid, file -> nav.navigate("install?storage=$sid&path=${encodePath(file)}") },
                        tabStrip = { BrowserTabStrip(tabs, onMain = { openMain() }) },
                    )
                } else if (tab.storageId == FsFactory.STORAGE_VAULT && !vaultUnlocked) {
                    // Vault tab restored after a restart, or locked on background: unlock first.
                    // Only while this destination is the top: going Home locks the vault first,
                    // and the leaving screen must not redirect to "vault" during the transition.
                    if (here == "browse") {
                        LaunchedEffect(Unit) { nav.navigate("vault") { popUpTo("browse") { inclusive = true } } }
                    }
                } else {
                    BrowserScreen(
                        storageId = tab.storageId,
                        path = tab.path,
                        onNavigate = { next ->
                            if (tab.storageId == FsFactory.STORAGE_LOCAL && next.segments == listOf(com.nikosm.filemanager.vault.VaultManager.DIR_NAME) &&
                                com.nikosm.filemanager.vault.VaultManager.exists(context)
                            ) {
                                nav.navigate("vault")
                            } else {
                                tabs.navigate(tab.id, next)
                            }
                        },
                        onExit = {
                            if (tab.storageId == FsFactory.STORAGE_VAULT) {
                                lockVault()
                                goHome()
                            } else {
                                leaveBrowser()
                            }
                        },
                        onPlay = { file, isVideoFile -> nav.navigate("play?storage=${tab.storageId}&path=${encodePath(file)}&video=${if (isVideoFile) 1 else 0}") },
                        onOpenImage = { file -> nav.navigate("image?storage=${tab.storageId}&path=${encodePath(file)}") },
                        onOpenText = { file -> nav.navigate("text?storage=${tab.storageId}&path=${encodePath(file)}") },
                        onOpenPdf = { file -> nav.navigate("pdf?storage=${tab.storageId}&path=${encodePath(file)}") },
                        onOpenArchive = { file -> nav.navigate("archive?storage=${tab.storageId}&path=${encodePath(file)}") },
                        onInstall = { file -> nav.navigate("install?storage=${tab.storageId}&path=${encodePath(file)}") },
                        tabStrip = { BrowserTabStrip(tabs, onMain = { openMain() }) },
                        onVaultTrash = { nav.navigate("vaultTrash") },
                        onAddFromStorage = if (tab.storageId == FsFactory.STORAGE_VAULT) ({ nav.navigate("vaultAdd") }) else null,
                        onMoveToVault = if (tab.storageId != FsFactory.STORAGE_VAULT) ({ p ->
                            val entries = listOf(ClipEntry(tab.storageId, p))
                            if (com.nikosm.filemanager.vault.VaultManager.isUnlocked()) {
                                if (!FileCopier.busy) {
                                    FileCopier.start(context, entries, FsFactory.STORAGE_VAULT, FsPath.Root, move = true)
                                }
                            } else {
                                vaultMoveQueue.clear()
                                vaultMoveQueue.addAll(entries)
                                nav.navigate("vault")
                            }
                        }) else null,
                        onMoveOutOfVault = if (tab.storageId == FsFactory.STORAGE_VAULT) ({ p ->
                            vaultOutPaths = listOf(p)
                            vaultOutStorage = null
                        }) else null,
                        refreshKey = vaultRefresh,
                    )
                }
            }
            composable(
                route = "archive?storage={storage}&path={path}&xstorage={xstorage}&xpath={xpath}",
                arguments = listOf(
                    navArgument("storage") { type = NavType.StringType },
                    navArgument("path") { type = NavType.StringType },
                    navArgument("xstorage") { type = NavType.StringType; defaultValue = "" },
                    navArgument("xpath") { type = NavType.StringType; defaultValue = "" },
                ),
            ) { entry ->
                val aSid = entry.arguments?.getString("storage") ?: APP_FILES_ID
                val aPath = decodePath(entry.arguments?.getString("path"))
                // Where an extraction of a nested archive goes: the folder of the outer archive
                // (passed along as xstorage/xpath while browsing archives inside the temp folder).
                val xSid = entry.arguments?.getString("xstorage")?.takeIf { it.isNotEmpty() }
                val xEnc = entry.arguments?.getString("xpath")
                val extractTo = if (xSid != null && !xEnc.isNullOrEmpty()) xSid to decodePath(xEnc) else null
                ArchiveScreen(
                    storageId = aSid,
                    path = aPath,
                    onBack = { nav.popBackStack() },
                    extractTo = extractTo,
                    onOpenKind = { kind, sid, file ->
                        val enc = encodePath(file)
                        val route = when (kind) {
                            "archive" -> {
                                val dest = extractTo ?: (aSid to (aPath.parent ?: FsPath.Root))
                                "archive?storage=$sid&path=$enc&xstorage=${dest.first}&xpath=${encodePath(dest.second)}"
                            }
                            "text" -> "text?storage=$sid&path=$enc"
                            "image" -> "image?storage=$sid&path=$enc&gallery=0"
                            "pdf" -> "pdf?storage=$sid&path=$enc"
                            "video" -> "play?storage=$sid&path=$enc&video=1"
                            else -> "play?storage=$sid&path=$enc&video=0"
                        }
                        nav.navigate(route)
                    },
                )
            }
            composable(
                route = "image?storage={storage}&path={path}&gallery={gallery}",
                arguments = listOf(
                    navArgument("storage") { type = NavType.StringType },
                    navArgument("path") { type = NavType.StringType },
                    navArgument("gallery") { type = NavType.StringType; defaultValue = "0" },
                ),
            ) { entry ->
                ImageViewerScreen(
                    storageId = entry.arguments?.getString("storage") ?: APP_FILES_ID,
                    path = decodePath(entry.arguments?.getString("path")),
                    onBack = { nav.popBackStack() },
                    fromGallery = entry.arguments?.getString("gallery") == "1",
                )
            }
            composable(
                route = "text?storage={storage}&path={path}",
                arguments = listOf(
                    navArgument("storage") { type = NavType.StringType },
                    navArgument("path") { type = NavType.StringType },
                ),
            ) { entry ->
                TextEditorScreen(
                    storageId = entry.arguments?.getString("storage") ?: APP_FILES_ID,
                    path = decodePath(entry.arguments?.getString("path")),
                    onBack = { nav.popBackStack() },
                )
            }
            composable(
                route = "pdf?storage={storage}&path={path}",
                arguments = listOf(
                    navArgument("storage") { type = NavType.StringType },
                    navArgument("path") { type = NavType.StringType },
                ),
            ) { entry ->
                PdfViewerScreen(
                    storageId = entry.arguments?.getString("storage") ?: APP_FILES_ID,
                    path = decodePath(entry.arguments?.getString("path")),
                    onBack = { nav.popBackStack() },
                )
            }
            composable(
                route = "play?storage={storage}&path={path}&video={video}",
                arguments = listOf(
                    navArgument("storage") { type = NavType.StringType },
                    navArgument("path") { type = NavType.StringType },
                    navArgument("video") { type = NavType.IntType; defaultValue = 0 },
                ),
            ) { entry ->
                PlayerScreen(
                    storageId = entry.arguments?.getString("storage") ?: LOCAL_STORAGE_ID,
                    path = decodePath(entry.arguments?.getString("path")),
                    onBack = { nav.popBackStack() },
                    forceVideo = (entry.arguments?.getInt("video") ?: 0) == 1,
                )
            }
            composable("apps") {
                AppsScreen(
                    state = appsState,
                    onBack = { nav.popBackStack() },
                    onInstall = { sid, file -> nav.navigate("install?storage=$sid&path=${encodePath(file)}") },
                )
            }
            composable(
                route = "install?storage={storage}&path={path}",
                arguments = listOf(
                    navArgument("storage") { type = NavType.StringType },
                    navArgument("path") { type = NavType.StringType },
                ),
            ) { entry ->
                InstallerScreen(
                    storageId = entry.arguments?.getString("storage") ?: LOCAL_STORAGE_ID,
                    path = decodePath(entry.arguments?.getString("path")),
                    onBack = { nav.popBackStack() },
                )
            }
            composable(
                route = "addPair?edit={edit}",
                arguments = listOf(navArgument("edit") { type = NavType.StringType; defaultValue = "" }),
            ) { entry ->
                AddPairScreen(
                    onDone = { nav.popBackStack() },
                    editId = entry.arguments?.getString("edit")?.takeIf { it.isNotEmpty() },
                )
            }
            composable(
                route = "pair?id={id}",
                arguments = listOf(navArgument("id") { type = NavType.StringType }),
            ) { entry ->
                PairScreen(
                    pairId = entry.arguments?.getString("id") ?: "",
                    onBack = { nav.popBackStack() },
                    onEdit = { nav.navigate("addPair?edit=${entry.arguments?.getString("id") ?: ""}") },
                )
            }
        }
        if (vaultOutPaths.isNotEmpty() && vaultOutStorage == null) {
            val outStore = remember { AppStore(context) }
            val choices = buildList {
                if (FsFactory.hasSharedAccess()) add(FsFactory.STORAGE_LOCAL to Tr.t("Internal storage"))
                add(FsFactory.STORAGE_APP_FILES to Tr.t("App files"))
                for (v in FsFactory.removableVolumes(context)) add(v.id to v.label)
                for (st in outStore.storages()) add(st.id to st.name)
            }
            AlertDialog(
                onDismissRequest = { vaultOutPaths = emptyList() },
                title = { Text(Tr.t("Move out of vault")) },
                text = {
                    Column {
                        Text(Tr.t("Choose where to put the decrypted copy:"))
                        for ((id, name) in choices) {
                            TextButton(onClick = { vaultOutStorage = id }) { Text(name) }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { vaultOutPaths = emptyList() }) { Text(Tr.t("Cancel")) } },
            )
        }
        val outSid = vaultOutStorage
        if (vaultOutPaths.isNotEmpty() && outSid != null) {
            val outStore = remember { AppStore(context) }
            val outLabel = when {
                outSid == FsFactory.STORAGE_LOCAL -> Tr.t("Internal storage")
                outSid == FsFactory.STORAGE_APP_FILES -> Tr.t("App files")
                outSid.startsWith("volume:") -> FsFactory.removableVolumes(context).firstOrNull { it.id == outSid }?.label ?: outSid
                else -> outStore.storage(outSid)?.name ?: outSid
            }
            FolderPickerDialog(
                title = Tr.t("Move out of vault"),
                subtitle = outLabel,
                open = { FsFactory.openPrivate(context, outStore, outSid) ?: error(Tr.t("storage not available")) },
                start = FsPath.Root,
                allowRoot = true,
                onDismiss = {
                    vaultOutStorage = null
                    vaultOutPaths = emptyList()
                },
                onPicked = { dest ->
                    val entries = vaultOutPaths.map { ClipEntry(FsFactory.STORAGE_VAULT, it) }
                    if (entries.isNotEmpty() && !FileCopier.busy) {
                        FileCopier.start(context, entries, outSid, dest, move = false)
                        vaultExported = vaultOutPaths
                    }
                    vaultOutStorage = null
                    vaultOutPaths = emptyList()
                },
            )
        }
        val pendIn = incomingPending
        if (pendIn != null && incomingStorage == null) {
            val inStore = remember { AppStore(context) }
            val choices = buildList {
                if (FsFactory.hasSharedAccess()) add(FsFactory.STORAGE_LOCAL to Tr.t("Internal storage"))
                add(FsFactory.STORAGE_APP_FILES to Tr.t("App files"))
                for (v in FsFactory.removableVolumes(context)) add(v.id to v.label)
                for (st in inStore.storages()) add(st.id to st.name)
            }
            AlertDialog(
                onDismissRequest = { incomingPending = null },
                title = { Text(Tr.t("Save to…")) },
                text = {
                    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                        Text(Tr.t("Choose where to save the shared files:"))
                        for ((id, name) in choices) {
                            TextButton(onClick = { incomingStorage = id }) { Text(name) }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { incomingPending = null }) { Text(Tr.t("Cancel")) } },
            )
        }
        val inSid = incomingStorage
        if (pendIn != null && inSid != null) {
            val inStore = remember { AppStore(context) }
            val inLabel = when {
                inSid == FsFactory.STORAGE_LOCAL -> Tr.t("Internal storage")
                inSid == FsFactory.STORAGE_APP_FILES -> Tr.t("App files")
                inSid.startsWith("volume:") -> FsFactory.removableVolumes(context).firstOrNull { it.id == inSid }?.label ?: inSid
                else -> inStore.storage(inSid)?.name ?: inSid
            }
            FolderPickerDialog(
                title = Tr.t("Save to…"),
                subtitle = inLabel,
                open = { FsFactory.openPrivate(context, inStore, inSid) ?: error(Tr.t("storage not available")) },
                start = FsPath.Root,
                allowRoot = true,
                onDismiss = {
                    incomingStorage = null
                    incomingPending = null
                },
                onPicked = { dest ->
                    val uris = pendIn.uris
                    incomingStorage = null
                    incomingPending = null
                    scope.launch {
                        saveIncoming(context, uris, inSid, dest)
                            .onSuccess { n ->
                                val where = if (dest.isRoot) inLabel else dest.name
                                Toast.makeText(context, "Saved $n file${if (n == 1) "" else "s"} to $where", Toast.LENGTH_SHORT).show()
                            }
                            .onFailure { e ->
                                Toast.makeText(context, "Could not save: ${e.message ?: e::class.simpleName}", Toast.LENGTH_LONG).show()
                            }
                    }
                },
            )
        }
        askRemoveEncrypted?.let { paths ->
            AlertDialog(
                onDismissRequest = { askRemoveEncrypted = null },
                title = { Text(Tr.t("Copied out of vault")) },
                text = { Text(Tr.t("Copied out of the vault. Remove the encrypted copy?")) },
                confirmButton = {
                    TextButton(onClick = {
                        askRemoveEncrypted = null
                        scope.launch {
                            val failures = withContext(Dispatchers.IO) {
                                val failed = ArrayList<String>()
                                val vfs = com.nikosm.filemanager.vault.VaultManager.fs(context)
                                if (vfs == null) {
                                    failed += Tr.t("Vault is locked")
                                } else {
                                    for (path in paths) {
                                        try {
                                            val st = vfs.stat(path)
                                            vfs.delete(path, recursive = st.isDirectory)
                                        } catch (e: Exception) {
                                            failed += "${path.name}: ${e.message ?: e::class.simpleName}"
                                        }
                                    }
                                }
                                failed
                            }
                            vaultRefresh++
                            if (failures.isNotEmpty()) {
                                Toast.makeText(context, Tr.t("Could not remove:") + " " + failures.first(), Toast.LENGTH_LONG).show()
                            }
                        }
                    }) { Text(Tr.t("Yes")) }
                },
                dismissButton = { TextButton(onClick = { askRemoveEncrypted = null }) { Text(Tr.t("No")) } },
            )
        }
        askRemoveOriginals?.let { items ->
            AlertDialog(
                onDismissRequest = { askRemoveOriginals = null },
                title = { Text(Tr.t("Copied to vault")) },
                text = { Text(Tr.t("Copied to the vault. Remove the original (unencrypted) file?")) },
                confirmButton = {
                    TextButton(onClick = {
                        askRemoveOriginals = null
                        scope.launch {
                            val failures = withContext(Dispatchers.IO) {
                                val failed = ArrayList<String>()
                                val appStore = AppStore(context)
                                for (e in items) {
                                    try {
                                        val fs = FsFactory.openPrivate(context, appStore, e.storageId)
                                        try {
                                            if (fs == null) {
                                                failed += "${e.path.name}: " + Tr.t("Storage not available")
                                            } else {
                                                val st = fs.stat(e.path)
                                                fs.delete(e.path, recursive = st.isDirectory)
                                            }
                                        } finally {
                                            FsFactory.close(fs)
                                        }
                                    } catch (ex: Exception) {
                                        failed += "${e.path.name}: ${ex.message ?: ex::class.simpleName}"
                                    }
                                }
                                failed
                            }
                            if (failures.isNotEmpty()) {
                                Toast.makeText(context, Tr.t("Could not remove:") + " " + failures.first(), Toast.LENGTH_LONG).show()
                            }
                        }
                    }) { Text(Tr.t("Yes")) }
                },
                dismissButton = {
                    TextButton(onClick = { askRemoveOriginals = null }) { Text(Tr.t("No")) }
                },
            )
        }
    }
}
