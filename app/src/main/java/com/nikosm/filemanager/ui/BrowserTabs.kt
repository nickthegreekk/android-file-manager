@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.fs.FsPath

/** Storage id of the Apps tab — not a real storage; [BrowseTab.apps] says what the tab is. */
const val APPS_TAB: String = "apps"

/** One browser tab: a folder of one storage, or the Apps screen ([apps] = true). */
data class BrowseTab(
    val id: Long,
    val storageId: String,
    val path: FsPath,
    val name: String? = null,
    val apps: Boolean = false,
)

/** A tab restored from SessionStore, with its path turned back into an FsPath. */
data class SavedTab(
    val storageId: String,
    val path: FsPath,
    val name: String? = null,
    val apps: Boolean = false,
)

/** The open browser tabs. Lives at app level, so it survives navigating to other screens. */
class BrowserTabs {
    val tabs = mutableStateListOf<BrowseTab>()
    var activeId by mutableStateOf(-1L)
    private var nextId = 1L

    val active: BrowseTab? get() = tabs.firstOrNull { it.id == activeId }

    /** Opening a storage from Home: reuse its tab when there is one, otherwise add a tab. */
    fun open(storageId: String, path: FsPath = FsPath.Root) {
        val existing = tabs.firstOrNull { it.storageId == storageId }
        if (existing != null) {
            update(existing.id) { it.copy(path = path) }
            activeId = existing.id
        } else {
            newTab(storageId, path)
        }
    }

    /** Loads a saved session (see SessionStore): tabs in order, with the active one restored. */
    fun restore(saved: List<SavedTab>, activeIndex: Int) {
        tabs.clear()
        for (t in saved) {
            tabs += BrowseTab(nextId++, t.storageId, t.path, t.name, t.apps)
        }
        activeId = tabs.getOrNull(activeIndex)?.id ?: tabs.lastOrNull()?.id ?: -1L
    }

    /** Gives a tab its own display name (null/blank → back to the folder name). */
    fun rename(id: Long, name: String?) {
        val clean = name?.trim()?.takeIf { it.isNotEmpty() }
        update(id) { it.copy(name = clean) }
    }

    fun newTab(storageId: String, path: FsPath = FsPath.Root) {
        val tab = BrowseTab(nextId++, storageId, path)
        tabs += tab
        activeId = tab.id
    }

    /** Opens Apps as a tab like a folder: reuses its tab when there is one, otherwise adds one. */
    fun openApps() {
        val existing = tabs.firstOrNull { it.apps }
        if (existing != null) {
            activeId = existing.id
        } else {
            newAppsTab()
        }
    }

    fun newAppsTab() {
        val tab = BrowseTab(nextId++, APPS_TAB, FsPath.Root, apps = true)
        tabs += tab
        activeId = tab.id
    }

    fun select(id: Long) {
        if (tabs.any { it.id == id }) activeId = id
    }

    fun navigate(id: Long, path: FsPath) = update(id) { it.copy(path = path) }

    fun close(id: Long) {
        val index = tabs.indexOfFirst { it.id == id }
        if (index < 0) return
        tabs.removeAt(index)
        if (activeId == id) activeId = tabs.getOrNull(index)?.id ?: tabs.lastOrNull()?.id ?: -1L
    }

    private fun update(id: Long, change: (BrowseTab) -> BrowseTab) {
        val i = tabs.indexOfFirst { it.id == id }
        if (i >= 0) tabs[i] = change(tabs[i])
    }
}

/** The tab strip shown above the browser's top bar: one chip per tab, close buttons, and "+". */
@Composable
fun BrowserTabStrip(
    tabs: BrowserTabs,
    mainActive: Boolean = false,
    onMain: (() -> Unit)? = null,
    onSelect: (() -> Unit)? = null,
    onCreated: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val volumes = remember { FsFactory.removableVolumes(context) }
    var pickerOpen by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<BrowseTab?>(null) }

    fun labelOf(tab: BrowseTab): String {
        tab.name?.let { return it }
        if (tab.apps) return Tr.t("Apps")
        if (!tab.path.isRoot) return tab.path.name
        val id = tab.storageId
        return when {
            id == FsFactory.STORAGE_LOCAL -> Tr.t("Internal storage")
            id == FsFactory.STORAGE_APP_FILES -> Tr.t("App files")
            id == FsFactory.STORAGE_VAULT -> Tr.t("Vault")
            id.startsWith("volume:") -> volumes.firstOrNull { it.id == id }?.label ?: Tr.t("Removable")
            else -> store.storage(id)?.name ?: id
        }
    }

    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The first tab is always the main screen: one tap from any tab goes back to Home.
        if (mainActive || onMain != null) {
            Row(
                Modifier
                    .padding(start = 4.dp, end = 2.dp, top = 3.dp, bottom = 3.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(
                        if (mainActive) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surface,
                    )
                    .clickable { onMain?.invoke() }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.Home,
                    null,
                    modifier = Modifier.size(16.dp),
                    tint = if (mainActive) MaterialTheme.colorScheme.onSecondaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    Tr.t("Main"),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (mainActive) MaterialTheme.colorScheme.onSecondaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val stripState = rememberLazyListState()
        // Keep the selected tab in view (a new tab may be created while on Home).
        LaunchedEffect(tabs.activeId, tabs.tabs.size) {
            val i = tabs.tabs.indexOfFirst { it.id == tabs.activeId }
            if (i >= 0) stripState.animateScrollToItem(i)
        }
        LazyRow(state = stripState, modifier = Modifier.weight(1f)) {
            items(tabs.tabs, key = { it.id }) { tab ->
                val active = tab.id == tabs.activeId
                Row(
                    Modifier
                        .padding(horizontal = 2.dp, vertical = 3.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(
                            if (active) MaterialTheme.colorScheme.secondaryContainer
                            else MaterialTheme.colorScheme.surface,
                        )
                        .combinedClickable(
                            onClick = {
                                tabs.select(tab.id)
                                onSelect?.invoke()
                            },
                            onLongClick = { renaming = tab },
                        )
                        .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        labelOf(tab),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 110.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (active) MaterialTheme.colorScheme.onSecondaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Box(
                        Modifier
                            .padding(start = 4.dp)
                            .size(20.dp)
                            .clip(CircleShape)
                            .clickable { tabs.close(tab.id) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.Close, Tr.t("Close tab"), modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
        IconButton(onClick = { pickerOpen = true }) { Icon(Icons.Filled.Add, Tr.t("New tab")) }
    }

    if (pickerOpen) {
        val options = buildList {
            add(APPS_TAB to Tr.t("Apps"))
            add(FsFactory.STORAGE_LOCAL to Tr.t("Internal storage"))
            add(FsFactory.STORAGE_APP_FILES to Tr.t("App files"))
            volumes.forEach { add(it.id to it.label) }
            store.storages().forEach { add(it.id to it.name) }
        }
        AlertDialog(
            onDismissRequest = { pickerOpen = false },
            title = { Text(Tr.t("New tab")) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    options.forEach { (id, label) ->
                        Text(
                            label,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    pickerOpen = false
                                    if (id == APPS_TAB) tabs.openApps() else tabs.newTab(id)
                                    onCreated?.invoke()
                                }
                                .padding(vertical = 10.dp),
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickerOpen = false }) { Text(Tr.t("Cancel")) } },
        )
    }

    renaming?.let { tab ->
        var text by remember(tab.id, tab.name) { mutableStateOf(tab.name ?: labelOf(tab)) }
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
