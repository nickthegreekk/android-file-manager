@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.i18n.Tr
import com.nikosm.filemanager.vault.VaultManager
import com.nikosm.filemanager.vault.findFragmentActivity

@Composable
fun VaultTrashScreen(onBack: () -> Unit, onOpenVault: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.findFragmentActivity() }
    val unlocked by VaultManager.unlocked.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(Tr.t("Vault trash")) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                },
            )
        },
    ) { padding ->
        if (!unlocked) {
            Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(Tr.t("Unlock the vault to change its settings."))
                UnlockSection(activity = activity, onUnlocked = {})
            }
        } else {
            VaultTrashContent(Modifier.padding(padding))
        }
    }
}

@Composable
private fun VaultTrashContent(mod: Modifier) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val index = remember(tick) { VaultManager.indexOrNull() }
    val trashed = remember(tick) {
        index?.let { idx ->
            idx.trashed().filter { e -> val pid = e.parentId; pid == null || idx.get(pid)?.trashed != true }
        }.orEmpty()
    }
    Column(
        mod.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (trashed.isEmpty()) {
            Text(
                Tr.t("Trash is empty"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            for (e in trashed) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(e.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = {
                        index?.restore(e.id)
                        VaultManager.saveIndex(context)
                        tick++
                    }) { Text(Tr.t("Restore")) }
                    TextButton(onClick = {
                        VaultManager.deleteForever(context, e.id)
                        tick++
                    }) { Text(Tr.t("Delete forever")) }
                }
            }
            OutlinedButton(
                onClick = {
                    VaultManager.emptyTrash(context)
                    tick++
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(Tr.t("Empty trash")) }
        }
    }
}
