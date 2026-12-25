@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import android.Manifest
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.nikosm.filemanager.apps.canInstallPackages
import com.nikosm.filemanager.apps.hasUsageAccess
import com.nikosm.filemanager.apps.openInstallPermissionSettings
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.Prefs
import com.nikosm.filemanager.data.PairConfig
import com.nikosm.filemanager.data.Storage
import com.nikosm.filemanager.data.SyncScheduler
import com.nikosm.filemanager.ui.theme.accentHexToColor
import com.nikosm.filemanager.fs.SuRootShell
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.ThumbDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ACCENTS: List<Pair<String, String>>
    get() = listOf(
    Tr.t("Violet") to "#6750A4",
    Tr.t("Blue") to "#0B57D0",
    Tr.t("Teal") to "#00696E",
    Tr.t("Green") to "#2E7D32",
    Tr.t("Amber") to "#8A5A00",
    Tr.t("Red") to "#B3261E",
    Tr.t("Pink") to "#B3005E",
    Tr.t("Indigo") to "#3F51B5",
)

private fun languageOptions(): List<Pair<String, String>> = listOf(
    "system" to Tr.t("System"),
    "en" to "English",
    "el" to "Ελληνικά",
    "es" to "Español",
    "pt" to "Português",
    "pt_BR" to "Português (BR)",
)

private fun themeOptions(): List<Pair<String, String>> = listOf(
    "system" to Tr.t("System"),
    "light" to Tr.t("Light"),
    "dark" to Tr.t("Dark"),
)

/**
 * App-wide settings. Every section is a title plus a card of rows: dropdown rows for Language and
 * Theme, switches, and navigation rows (pairs, tabs, vault, backup) — so the whole screen reads
 * the same way.
 */
@Composable
fun SettingsScreen(tabs: BrowserTabs, onBack: () -> Unit, onOpenPair: (String) -> Unit, onOpenVaultSettings: () -> Unit = {}, onOpenVaultPassword: () -> Unit = {}, onOpenVaultTrash: () -> Unit = {}, onOpenBackup: () -> Unit = {}) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val themeMode by Prefs.themeMode.collectAsState()
    val dynamic by Prefs.dynamicColor.collectAsState()
    val accent by Prefs.accentColor.collectAsState()
    val wifiOnly by Prefs.syncWifiOnly.collectAsState()
    val showHidden by Prefs.showHidden.collectAsState()
    val useTrash by Prefs.useTrash.collectAsState()
    val language by Prefs.language.collectAsState()
    val rootEnabled by Prefs.rootEnabled.collectAsState()
    val scope = rememberCoroutineScope()
    var confirmRoot by remember { mutableStateOf(false) }
    var resumeTick by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val pairs by produceState(initialValue = emptyList<PairConfig>(), resumeTick) {
        value = withContext(Dispatchers.IO) { store.pairs() }
    }
    val storages by produceState(initialValue = emptyList<Storage>(), resumeTick) {
        value = withContext(Dispatchers.IO) { store.storages() }
    }
    var renaming by remember { mutableStateOf<BrowseTab?>(null) }
    var permTick by remember { mutableIntStateOf(0) }
    // Runtime notification permission (Android 13+): system dialog on Allow; if it has been
    // refused for good (no dialog any more) the system notification page for this app opens.
    val notificationPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permTick++
        if (!granted) {
            runCatching {
                context.startActivity(
                    Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }
    val tabList = tabs.tabs.toList()
    val sdkOk = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(Tr.t("Settings")) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp),
        ) {
            SectionTitle(Tr.t("Appearance"))
            SettingsCard {
                SettingsDropdownRow(
                    title = Tr.t("Language"),
                    options = languageOptions(),
                    current = language,
                    onPick = { value ->
                        Prefs.setLanguage(context, value)
                        var c: android.content.Context? = context
                        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
                        (c as? android.app.Activity)?.recreate()
                    },
                )
                SettingsDivider()
                SettingsDropdownRow(
                    title = Tr.t("Theme"),
                    options = themeOptions(),
                    current = themeMode,
                    onPick = { Prefs.setThemeMode(context, it) },
                )
                SettingsDivider()
                SettingsSwitchRow(
                    title = Tr.t("Wallpaper colours (Material You)"),
                    desc = if (sdkOk) Tr.t("Use the colours from your wallpaper (Android 12+).")
                    else Tr.t("Needs Android 12 or newer — the accent colour below is used instead."),
                    checked = dynamic && sdkOk,
                    onChange = { Prefs.setDynamicColor(context, it) },
                    enabled = sdkOk,
                )
                if (!dynamic || !sdkOk) {
                    SettingsDivider()
                    SettingsAccentRow(accent) { Prefs.setAccentColor(context, it) }
                }
            }

            SectionTitle(Tr.t("Files"))
            SettingsCard {
                SettingsSwitchRow(
                    title = Tr.t("Show hidden files"),
                    desc = Tr.t("List files and folders whose names start with a dot."),
                    checked = showHidden,
                    onChange = { Prefs.setShowHidden(context, it) },
                )
                SettingsDivider()
                SettingsSwitchRow(
                    title = Tr.t("Move deleted items to Trash"),
                    desc = Tr.t("Local storage / volumes only — remote storages always delete permanently."),
                    checked = useTrash,
                    onChange = { Prefs.setUseTrash(context, it) },
                )
            }

            SectionTitle(Tr.t("Permissions"))
            val perms = remember(resumeTick, permTick) {
                PermissionState(
                    allFiles = FsFactory.hasSharedAccess(),
                    usageAccess = hasUsageAccess(context),
                    installApps = canInstallPackages(context),
                    notifications = context.getSystemService(android.app.NotificationManager::class.java)?.areNotificationsEnabled() ?: true,
                )
            }
            SettingsCard {
                PermissionRow(
                    title = Tr.t("All files access"),
                    desc = Tr.t("Browse and change files on Internal storage, SD cards and USB drives."),
                    granted = perms.allFiles,
                    onAllow = { FsFactory.openAllFilesSettings(context) },
                )
                SettingsDivider()
                PermissionRow(
                    title = Tr.t("Usage access"),
                    desc = Tr.t("Show app and data sizes in Installed apps."),
                    granted = perms.usageAccess,
                    onAllow = {
                        runCatching {
                            context.startActivity(
                                Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    },
                )
                SettingsDivider()
                PermissionRow(
                    title = Tr.t("Install unknown apps"),
                    desc = Tr.t("Let the in-app installer hand APK files to Android."),
                    granted = perms.installApps,
                    onAllow = { openInstallPermissionSettings(context) },
                )
                SettingsDivider()
                PermissionRow(
                    title = Tr.t("Notifications"),
                    desc = Tr.t("Transfer progress, finished installs and update checks."),
                    granted = perms.notifications,
                    onAllow = {
                        if (Build.VERSION.SDK_INT >= 33) {
                            notificationPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            runCatching {
                                context.startActivity(
                                    Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        }
                    },
                )
            }

            SectionTitle(Tr.t("Sync"))
            SettingsCard {
                SettingsSwitchRow(
                    title = Tr.t("Sync only on Wi-Fi"),
                    desc = Tr.t("Scheduled syncs wait for an unmetered (Wi-Fi) network. Off = any connection."),
                    checked = wifiOnly,
                    onChange = { value ->
                        Prefs.setSyncWifiOnly(context, value)
                        scope.launch {
                            val auto = withContext(Dispatchers.IO) { store.pairs().filter { it.autoSync } }
                            auto.forEach { SyncScheduler.schedule(context, it) }
                        }
                    },
                )
            }

            SectionTitle(Tr.t("Sync pairs"))
            SettingsCard {
                if (pairs.isEmpty()) {
                    SettingsNote(Tr.t("No sync pairs yet. Create one from the Home screen."))
                } else {
                    pairs.forEachIndexed { index, pair ->
                        if (index > 0) SettingsDivider()
                        val storageName = storages.firstOrNull { it.id == pair.storageId }?.name ?: "?"
                        SettingsNavRow(
                            title = pair.name,
                            desc = "${pair.localFolder} ⇄ $storageName:/${pair.remotePath} · ${pair.mode.label()}" +
                                if (pair.autoSync) Tr.t(" · scheduled") else "",
                            onClick = { onOpenPair(pair.id) },
                        )
                    }
                }
            }

            SectionTitle(Tr.t("Workspace tabs"))
            SettingsCard {
                SettingsNote(Tr.t("Long-press a tab chip to give a tab its own name (here or at the top of the browser)."))
                if (tabList.isEmpty()) {
                    SettingsDivider()
                    SettingsNote(Tr.t("No tabs open."))
                }
                tabList.forEach { tab ->
                    SettingsDivider()
                    val label = tab.name ?: if (tab.path.isRoot) storageLabel(context, tab.storageId) else tab.path.name
                    SettingsRow(
                        title = label,
                        desc = if (tab.name != null) "${storageLabel(context, tab.storageId)}:${tab.path.toString()}" else null,
                        trailing = {
                            IconButton({ renaming = tab }) { Icon(Icons.Filled.Edit, Tr.t("Rename tab")) }
                        },
                    )
                }
            }

            SectionTitle(Tr.t("Security"))
            SettingsCard {
                SettingsNavRow(
                    title = Tr.t("Change vault password"),
                    desc = Tr.t("Change the password that unlocks the vault"),
                    onClick = onOpenVaultPassword,
                )
                SettingsDivider()
                SettingsNavRow(
                    title = Tr.t("Vault settings"),
                    desc = Tr.t("Fingerprint unlock, lock now"),
                    onClick = onOpenVaultSettings,
                )
                SettingsDivider()
                SettingsNavRow(
                    title = Tr.t("Vault trash"),
                    desc = Tr.t("Deleted vault items — restore or delete them for good"),
                    onClick = onOpenVaultTrash,
                )
                SettingsDivider()
                SettingsNavRow(
                    title = Tr.t("Backup & restore"),
                    desc = Tr.t("Encrypted copy of settings, servers, passwords, sync pairs and keys"),
                    onClick = onOpenBackup,
                )
                SettingsDivider()
                val lockMinutes by Prefs.vaultLockMinutes.collectAsState()
                SettingsDropdownRow(
                    title = Tr.t("Vault auto-lock"),
                    options = Prefs.VAULT_LOCK_CHOICES.map { it.toString() to vaultLockLabel(it) },
                    current = lockMinutes.toString(),
                    onPick = { Prefs.setVaultLockMinutes(context, it.toIntOrNull() ?: 3) },
                )
            }

            SectionTitle(Tr.t("Cache"))
            SettingsCard {
                var cacheBytes by remember { mutableStateOf(-1L) }
                var cacheTick by remember { mutableIntStateOf(0) }
                LaunchedEffect(cacheTick) {
                    cacheBytes = withContext(Dispatchers.IO) {
                        val temp = FsFactory.tempRoot(context).walkTopDown().filter { it.isFile }.sumOf { it.length() }
                        val openWith = java.io.File(context.cacheDir, "openwith").walkTopDown().filter { it.isFile }.sumOf { it.length() }
                        ThumbDb.totalBytes(context) + temp + openWith
                    }
                }
                SettingsRow(
                    title = Tr.t("Cached thumbnails and temporary files"),
                    desc = if (cacheBytes < 0) "…" else formatBytes(cacheBytes),
                    trailing = {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    val freed = withContext(Dispatchers.IO) {
                                        val temp = FsFactory.tempRoot(context).walkTopDown().filter { it.isFile }.sumOf { it.length() }
                                        val openWith = java.io.File(context.cacheDir, "openwith").walkTopDown().filter { it.isFile }.sumOf { it.length() }
                                        val before = ThumbDb.totalBytes(context) + temp + openWith
                                        ThumbDb.clear(context)
                                        FsFactory.clearTempRoot(context)
                                        clearOpenWithCache(context)
                                        Thumbs.clearMemory()
                                        before
                                    }
                                    Toast.makeText(context, Tr.t("Cache cleared") + " (" + formatBytes(freed) + ")", Toast.LENGTH_SHORT).show()
                                    cacheTick++
                                }
                            },
                        ) { Text(Tr.t("Clear")) }
                    },
                )
            }

            SectionTitle(Tr.t("Root"))
            SettingsCard {
                SettingsSwitchRow(
                    title = Tr.t("Root access"),
                    desc = Tr.t("System storage will show the real / and /data through su (Magisk) and allow changes where the filesystem is writable. If Magisk does not prompt, grant this app under Superuser → Grant Superuser in the Magisk app."),
                    checked = rootEnabled,
                    onChange = { on -> if (on) confirmRoot = true else Prefs.setRootEnabled(context, false) },
                )
            }
        }
    }

    if (confirmRoot) {
        AlertDialog(
            onDismissRequest = { confirmRoot = false },
            title = { Text(Tr.t("Enable root access?")) },
            text = {
                Text(
                    Tr.t("The app will run shell commands as root (su) for System storage: listing the real root directory, reading /data, and writing where the filesystem allows it — a read-only system partition still refuses writes. Rooted phones may fail banking apps or Play Integrity checks. Root is only requested when you open System storage. If Magisk does not prompt when you tap Enable, grant this app in the Magisk app (Superuser → Grant Superuser), then try again."),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRoot = false
                    scope.launch {
                        val probe = withContext(Dispatchers.IO) { SuRootShell.exec("id -u") }
                        val granted = probe.exit == 0 && probe.out.toString(Charsets.UTF_8).trim() == "0"
                        val message = when {
                            granted -> Tr.t("Root granted")
                            probe.err.contains("su not available") -> Tr.t("Root shell not available")
                            probe.err.contains("Permission denied", ignoreCase = true) -> Tr.t("Root not granted — grant this app in the Magisk app (Superuser → Grant Superuser), then enable again")
                            else -> Tr.t("Root not granted") + (probe.err.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "")
                        }
                        Prefs.setRootEnabled(context, granted)
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    }
                }) { Text(Tr.t("Enable")) }
            },
            dismissButton = { TextButton(onClick = { confirmRoot = false }) { Text(Tr.t("Cancel")) } },
        )
    }

    renaming?.let { tab ->
        var text by remember(tab.id, tab.name) {
            mutableStateOf(tab.name ?: if (tab.path.isRoot) storageLabel(context, tab.storageId) else tab.path.name)
        }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(Tr.t("Tab name")) },
            text = { OutlinedTextField(text, { text = it }, label = { Text(Tr.t("Name")) }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    tabs.rename(tab.id, text)
                    renaming = null
                }) { Text(Tr.t("Save")) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        tabs.rename(tab.id, null)
                        renaming = null
                    }) { Text(Tr.t("Reset")) }
                    TextButton(onClick = { renaming = null }) { Text(Tr.t("Cancel")) }
                }
            },
        )
    }
}

/** One settings section body: a card group so every section reads the same. */
@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(Modifier.padding(start = 16.dp, end = 16.dp))
}

/** A plain note row inside a settings card (explanation or empty state). */
@Composable
private fun SettingsNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

/** One row of a settings card: title, optional description and a trailing control. */
@Composable
private fun SettingsRow(
    title: String,
    desc: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    val base = Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
    Row(base.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (!desc.isNullOrEmpty()) {
                Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(12.dp))
        trailing()
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    SettingsRow(title = title, desc = desc, trailing = {
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    })
}

/** A row that opens a dropdown of choices (Language, Theme); the current value sits on the right. */
@Composable
private fun SettingsDropdownRow(
    title: String,
    options: List<Pair<String, String>>,
    current: String,
    onPick: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val currentLabel = options.firstOrNull { it.first == current }?.second ?: current
    Box {
        SettingsRow(
            title = title,
            onClick = { open = true },
            trailing = {
                Text(currentLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Icon(
                    if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )
        DropdownMenu(open, onDismissRequest = { open = false }) {
            options.forEach { (value, label) ->
                DropdownMenuItem(
                    text = { Text(label + if (value == current) "  ✓" else "") },
                    onClick = {
                        open = false
                        onPick(value)
                    },
                )
            }
        }
    }
}

/** A navigation row: title, description and a chevron on the right. */
@Composable
private fun SettingsNavRow(title: String, desc: String, onClick: () -> Unit) {
    SettingsRow(
        title = title,
        desc = desc,
        onClick = onClick,
        trailing = {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        },
    )
}

/** The accent colour swatches, shown when Material You colours are off. */
@Composable
private fun SettingsAccentRow(accent: String, onPick: (String) -> Unit) {
    Column {
        Text(
            Tr.t("Accent colour"),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
        )
        Row(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 14.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ACCENTS.forEach { (name, hex) ->
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(accentHexToColor(hex))
                        .border(
                            width = if (accent == hex) 3.dp else 0.dp,
                            color = if (accent == hex) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                            shape = CircleShape,
                        )
                        .clickable { onPick(hex) }
                        .semantics { contentDescription = name },
                )
            }
        }
    }
}

/** Snapshot of the app's special-access states, re-read on resume and after a request. */
private data class PermissionState(
    val allFiles: Boolean,
    val usageAccess: Boolean,
    val installApps: Boolean,
    val notifications: Boolean,
)

/** One permission row: "Allowed" when granted, otherwise an Allow button; tapping opens the system page. */
@Composable
private fun PermissionRow(title: String, desc: String, granted: Boolean, onAllow: () -> Unit) {
    SettingsRow(
        title = title,
        desc = desc,
        onClick = onAllow,
        trailing = {
            if (granted) {
                Text(
                    Tr.t("Allowed"),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                TextButton(onClick = onAllow) { Text(Tr.t("Allow")) }
            }
        },
    )
}
