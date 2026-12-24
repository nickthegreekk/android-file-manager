@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material.icons.filled.DeleteSweep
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
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.i18n.Tr
import com.nikosm.filemanager.vault.VaultIndex
import com.nikosm.filemanager.vault.VaultManager
import android.widget.Toast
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
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    var confirmEmpty by remember { mutableStateOf(false) }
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
            EmptyState(
                Tr.t("Trash is empty"),
                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                icon = Icons.Filled.DeleteSweep,
            )
        } else {
            for (e in trashed) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(e.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = {
                        // Restore and save the index as one transaction: the index lock is held
                        // across both (VaultFs and VaultManager do the same), a failed save rolls
                        // the in-memory tree back, and the encrypted I/O runs off the UI thread.
                        scope.launch {
                            val failure = withContext(Dispatchers.IO) {
                                var err: String? = null
                                synchronized(VaultManager.indexLock) {
                                    val idx = VaultManager.indexOrNull()
                                    if (idx != null) {
                                        val snapshot = VaultIndex(idx.all())
                                        idx.restore(e.id)
                                        try {
                                            VaultManager.saveIndex(context)
                                        } catch (ex: Exception) {
                                            idx.replaceWith(snapshot)
                                            err = ex.message ?: ex::class.simpleName
                                        }
                                    }
                                }
                                err
                            }
                            if (failure != null) {
                                Toast.makeText(context, Tr.t("Could not restore:") + " " + failure, Toast.LENGTH_LONG).show()
                            }
                            tick++
                        }
                    }) { Text(Tr.t("Restore")) }
                    TextButton(onClick = { confirmDelete = e.id }) { Text(Tr.t("Delete forever")) }
                }
            }
            OutlinedButton(
                onClick = { confirmEmpty = true },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(Tr.t("Empty trash")) }
        }
    }
    if (confirmDelete != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(Tr.t("Delete forever?")) },
            text = { Text(Tr.t("This permanently deletes the item. This cannot be undone.")) },
            confirmButton = {
                TextButton(onClick = {
                    val id = confirmDelete
                    confirmDelete = null
                    if (id != null) {
                        scope.launch {
                            val failure = withContext(Dispatchers.IO) {
                                try {
                                    VaultManager.deleteForever(context, id)
                                    null
                                } catch (ex: Exception) {
                                    ex.message ?: ex::class.simpleName
                                }
                            }
                            if (failure != null) {
                                Toast.makeText(context, Tr.t("Could not delete:") + " " + failure, Toast.LENGTH_LONG).show()
                            }
                            tick++
                        }
                    }
                }) { Text(Tr.t("Yes")) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(Tr.t("No")) } },
        )
    }
    if (confirmEmpty) {
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text(Tr.t("Empty trash?")) },
            text = { Text(Tr.t("This permanently deletes everything in the vault trash. This cannot be undone.")) },
            confirmButton = {
                TextButton(onClick = {
                    confirmEmpty = false
                    scope.launch {
                        val failure = withContext(Dispatchers.IO) {
                            try {
                                VaultManager.emptyTrash(context)
                                null
                            } catch (ex: Exception) {
                                ex.message ?: ex::class.simpleName
                            }
                        }
                        if (failure != null) {
                            Toast.makeText(context, Tr.t("Could not delete:") + " " + failure, Toast.LENGTH_LONG).show()
                        }
                        tick++
                    }
                }) { Text(Tr.t("Yes")) }
            },
            dismissButton = { TextButton(onClick = { confirmEmpty = false }) { Text(Tr.t("No")) } },
        )
    }
}
