@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
@Composable
fun AppsScreen(onBack: () -> Unit, onInstall: (FsPath) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var includeSystem by remember { mutableStateOf(false) }
    var sortBySize by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var usageOk by remember { mutableStateOf(hasUsageAccess(context)) }
    var refresh by remember { mutableIntStateOf(0) }
    // Apps being backed up right now (several may run at once, at most 4 copies in parallel).
    val busy = remember { mutableStateListOf<String>() }
    val backupGate = remember { Semaphore(4) }
    // Names of the backups finished in this run, for one summary snackbar when all are done.
    val doneNames = remember { mutableStateListOf<String>() }
    var backups by remember { mutableStateOf<List<File>>(emptyList()) }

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

    val apps by produceState<List<InstalledApp>?>(initialValue = null, includeSystem, refresh) {
        value = loadInstalledApps(context, includeSystem)
    }
    LaunchedEffect(refresh) {
        backups = withContext(Dispatchers.IO) {
            val dir = backupDir()
            dir.listFiles { f ->
                f.isFile && (f.name.endsWith(".apk", true) || f.name.endsWith(".apks", true))
            }?.sortedByDescending { it.lastModified() } ?: emptyList()
        }
    }
    val backupNames = remember(backups) { backups.map { it.name } }
    val shown = remember(apps, query, sortBySize) {
        val list = apps.orEmpty().filter {
            query.isBlank() || it.label.contains(query, ignoreCase = true) ||
                it.packageName.contains(query, ignoreCase = true)
        }
        if (sortBySize) list.sortedByDescending { it.totalBytes ?: it.apkBytes }
        else list.sortedBy { it.label.lowercase() }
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
            TopAppBar(
                title = { Text(Tr.t("Apps")) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                },
                actions = {
                    MoreMenu { close ->
                        MenuHeading(Tr.t("Sort"))
                        CheckMenuItem(Tr.t("Sorted by name"), !sortBySize) {
                            sortBySize = false
                            close()
                        }
                        CheckMenuItem(Tr.t("Sorted by size"), sortBySize) {
                            sortBySize = true
                            close()
                        }
                        HorizontalDivider()
                        ToggleMenuItem(Tr.t("Show system apps"), includeSystem) {
                            includeSystem = !includeSystem
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(Tr.t("Search apps")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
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
            if (backups.isNotEmpty()) {
                item { SectionTitle("Backups · ${backups.size}") }
                items(backups, key = { it.absolutePath }) { f ->
                    BackupRow(f, onInstall = { onInstall(FsPath.of("/Download/AppBackups/" + f.name)) })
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
            item { SectionTitle("Installed apps · ${shown.size}") }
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
                        onBackup = { startBackup(app, plus = false) },
                        onBackupPlus = { startBackup(app, plus = true) },
                    )
                }
            }
        }
    }
}


@Composable
private fun AppRow(
    app: InstalledApp,
    backup: BackupStatus,
    busy: Boolean,
    onBackup: () -> Unit,
    onBackupPlus: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (app.icon != null) {
            Image(app.icon.asImageBitmap(), contentDescription = null, modifier = Modifier.size(44.dp))
        } else {
            Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.surfaceVariant))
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
                    style = MaterialTheme.typography.titleMedium,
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

@Composable
private fun BackupRow(file: File, onInstall: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.FolderZip,
            contentDescription = null,
            modifier = Modifier.size(40.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(file.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(formatBytes(file.length()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onInstall) { Text(Tr.t("Install")) }
    }
}
