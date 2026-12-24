@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import android.content.Intent
import android.graphics.Bitmap
import android.provider.Settings
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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
private enum class AppFilter { ALL, USER, SYSTEM }

/** Sort order for the Installed tab. */
private enum class AppSort { NAME, SIZE, INSTALLED }

/** Sort order for the Backups tab. */
private enum class BackupSort { NAME, SIZE, DATE }

@Composable
fun AppsScreen(
    onBack: () -> Unit,
    onInstall: (storageId: String, path: FsPath) -> Unit,
    /** The browser tab strip, drawn above the top bar like on a folder tab. */
    tabStrip: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    // Two tabs: the installed apps, and the backups in Download/AppBackups.
    var tab by remember { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf(AppFilter.ALL) }
    var appSort by remember { mutableStateOf(AppSort.NAME) }
    var appDesc by remember { mutableStateOf(false) }
    var backupSort by remember { mutableStateOf(BackupSort.NAME) }
    var backupDesc by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var usageOk by remember { mutableStateOf(hasUsageAccess(context)) }
    var refresh by remember { mutableIntStateOf(0) }
    // Apps being backed up right now (several may run at once, at most 4 copies in parallel).
    val busy = remember { mutableStateListOf<String>() }
    val backupGate = remember { Semaphore(4) }
    // Names of the backups finished in this run, for one summary snackbar when all are done.
    val doneNames = remember { mutableStateListOf<String>() }
    var backups by remember { mutableStateOf<List<File>>(emptyList()) }
    var pickingApk by remember { mutableStateOf(false) }
    // Search field is toggled from the top-bar icon, like the browser.
    var searchOpen by remember { mutableStateOf(false) }
    // Long-press menu of a backup row (its absolute path), and the backup waiting for a delete OK.
    var backupMenu by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<File?>(null) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val now = hasUsageAccess(context)
                if (now != usageOk) usageOk = now
                refresh++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Both user and system apps are loaded once (icons, sizes, install dates off the main thread);
    // the filter in the ⋮ menu just picks from this list.
    val apps by produceState<List<InstalledApp>?>(initialValue = null, refresh) {
        value = loadInstalledApps(context, true)
    }
    LaunchedEffect(refresh) {
        backups = withContext(Dispatchers.IO) {
            val dir = backupDir()
            dir.listFiles { f ->
                f.isFile && isApkPackage(f.name)
            }?.sortedByDescending { it.lastModified() } ?: emptyList()
        }
    }
    // A different tab searches a different list.
    LaunchedEffect(tab) { query = "" }
    val backupNames = remember(backups) { backups.map { it.name } }
    // What the Backups tab shows besides the file name: the app's own icon, and which version
    // (if any) is installed on the phone right now.
    val backupDetails by produceState<Map<String, BackupDetails>>(emptyMap(), backups, apps) {
        value = withContext(Dispatchers.IO) {
            val installed = apps.orEmpty().associateBy { it.packageName }
            val pm = context.packageManager
            val out = HashMap<String, BackupDetails>()
            for (f in backups) {
                var pkg: String? = null
                var icon: Bitmap? = null
                if (extensionOf(f.name) == "apk" || extensionOf(f.name) == "apk+") {
                    // A plain APK (or a .apk+ holding one) says which app it is itself, whatever
                    // the file is called. A real .apk+ bundle has no manifest at the zip root, so
                    // the lookup below falls back to the package in the backup's name.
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
                // The installed app's icon is sharper and also covers .apks (base.apk sits inside
                // the zip, so it can't be read in place).
                if (inst?.icon != null) icon = inst.icon
                out[f.absolutePath] = BackupDetails(icon, inst?.versionName)
            }
            out
        }
    }

    val shown = remember(apps, query, filter, appSort, appDesc) {
        val q = query.trim()
        val list = apps.orEmpty().filter { app ->
            (when (filter) {
                AppFilter.ALL -> true
                AppFilter.USER -> !app.isSystem
                AppFilter.SYSTEM -> app.isSystem
            }) && (q.isEmpty() || app.label.contains(q, ignoreCase = true) ||
                app.packageName.contains(q, ignoreCase = true))
        }
        val sorted = when (appSort) {
            AppSort.NAME -> list.sortedBy { it.label.lowercase() }
            AppSort.SIZE -> list.sortedBy { it.totalBytes ?: it.apkBytes }
            AppSort.INSTALLED -> list.sortedBy { it.installedAt }
        }
        if (appDesc) sorted.reversed() else sorted
    }
    val shownBackups = remember(backups, query, backupSort, backupDesc) {
        val q = query.trim()
        val list = backups.filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
        val sorted = when (backupSort) {
            BackupSort.NAME -> list.sortedBy { it.name.lowercase() }
            BackupSort.SIZE -> list.sortedBy { it.length() }
            BackupSort.DATE -> list.sortedBy { it.lastModified() }
        }
        if (backupDesc) sorted.reversed() else sorted
    }

    fun startBackup(app: InstalledApp, plus: Boolean) {
        if (app.packageName in busy) return
        if (!FsFactory.hasSharedAccess()) {
            scope.launch { snack.showSnackbar(Tr.t("All files access is needed to write Download/AppBackups")) }
            return
        }
        busy += app.packageName
        // Each app is its own coroutine: backups run in parallel (the gate keeps at most four
        // copies running at once, the rest wait their turn).
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    backupGate.withPermit {
                        if (plus) backupApkPlus(app, backupDir()) else backupApk(app, backupDir())
                    }
                }
                doneNames += file.name
                refresh++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                snack.showSnackbar(Tr.t("Backup failed") + " (${app.label}): ${e.message ?: e::class.simpleName}")
            } finally {
                busy.remove(app.packageName)
                // One snackbar at the end instead of one per finished app.
                if (busy.isEmpty() && doneNames.isNotEmpty()) {
                    val names = doneNames.toList()
                    doneNames.clear()
                    if (names.size == 1) {
                        snack.showSnackbar("Saved Download/AppBackups/${names[0]}")
                    } else {
                        snack.showSnackbar(Tr.t("Saved backups to Download/AppBackups") + " (${names.size})")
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
                            searchOpen = !searchOpen
                            if (!searchOpen) query = ""
                        }) { Icon(Icons.Filled.Search, Tr.t("Search")) }
                        IconButton({ refresh++ }) { Icon(Icons.Filled.Refresh, Tr.t("Refresh")) }
                        MoreMenu { close ->
                        // The menu follows the open tab: which apps to show + sort for Installed,
                        // sort for Backups.
                        if (tab == 0) {
                            MenuHeading(Tr.t("Show"))
                            CheckMenuItem(Tr.t("All apps"), filter == AppFilter.ALL) {
                                filter = AppFilter.ALL
                                close()
                            }
                            CheckMenuItem(Tr.t("User apps"), filter == AppFilter.USER) {
                                filter = AppFilter.USER
                                close()
                            }
                            CheckMenuItem(Tr.t("System apps"), filter == AppFilter.SYSTEM) {
                                filter = AppFilter.SYSTEM
                                close()
                            }
                            HorizontalDivider()
                            MenuHeading(Tr.t("Sort"))
                            CheckMenuItem(Tr.t("Sorted by name"), appSort == AppSort.NAME) {
                                appSort = AppSort.NAME
                                appDesc = false
                                close()
                            }
                            CheckMenuItem(Tr.t("Sorted by size"), appSort == AppSort.SIZE) {
                                appSort = AppSort.SIZE
                                appDesc = true
                                close()
                            }
                            CheckMenuItem(Tr.t("Sorted by installed date"), appSort == AppSort.INSTALLED) {
                                appSort = AppSort.INSTALLED
                                appDesc = true
                                close()
                            }
                            ToggleMenuItem(Tr.t("Reverse order"), appDesc) {
                                appDesc = !appDesc
                                close()
                            }
                        } else {
                            MenuHeading(Tr.t("Sort"))
                            CheckMenuItem(Tr.t("Sorted by name"), backupSort == BackupSort.NAME) {
                                backupSort = BackupSort.NAME
                                backupDesc = false
                                close()
                            }
                            CheckMenuItem(Tr.t("Sorted by size"), backupSort == BackupSort.SIZE) {
                                backupSort = BackupSort.SIZE
                                backupDesc = true
                                close()
                            }
                            CheckMenuItem(Tr.t("Sorted by date"), backupSort == BackupSort.DATE) {
                                backupSort = BackupSort.DATE
                                backupDesc = true
                                close()
                            }
                            ToggleMenuItem(Tr.t("Reverse order"), backupDesc) {
                                backupDesc = !backupDesc
                                close()
                            }
                        }
                    }
                    },
                )
            }
        },
        snackbarHost = { SnackbarHost(snack) },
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
            TabRow(selectedTabIndex = tab) {
                Tab(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    text = {
                        Text(
                            Tr.t("Installed") + " · " + apps.orEmpty().size,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
                Tab(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    text = {
                        Text(
                            Tr.t("Backups") + " · " + backups.size,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
            if (searchOpen) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(if (tab == 0) Tr.t("Search apps") else Tr.t("Search backups")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 32.dp),
            ) {
                if (tab == 0) {
                    if (!usageOk) {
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
                        apps == null -> item { LoadingState(Modifier.fillMaxWidth().height(120.dp)) }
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
                                busy = app.packageName in busy,
                                showDate = appSort == AppSort.INSTALLED,
                                onBackup = { startBackup(app, plus = false) },
                                onBackupPlus = { startBackup(app, plus = true) },
                                // System apps can't be uninstalled by a normal user; the system
                                // uninstall dialog asks for confirmation for the rest.
                                onUninstall = if (app.isSystem) null else ({ uninstallApp(context, app.packageName) }),
                            )
                        }
                    }
                } else {
                    item {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp)) {
                            TextButton(onClick = { pickingApk = true }) {
                                Icon(Icons.Filled.FolderZip, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(Tr.t("Install from another folder…"))
                            }
                        }
                    }
                    when {
                        backups.isEmpty() -> item {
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
                        else -> items(shownBackups, key = { it.absolutePath }) { f ->
                            BackupRow(
                                file = f,
                                details = backupDetails[f.absolutePath],
                                menuOpen = backupMenu == f.absolutePath,
                                onInstall = {
                                    backupMenu = null
                                    onInstall(FsFactory.STORAGE_LOCAL, FsPath.of("/Download/AppBackups/" + f.name))
                                },
                                onLongPress = { backupMenu = f.absolutePath },
                                onMenuDismiss = { if (backupMenu == f.absolutePath) backupMenu = null },
                                onShare = {
                                    backupMenu = null
                                    scope.launch {
                                        launchShare(
                                            context,
                                            FsFactory.STORAGE_LOCAL,
                                            listOf(FsPath.of("/Download/AppBackups/" + f.name)),
                                        ).onFailure { e ->
                                            snack.showSnackbar("Share failed: ${e.message ?: e::class.simpleName}")
                                        }
                                    }
                                },
                                onDelete = { backupMenu = null; pendingDelete = f },
                            )
                        }
                    }
                }
            }
        }
    }
    pendingDelete?.let { file ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(Tr.t("Delete this backup?")) },
            text = { Text(Tr.t("Only the backup file is removed. The app stays installed.")) },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    scope.launch {
                        val gone = withContext(Dispatchers.IO) { !file.exists() || file.delete() }
                        if (gone) {
                            refresh++
                        } else {
                            snack.showSnackbar(Tr.t("Could not delete:") + " " + file.name)
                        }
                    }
                }) { Text(Tr.t("Delete")) }
            },
            dismissButton = { TextButton({ pendingDelete = null }) { Text(Tr.t("Cancel")) } },
        )
    }
    if (pickingApk) {
        ApkPickerDialog(
            onDismiss = { pickingApk = false },
            onPick = { sid, path ->
                pickingApk = false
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
    onBackup: () -> Unit,
    onBackupPlus: () -> Unit,
    onUninstall: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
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
                    Icon(Icons.Filled.FolderZip, contentDescription = "Backup APK+ (${app.apkPaths.size - 1} splits)")
                }
            }
            if (onUninstall != null) {
                IconButton(onClick = onUninstall) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = Tr.t("Uninstall"),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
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
private data class BackupDetails(
    val icon: Bitmap?,
    /** null when the app is not installed on this phone. */
    val installedVersion: String?,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BackupRow(
    file: File,
    details: BackupDetails?,
    menuOpen: Boolean,
    onInstall: () -> Unit,
    onLongPress: () -> Unit,
    onMenuDismiss: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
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
                    formatBytes(file.length()) + " · " + formatDate(file.lastModified()),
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
