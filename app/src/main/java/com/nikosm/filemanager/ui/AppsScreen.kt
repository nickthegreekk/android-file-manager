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
    var busy by remember { mutableStateOf<String?>(null) }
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
        if (busy != null) return
        if (!FsFactory.hasSharedAccess()) {
            scope.launch { snack.showSnackbar(Tr.t("All files access is needed to write Download/AppBackups")) }
            return
        }
        busy = app.packageName
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    if (plus) backupApkPlus(app, backupDir()) else backupApk(app, backupDir())
                }
                refresh++
                snack.showSnackbar("Saved Download/AppBackups/${file.name}")
            } catch (e: Exception) {
                snack.showSnackbar("Backup failed: ${e.message}")
            } finally {
                busy = null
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
                    IconButton(onClick = { sortBySize = !sortBySize }) {
                        Icon(
                            Icons.AutoMirrored.Filled.Sort,
                            contentDescription = if (sortBySize) Tr.t("Sorted by size") else Tr.t("Sorted by name"),
                            tint = if (sortBySize) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { includeSystem = !includeSystem }) {
                        Icon(
                            Icons.Filled.Apps,
                            contentDescription = if (includeSystem) Tr.t("Hide system apps") else Tr.t("Show system apps"),
                            tint = if (includeSystem) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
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
                item { AppsLabel("Backups · ${backups.size}") }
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
            item { AppsLabel("Installed apps · ${shown.size}") }
            when {
                apps == null -> item {
                    Row(
                        Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(Tr.t("Loading…"))
                    }
                }
                shown.isEmpty() -> item { Text(Tr.t("No apps"), Modifier.padding(16.dp)) }
                else -> items(shown, key = { it.packageName }) { app ->
                    AppRow(
                        app = app,
                        backup = backupStatusFor(app, backupNames),
                        busy = busy == app.packageName,
                        onBackup = { startBackup(app, plus = false) },
                        onBackupPlus = { startBackup(app, plus = true) },
                    )
                }
            }
        }
    }
}

@Composable
private fun AppsLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
    )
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
