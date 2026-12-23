@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.ClipEntry
import com.nikosm.filemanager.data.FileCopier
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.i18n.Tr

/** Pick a storage, then files/folders to copy into the vault (encrypted on the way in). */
@Composable
fun VaultAddScreen(onDone: () -> Unit, onAdded: (List<ClipEntry>) -> Unit = {}) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    var picked by remember { mutableStateOf<String?>(null) }
    var path by remember { mutableStateOf(FsPath.Root) }

    val sid = picked
    if (sid == null) {
        val choices = remember {
            buildList {
                if (FsFactory.hasSharedAccess()) add(FsFactory.STORAGE_LOCAL to Tr.t("Internal storage"))
                add(FsFactory.STORAGE_APP_FILES to Tr.t("App files"))
                for (v in FsFactory.removableVolumes(context)) add(v.id to v.label)
                for (st in store.storages()) add(st.id to st.name)
            }
        }
        BackHandler(onBack = onDone)
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(Tr.t("Add to vault")) },
                    navigationIcon = {
                        IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                    },
                )
            },
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
                for ((id, name) in choices) {
                    Text(
                        name,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth().clickable {
                            picked = id
                            path = FsPath.Root
                        }.padding(horizontal = 20.dp, vertical = 16.dp),
                    )
                }
            }
        }
    } else {
        BrowserScreen(
            storageId = sid,
            path = path,
            onNavigate = { path = it },
            onExit = {
                picked = null
                path = FsPath.Root
            },
            onPlay = { _, _ -> },
            onOpenImage = {},
            onOpenText = {},
            onOpenPdf = {},
            onOpenArchive = {},
            onInstall = {},
            onAddToVault = { chosen ->
                val entries = chosen.map { ClipEntry(sid, it) }
                if (entries.isNotEmpty() && !FileCopier.busy) {
                    FileCopier.start(context, entries, FsFactory.STORAGE_VAULT, FsPath.Root, move = false)
                    onAdded(entries)
                }
                onDone()
            },
        )
    }
}
