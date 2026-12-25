@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.provider.Settings
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nikosm.filemanager.apps.BackupStatus
import com.nikosm.filemanager.apps.InstallBus
import com.nikosm.filemanager.apps.InstallConfirm
import com.nikosm.filemanager.apps.InstallEvent
import com.nikosm.filemanager.apps.InstalledApp
import com.nikosm.filemanager.apps.backupApk
import com.nikosm.filemanager.apps.backupApkPlus
import com.nikosm.filemanager.apps.backupDir
import com.nikosm.filemanager.apps.backupStatusFor
import com.nikosm.filemanager.apps.hasUsageAccess
import com.nikosm.filemanager.apps.loadInstalledApps
import com.nikosm.filemanager.apps.parseBackupName
import com.nikosm.filemanager.apps.uninstallApp
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.fs.FsPath
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Installed apps with their sizes. Each app can be backed up as a plain APK (base only) or as
 * APK+ (.apks zip with base + every split). Backups land in Download/AppBackups and are listed
 * here with an Install button that opens [InstallerScreen].
 */
/** Which installed apps are listed (chosen from the ⋮ menu). */
internal enum class AppFilter { ALL, USER, SYSTEM }

/** Sort order for the Installed tab. */
internal enum class AppSort { NAME, SIZE, INSTALLED }

/** Sort order for the Backups tab. */
internal enum class BackupSort { NAME, SIZE, DATE }

/** Backup file paired with metadata loaded on IO, avoiding main-thread stat() calls. */
internal data class BackupItem(val file: File, val size: Long, val modified: Long)

/**
 * Holds all AppsScreen state so it survives switching browser tabs. AppsScreen is composed under
 * the "browse" route and is removed from the composition whenever another tab is selected, which
 * would otherwise cancel [scope] mid-backup and wipe tab, filter, sort, query and the loaded
 * apps/backups caches. The state is remembered by FileManagerApp, which stays composed for the
 * lifetime of the activity.
 */
class AppsScreenState(context: Context) {
    private val appContext = context.applicationContext
    /** Coroutine scope that outlives a single tab selection, so in-flight backups survive. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val snack = SnackbarHostState()
    // Two tabs: the installed apps, and the backups in Download/AppBackups.
    var tab by mutableIntStateOf(0)
    internal var filter by mutableStateOf(AppFilter.USER)
    internal var appSort by mutableStateOf(AppSort.NAME)
    var appDesc by mutableStateOf(false)
    internal var backupSort by mutableStateOf(BackupSort.NAME)
    var backupDesc by mutableStateOf(false)
    val installedListState = LazyListState()
    val backupsListState = LazyListState()
    var query by mutableStateOf("")
    var usageOk by mutableStateOf(hasUsageAccess(appContext))
    // `refresh` reloads the installed apps; `backupRefresh` reloads backups + details only.
    var refresh by mutableIntStateOf(0)
    var backupRefresh by mutableIntStateOf(0)
    // Apps being backed up right now (several may run at once, at most 4 copies in parallel).
    val busy = mutableStateListOf<String>()
    val backupGate = Semaphore(4)
    // Names of the backups finished in this run, for one summary snackbar when all are done.
    val doneNames = mutableStateListOf<String>()
    internal var backups by mutableStateOf<List<BackupItem>>(emptyList())
    var pickingApk by mutableStateOf(false)
    // Search field is toggled from the top-bar icon, like the browser.
    var searchOpen by mutableStateOf(false)
    // Long-press menu of a backup row (its absolute path), and the backup waiting for a delete OK.
    var backupMenu by mutableStateOf<String?>(null)
    // Long-press menu of an installed-app row (its package name).
    var appMenu by mutableStateOf<String?>(null)
    var pendingDelete by mutableStateOf<File?>(null)
    var apps by mutableStateOf<List<InstalledApp>?>(null)
    internal var backupDetails by mutableStateOf<Map<String, BackupDetails>>(emptyMap())
    private var lastAppsRefresh = -1
    private var lastBackupRefresh = -1
    private var lastDetailsApps: List<InstalledApp>? = null
    private var lastDetailsBackups: List<BackupItem>? = null
    private var appsJob: Job? = null
    private var backupsJob: Job? = null
    private var detailsJob: Job? = null

    fun loadAppsIfNeeded() {
        if (lastAppsRefresh == refresh) return
        lastAppsRefresh = refresh
        appsJob?.cancel()
        appsJob = scope.launch {
            apps = withContext(Dispatchers.IO) { loadInstalledApps(appContext, true) }
        }
    }

    fun loadBackupsIfNeeded() {
        if (lastBackupRefresh == backupRefresh) return
        lastBackupRefresh = backupRefresh
        backupsJob?.cancel()
        backupsJob = scope.launch {
            backups = withContext(Dispatchers.IO) {
                val dir = backupDir()
                dir.listFiles { f -> f.isFile && isApkPackage(f.name) }
                    ?.map { BackupItem(it, it.length(), it.lastModified()) }
                    ?.sortedByDescending { it.modified } ?: emptyList()
            }
        }
    }

    fun loadDetailsIfNeeded() {
        val appsSnap = apps
        val backupsSnap = backups
        if (lastDetailsApps === appsSnap && lastDetailsBackups === backupsSnap) return
        lastDetailsApps = appsSnap
        lastDetailsBackups = backupsSnap
        detailsJob?.cancel()
        detailsJob = scope.launch {
            backupDetails = withContext(Dispatchers.IO) {
                val installed = appsSnap.orEmpty().associateBy { it.packageName }
                val pm = appContext.packageManager
                val out = HashMap<String, BackupDetails>()
                for (item in backupsSnap) {
                    val f = item.file
                    var pkg: String? = null
                    var icon: Bitmap? = null
                    if (extensionOf(f.name) == "apk" || extensionOf(f.name) == "apk+") {
                        try {
                            val info = pm.getPackageArchiveInfo(f.absolutePath, 0)
                            val ai = info?.applicationInfo
                            if (info != null && ai != null) {
                                pkg = info.packageName
                                ai.sourceDir = f.absolutePath
                                ai.publicSourceDir = f.absolutePath
                                icon = ai.loadIcon(pm).toBitmap(96, 96)
                            }
                        } catch (e: Exception) {
                        }
                    }
                    if (pkg == null) pkg = parseBackupName(f.name)?.packageName
                    val inst = pkg?.let { installed[it] }
                    if (inst?.icon != null) icon = inst.icon
                    out[f.absolutePath] = BackupDetails(icon, inst?.versionName)
                }
                out
            }
        }
    }

    fun dispose() {
        scope.cancel()
    }
}

@Composable
fun AppsScreen(
    state: AppsScreenState,
    onBack: () -> Unit,
    onInstall: (storageId: String, path: FsPath) -> Unit,
    /** The browser tab strip, drawn above the top bar like on a folder tab. */
    tabStrip: @Composable () -> Unit = {},
) {
    val context = LocalContext.current

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val now = hasUsageAccess(context)
                if (now != state.usageOk) state.usageOk = now
                state.refresh++
                state.backupRefresh++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Surface install/uninstall results posted to InstallBus by InstallResultReceiver. A background
    // activity launch can be suppressed silently, so offer a Continue action when a confirmation
    // intent is pending and report finished uninstalls.
    LaunchedEffect(Unit) {
        InstallBus.events.collect { ev ->
            when (ev) {
                is InstallEvent.Confirm -> {
                    val pending = InstallConfirm.pending
                    if (pending != null && InstallConfirm.needsContinue) {
                        val res = state.snack.showSnackbar(
                            message = Tr.t("Confirm the installation in the Android dialog…"),
                            actionLabel = Tr.t("Continue"),
                            duration = SnackbarDuration.Long,
                        )
                        if (res == SnackbarResult.ActionPerformed) {
                            InstallConfirm.needsContinue = false
                            runCatching { context.startActivity(pending) }
                        }
                    }
                }
                is InstallEvent.Finished -> if (ev.uninstall) {
                    InstallBus.post(null)
                    if (ev.ok) state.refresh++
                    state.snack.showSnackbar(
                        if (ev.ok) Tr.t("Uninstalled ✓")
                        else Tr.t("Uninstall failed") + (if (ev.message.isNotEmpty()) ": ${ev.message}" else "")
                    )
                }
                null -> {}
            }
        }
    }

    // Installed apps load once (icons, sizes, install dates off the main thread) and reload on an
    // explicit refresh/resume. Backups and their details reload independently, so backing up a
    // batch of apps never throws away the loaded app list or icons.
    val backupDetails = state.backupDetails
    LaunchedEffect(state.refresh) { state.loadAppsIfNeeded() }
    LaunchedEffect(state.backupRefresh) { state.loadBackupsIfNeeded() }
    LaunchedEffect(state.apps, state.backups) { state.loadDetailsIfNeeded() }
    val backupNames = remember(state.backups) { state.backups.map { it.file.name } }

    val shown = remember(state.apps, state.query, state.filter, state.appSort, state.appDesc) {
        val q = state.query.trim()
        val list = state.apps.orEmpty().filter { app ->
            (when (state.filter) {
                AppFilter.ALL -> true
                AppFilter.USER -> !app.isSystem
                AppFilter.SYSTEM -> app.isSystem
            }) && (q.isEmpty() || app.label.contains(q, ignoreCase = true) ||
                app.packageName.contains(q, ignoreCase = true))
        }
        val sorted = when (state.appSort) {
            AppSort.NAME -> list.sortedBy { it.label.lowercase() }
            AppSort.SIZE -> list.sortedBy { it.totalBytes ?: it.apkBytes }
            AppSort.INSTALLED -> list.sortedBy { it.installedAt }
        }
        if (state.appDesc) sorted.reversed() else sorted
    }
    // The Installed tab counts the apps its filter shows, not the search matches: a search typed
    // on the Backups tab must not shrink the Installed count.
    val installedCount = remember(state.apps, state.filter) {
        state.apps.orEmpty().count { app ->
            when (state.filter) {
                AppFilter.ALL -> true
                AppFilter.USER -> !app.isSystem
                AppFilter.SYSTEM -> app.isSystem
            }
        }
    }
    val shownBackups = remember(state.backups, state.query, state.backupSort, state.backupDesc) {
        val q = state.query.trim()
        val list = state.backups.filter { q.isEmpty() || it.file.name.contains(q, ignoreCase = true) }
        val sorted = when (state.backupSort) {
            BackupSort.NAME -> list.sortedBy { it.file.name.lowercase() }
            BackupSort.SIZE -> list.sortedBy { it.size }
            BackupSort.DATE -> list.sortedBy { it.modified }
        }
        if (state.backupDesc) sorted.reversed() else sorted
    }

    fun startBackup(app: InstalledApp, plus: Boolean) {
        if (app.packageName in state.busy) return
        if (!FsFactory.hasSharedAccess()) {
            state.scope.launch { state.snack.showSnackbar(Tr.t("All files access is needed to write Download/AppBackups")) }
            return
        }
        state.busy += app.packageName
        // Each app is its own coroutine: backups run in parallel (the gate keeps at most four
        // copies running at once, the rest wait their turn).
        state.scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    state.backupGate.withPermit {
                        if (plus) backupApkPlus(app, backupDir()) else backupApk(app, backupDir())
                    }
                }
                state.doneNames += file.name
                state.backupRefresh++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.snack.showSnackbar(Tr.t("Backup failed") + " (${app.label}): ${e.message ?: e::class.simpleName}")
            } finally {
                state.busy.remove(app.packageName)
                // One snackbar at the end instead of one per finished app.
                if (state.busy.isEmpty() && state.doneNames.isNotEmpty()) {
                    val names = state.doneNames.toList()
                    state.doneNames.clear()
                    if (names.size == 1) {
                        state.snack.showSnackbar(Tr.t("Saved Download/AppBackups/") + names[0])
                    } else {
                        state.snack.showSnackbar(Tr.t("Saved backups to Download/AppBackups") + " (${names.size})")
                    }
                }
            }
        }
    }

    Scaffold(
        topBar = {
            // Same chrome as a folder tab: tab strip on top, then the top bar with search,
            // refresh and the ⋮ menu.
            Column(Modifier.statusBarsPadding()) {
                tabStrip()
                TopAppBar(
                    windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
                    title = {},
                    navigationIcon = {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                    },
                    actions = {
                        IconButton({
                            state.searchOpen = !state.searchOpen
                            if (!state.searchOpen) state.query = ""
                        }) { Icon(Icons.Filled.Search, Tr.t("Search")) }
                        IconButton({ state.refresh++; state.backupRefresh++ }) { Icon(Icons.Filled.Refresh, Tr.t("Refresh")) }
                        MoreMenu { close ->
                        // The menu follows the open tab: which apps to show + sort for Installed,
                        // sort for Backups.
                        if (state.tab == 0) {
                            MenuHeading(Tr.t("Show"))
                            CheckMenuItem(Tr.t("All apps"), state.filter == AppFilter.ALL) {
                                state.filter = AppFilter.ALL
                                close()
                            }
                            CheckMenuItem(Tr.t("User apps"), state.filter == AppFilter.USER) {
                                state.filter = AppFilter.USER
                                close()
                            }
                            CheckMenuItem(Tr.t("System apps"), state.filter == AppFilter.SYSTEM) {
                                state.filter = AppFilter.SYSTEM
                                close()
                            }
                            HorizontalDivider()
                            MenuHeading(Tr.t("Sort"))
                            CheckMenuItem(Tr.t("Sorted by name"), state.appSort == AppSort.NAME) {
                                state.appSort = AppSort.NAME
                                state.appDesc = false
                                close()
                            }
                            CheckMenuItem(Tr.t("Sorted by size"), state.appSort == AppSort.SIZE) {
                                state.appSort = AppSort.SIZE
                                state.appDesc = true
                                close()
                            }
                            CheckMenuItem(Tr.t("Sorted by installed date"), state.appSort == AppSort.INSTALLED) {
                                state.appSort = AppSort.INSTALLED
                                state.appDesc = true
                                close()
                            }
                            ToggleMenuItem(Tr.t("Reverse order"), state.appDesc) {
                                state.appDesc = !state.appDesc
                                close()
                            }
                        } else {
                            MenuHeading(Tr.t("Sort"))
                            CheckMenuItem(Tr.t("Sorted by name"), state.backupSort == BackupSort.NAME) {
                                state.backupSort = BackupSort.NAME
                                state.backupDesc = false
                                close()
                            }
                            CheckMenuItem(Tr.t("Sorted by size"), state.backupSort == BackupSort.SIZE) {
                                state.backupSort = BackupSort.SIZE
                                state.backupDesc = true
                                close()
                            }
                            CheckMenuItem(Tr.t("Sorted by date"), state.backupSort == BackupSort.DATE) {
                                state.backupSort = BackupSort.DATE
                                state.backupDesc = true
                                close()
                            }
                            ToggleMenuItem(Tr.t("Reverse order"), state.backupDesc) {
                                state.backupDesc = !state.backupDesc
                                close()
                            }
                        }
                    }
                    },
                )
            }
        },
        snackbarHost = { SnackbarHost(state.snack) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            // "Apps" crumb in the same chip style as the browser's storage crumb row below the bar.
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    Tr.t("Apps"),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
            TabRow(selectedTabIndex = state.tab) {
                Tab(
                    selected = state.tab == 0,
                    onClick = { if (state.tab != 0) { state.tab = 0; state.query = "" } },
                    text = {
                        Text(
                            Tr.t("Installed") + " · " + installedCount,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
                Tab(
                    selected = state.tab == 1,
                    onClick = { if (state.tab != 1) { state.tab = 1; state.query = "" } },
                    text = {
                        Text(
                            Tr.t("Backups") + " · " + state.backups.size,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
            if (state.searchOpen) {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = { state.query = it },
                    placeholder = { Text(if (state.tab == 0) Tr.t("Search apps") else Tr.t("Search backups")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
            LazyColumn(
                state = if (state.tab == 0) state.installedListState else state.backupsListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 32.dp),
            ) {
                if (state.tab == 0) {
                    if (!state.usageOk) {
                        item {
                            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        Tr.t("Showing APK size only. Allow usage access to also see app + data size."),
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    TextButton(onClick = {
                                        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                                    }) { Text(Tr.t("Allow")) }
                                }
                            }
                        }
                    }
                    item {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LegendDot(StatusGray, Tr.t("Backed up"))
                            Spacer(Modifier.width(14.dp))
                            LegendDot(StatusRed, Tr.t("New version installed"))
                            Spacer(Modifier.width(14.dp))
                            Text(
                                Tr.t("no mark: not backed up"),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    when {
                        state.apps == null -> item { LoadingState(Modifier.fillMaxWidth().height(120.dp)) }
                        shown.isEmpty() -> item {
                            EmptyState(
                                Tr.t("No apps"),
                                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                                icon = Icons.Filled.Apps,
                            )
                        }
                        else -> items(shown, key = { it.packageName }) { app ->
                            AppRow(
                                app = app,
                                backup = backupStatusFor(app, backupNames),
                                busy = app.packageName in state.busy,
                                showDate = state.appSort == AppSort.INSTALLED,
                                menuOpen = state.appMenu == app.packageName,
                                onLongPress = { state.appMenu = app.packageName },
                                onMenuDismiss = { if (state.appMenu == app.packageName) state.appMenu = null },
                                onBackup = { state.appMenu = null; startBackup(app, plus = false) },
                                onBackupPlus = { state.appMenu = null; startBackup(app, plus = true) },
                                // System apps can't be uninstalled by a normal user; the system
                                // uninstall dialog asks for confirmation for the rest. Uninstall
                                // lives in the long-press menu, not next to the backup buttons.
                                onUninstall = if (app.isSystem) null else ({
                                    state.appMenu = null
                                    uninstallApp(context, app.packageName)
                                }),
                            )
                        }
                    }
                } else {
                    item {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp)) {
                            TextButton(onClick = { state.pickingApk = true }) {
                                Icon(Icons.Filled.FolderZip, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(Tr.t("Install from another folder…"))
                            }
                        }
                    }
                    when {
                        state.backups.isEmpty() -> item {
                            EmptyState(
                                Tr.t("No backups yet. Back up an app from the Installed tab."),
                                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                                icon = Icons.Filled.FolderZip,
                            )
                        }
                        shownBackups.isEmpty() -> item {
                            EmptyState(
                                Tr.t("No apps"),
                                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                                icon = Icons.Filled.SearchOff,
                            )
                        }
                        else -> items(shownBackups, key = { it.file.absolutePath }) { item ->
                            val f = item.file
                            BackupRow(
                                item = item,
                                details = backupDetails[f.absolutePath],
                                menuOpen = state.backupMenu == f.absolutePath,
                                onInstall = {
                                    state.backupMenu = null
                                    onInstall(FsFactory.STORAGE_LOCAL, FsPath(listOf("Download", "AppBackups", f.name)))
                                },
                                onLongPress = { state.backupMenu = f.absolutePath },
                                onMenuDismiss = { if (state.backupMenu == f.absolutePath) state.backupMenu = null },
                                onShare = {
                                    state.backupMenu = null
                                    state.scope.launch {
                                        launchShare(
                                            context,
                                            FsFactory.STORAGE_LOCAL,
                                            listOf(FsPath(listOf("Download", "AppBackups", f.name))),
                                        ).onFailure { e ->
                                            state.snack.showSnackbar(Tr.t("Share failed: ") + (e.message ?: e::class.simpleName))
                                        }
                                    }
                                },
                                onDelete = { state.backupMenu = null; state.pendingDelete = f },
                            )
                        }
                    }
                }
            }
        }
    }
    state.pendingDelete?.let { file ->
        AlertDialog(
            onDismissRequest = { state.pendingDelete = null },
            title = { Text(Tr.t("Delete this backup?")) },
            text = { Text(Tr.t("Only the backup file is removed. The app stays installed.")) },
            confirmButton = {
                TextButton(onClick = {
                    state.pendingDelete = null
                    state.scope.launch {
                        val gone = withContext(Dispatchers.IO) { !file.exists() || file.delete() }
                        if (gone) {
                            state.backupRefresh++
                        } else {
                            state.snack.showSnackbar(Tr.t("Could not delete:") + " " + file.name)
                        }
                    }
                }) { Text(Tr.t("Delete")) }
            },
            dismissButton = { TextButton({ state.pendingDelete = null }) { Text(Tr.t("Cancel")) } },
        )
    }
    if (state.pickingApk) {
        ApkPickerDialog(
            onDismiss = { state.pickingApk = false },
            onPick = { sid, path ->
                state.pickingApk = false
                onInstall(sid, path)
            },
        )
    }
}

@Composable
private fun AppRow(
    app: InstalledApp,
    backup: BackupStatus,
    busy: Boolean,
    showDate: Boolean,
    menuOpen: Boolean,
    onLongPress: () -> Unit,
    onMenuDismiss: () -> Unit,
    onBackup: () -> Unit,
    onBackupPlus: () -> Unit,
    onUninstall: (() -> Unit)? = null,
) {
    Box {
    Row(
        Modifier
            .fillMaxWidth()
            .pointerInput(app.packageName) { detectTapGestures(onLongPress = { onLongPress() }) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (app.icon != null) {
            Image(app.icon.asImageBitmap(), contentDescription = null, modifier = Modifier.size(40.dp))
        } else {
            Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.surfaceVariant))
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (backup != BackupStatus.NONE) {
                    val dotColor = if (backup == BackupStatus.OUTDATED) StatusRed else StatusGray
                    Box(
                        Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                            .semantics {
                                contentDescription = if (backup == BackupStatus.OUTDATED)
                                    Tr.t("New version installed since backup") else Tr.t("Backed up")
                            },
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    app.label + if (app.isSystem) Tr.t(" · system") else "",
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val size = buildString {
                append(formatBytes(app.apkBytes))
                append(" APK")
                if (app.totalBytes != null) {
                    append(" · ")
                    append(formatBytes(app.totalBytes))
                    append(" total")
                }
            }
            Text(size, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                app.packageName + (if (app.versionName.isNotEmpty()) " · ${app.versionName}" else ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showDate && app.installedAt > 0) {
                Text(
                    Tr.t("installed on") + " " + formatDate(app.installedAt),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (busy) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        } else {
            IconButton(onClick = onBackup) {
                Icon(Icons.Filled.Download, contentDescription = Tr.t("Backup APK"))
            }
            if (app.apkPaths.size > 1) {
                IconButton(onClick = onBackupPlus) {
                    Icon(Icons.Filled.FolderZip, contentDescription = Tr.t("Backup APK+ (") + (app.apkPaths.size - 1) + Tr.t(" splits)"))
                }
            }
        }
    }
    // Long-press menu, anchored on the row like the backup rows and the browser's item menu:
    // Backup APK / Backup APK+ and — kept away from the one-tap backup buttons — Uninstall.
    DropdownMenu(expanded = menuOpen, onDismissRequest = onMenuDismiss) {
        ActionMenuItem(Tr.t("Backup APK"), Icons.Filled.Download) { onBackup() }
        if (app.apkPaths.size > 1) {
            ActionMenuItem(
                Tr.t("Backup APK+ (") + (app.apkPaths.size - 1) + Tr.t(" splits)"),
                Icons.Filled.FolderZip,
            ) { onBackupPlus() }
        }
        if (onUninstall != null) {
            HorizontalDivider()
            ActionMenuItem(Tr.t("Uninstall"), Icons.Filled.Delete) { onUninstall() }
        }
    }
    }
}

/** Backup marks: plain red and neutral gray, readable in both light and dark themes. */
private val StatusRed = Color(0xFFE53935)
private val StatusGray = Color(0xFF9E9E9E)

@Composable
private fun LegendDot(color: Color, label: String) {
    Box(Modifier.size(9.dp).clip(CircleShape).background(color))
    Spacer(Modifier.width(5.dp))
    Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** What the Backups tab knows about one backup file. */
internal data class BackupDetails(
    val icon: Bitmap?,
    /** null when the app is not installed on this phone. */
    val installedVersion: String?,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BackupRow(
    item: BackupItem,
    details: BackupDetails?,
    menuOpen: Boolean,
    onInstall: () -> Unit,
    onLongPress: () -> Unit,
    onMenuDismiss: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val file = item.file
    val icon = details?.icon
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onInstall, onLongClick = onLongPress)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Image(icon.asImageBitmap(), contentDescription = null, modifier = Modifier.size(40.dp))
            } else {
                Icon(
                    Icons.Filled.FolderZip,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp).padding(6.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(file.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    formatBytes(item.size) + " · " + formatDate(item.modified),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (details != null) {
                    Text(
                        if (details.installedVersion != null) {
                            Tr.t("Installed version") + " " + details.installedVersion.ifEmpty { "?" }
                        } else {
                            Tr.t("Not installed on this phone")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            TextButton(onClick = onInstall) { Text(Tr.t("Install")) }
        }
        // Long-press menu, anchored on the row like the browser's item menu, with fewer entries.
        DropdownMenu(expanded = menuOpen, onDismissRequest = onMenuDismiss) {
            ActionMenuItem(Tr.t("Install"), Icons.Filled.InstallMobile) { onInstall() }
            ActionMenuItem(Tr.t("Share"), Icons.Filled.Share) { onShare() }
            ActionMenuItem(Tr.t("Delete"), Icons.Filled.Delete) { onDelete() }
        }
    }
}
