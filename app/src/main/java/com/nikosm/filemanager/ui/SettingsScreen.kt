@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import androidx.compose.material.icons.filled.Delete
import com.nikosm.filemanager.i18n.Tr

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Card
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.Prefs
import com.nikosm.filemanager.data.PairConfig
import com.nikosm.filemanager.data.Storage
import com.nikosm.filemanager.data.SyncScheduler
import com.nikosm.filemanager.ui.theme.accentHexToColor
import kotlinx.coroutines.Dispatchers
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

/**
 * App-wide settings: appearance (theme mode, wallpaper colours / accent colour), sync (Wi-Fi only,
 * the list of sync pairs), workspace tab names and file behaviour.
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
    // Reload on every ON_RESUME (coming back from a pair screen after editing it) and off the
    // main thread. Nothing here is a Compose state write from IO: produceState assigns the result.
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
    val tabList = tabs.tabs.toList()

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
            SettingsHeader(Tr.t("Appearance"))
            Text(
                Tr.t("Language"),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Row(
                Modifier.padding(horizontal = 20.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    "system" to Tr.t("System"),
                    "en" to "English",
                    "el" to "Ελληνικά",
                    "es" to "Español",
                    "pt" to "Português",
                    "pt_BR" to "Português (BR)",
                ).forEach { (value, label) ->
                    FilterChip(
                        selected = language == value,
                        onClick = {
                            Prefs.setLanguage(context, value)
                            var c: android.content.Context? = context
                            while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
                            (c as? android.app.Activity)?.recreate()
                        },
                        label = { Text(label) },
                    )
                }
            }
            Text(
                Tr.t("Theme"),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Row(
                Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf("system" to Tr.t("System"), "light" to Tr.t("Light"), "dark" to Tr.t("Dark")).forEach { (value, label) ->
                    FilterChip(
                        selected = themeMode == value,
                        onClick = { Prefs.setThemeMode(context, value) },
                        label = { Text(label) },
                    )
                }
            }
            val sdkOk = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            SettingsSwitch(
                title = Tr.t("Wallpaper colours (Material You)"),
                desc = if (sdkOk) Tr.t("Use the colours from your wallpaper (Android 12+).")
                else Tr.t("Needs Android 12 or newer — the accent colour below is used instead."),
                checked = dynamic && sdkOk,
                onChange = { Prefs.setDynamicColor(context, it) },
                enabled = sdkOk,
            )
            if (!dynamic || !sdkOk) {
                Text(
                    Tr.t("Accent colour"),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 4.dp),
                )
                Row(
                    Modifier.padding(horizontal = 20.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ACCENTS.forEach { (name, hex) ->
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(accentHexToColor(hex))
                                .border(
                                    width = if (accent == hex) 3.dp else 0.dp,
                                    color = if (accent == hex) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                    shape = CircleShape,
                                )
                                .clickable { Prefs.setAccentColor(context, hex) }
                                .semantics { contentDescription = name },
                        )
                    }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))

            SettingsHeader(Tr.t("Sync"))
            SettingsSwitch(
                title = Tr.t("Sync only on Wi-Fi"),
                desc = Tr.t("Scheduled syncs wait for an unmetered (Wi-Fi) network. Off = any connection."),
                checked = wifiOnly,
                onChange = { value ->
                    Prefs.setSyncWifiOnly(context, value)
                    // Re-apply the constraint to the pairs that are scheduled.
                    store.pairs().filter { it.autoSync }.forEach { SyncScheduler.schedule(context, it) }
                },
            )
            Text(
                Tr.t("Sync pairs"),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 4.dp),
            )
            if (pairs.isEmpty()) {
                Text(
                    Tr.t("No sync pairs yet. Create one from the Home screen."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
            }
            pairs.forEach { pair ->
                val storageName = storages.firstOrNull { it.id == pair.storageId }?.name ?: "?"
                Row(
                    Modifier.fillMaxWidth().clickable { onOpenPair(pair.id) }.padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(pair.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${pair.localFolder} ⇄ $storageName:/${pair.remotePath} · ${pair.mode.label()}" +
                                if (pair.autoSync) Tr.t(" · scheduled") else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                        )
                    }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))

            SettingsHeader(Tr.t("Workspace tabs"))
            Text(
                Tr.t("Long-press a tab chip to give a tab its own name (here or at the top of the browser)."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            if (tabList.isEmpty()) {
                Text(
                    Tr.t("No tabs open."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            tabList.forEach { tab ->
                val label = tab.name ?: if (tab.path.isRoot) storageLabel(context, tab.storageId) else tab.path.name
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (tab.name != null) {
                            Text(
                                "${storageLabel(context, tab.storageId)}:${tab.path.toString()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                    IconButton({ renaming = tab }) { Icon(Icons.Filled.Edit, Tr.t("Rename tab")) }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))

            SettingsHeader(Tr.t("Files"))
            SettingsSwitch(
                title = Tr.t("Show hidden files"),
                desc = Tr.t("List files and folders whose names start with a dot."),
                checked = showHidden,
                onChange = { Prefs.setShowHidden(context, it) },
            )
            SettingsSwitch(
                title = Tr.t("Move deleted items to Trash"),
                desc = Tr.t("Local storage / volumes only — remote storages always delete permanently."),
                checked = useTrash,
                onChange = { Prefs.setUseTrash(context, it) },
            )
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            SettingsHeader(Tr.t("Security"))
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    .clickable { onOpenVaultPassword() },
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Lock, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(Tr.t("Change vault password"), style = MaterialTheme.typography.bodyMedium)
                        Text(Tr.t("Change the password that unlocks the vault"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    .clickable { onOpenVaultTrash() },
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(Tr.t("Vault trash"), style = MaterialTheme.typography.bodyMedium)
                        Text(Tr.t("Deleted vault items — restore or delete them for good"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    .clickable { onOpenVaultSettings() },
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Lock, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(Tr.t("Vault settings"), style = MaterialTheme.typography.bodyMedium)
                        Text(Tr.t("Fingerprint unlock, lock now"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    .clickable { onOpenBackup() },
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Share, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(Tr.t("Backup & restore"), style = MaterialTheme.typography.bodyMedium)
                        Text(Tr.t("Encrypted copy of settings, servers, passwords, sync pairs and keys"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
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

@Composable
private fun SettingsHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 6.dp),
    )
}

@Composable
private fun SettingsSwitch(
    title: String,
    desc: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}
