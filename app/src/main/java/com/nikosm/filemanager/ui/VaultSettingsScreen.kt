@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import com.nikosm.filemanager.i18n.Tr
import com.nikosm.filemanager.vault.Kdf
import com.nikosm.filemanager.vault.VaultBiometric
import com.nikosm.filemanager.vault.VaultManager
import com.nikosm.filemanager.vault.WrongPasswordException
import com.nikosm.filemanager.vault.findFragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun VaultSettingsScreen(onBack: () -> Unit, onOpenVault: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.findFragmentActivity() }
    val unlocked by VaultManager.unlocked.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(Tr.t("Vault settings")) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                },
            )
        },
    ) { padding ->
        if (!unlocked) {
            Column(Modifier.padding(padding).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(Tr.t("Unlock the vault to change its settings."))
                Button(onClick = onOpenVault) { Text(Tr.t("Open vault")) }
            }
        } else {
            VaultSettingsContent(Modifier.padding(padding), activity, onBack)
        }
    }
}

@Composable
private fun VaultSettingsContent(mod: Modifier, activity: FragmentActivity?, onLocked: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    val meta = remember(tick) { VaultManager.readMeta(context) }

    Column(mod.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
        Text(
            Tr.t("Change password"),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
        )
        var oldPw by remember { mutableStateOf("") }
        var newPw by remember { mutableStateOf("") }
        var newPw2 by remember { mutableStateOf("") }
        var pwMsg by remember { mutableStateOf<String?>(null) }
        var pwOk by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        Column(
            Modifier.padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = oldPw, onValueChange = { oldPw = it; pwMsg = null },
                label = { Text(Tr.t("Current password")) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = newPw, onValueChange = { newPw = it; pwMsg = null },
                label = { Text(Tr.t("New password")) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = newPw2, onValueChange = { newPw2 = it; pwMsg = null },
                label = { Text(Tr.t("Repeat new password")) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            val problem = Kdf.validatePassword(newPw)
            if (newPw.isNotEmpty() && problem != null) {
                Text(
                    Tr.t(if (problem == Kdf.PasswordProblem.TOO_SHORT) "Too short" else "Needs a capital letter"),
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (newPw2.isNotEmpty() && newPw != newPw2) Text(Tr.t("Passwords do not match"), color = MaterialTheme.colorScheme.error)
            if (pwMsg != null) {
                Text(pwMsg.orEmpty(), color = if (pwOk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
            Button(
                onClick = {
                    busy = true
                    pwMsg = null
                    scope.launch {
                        val res: String? = withContext(Dispatchers.Default) {
                            try {
                                VaultManager.changePassword(context, oldPw, newPw)
                                null
                            } catch (e: WrongPasswordException) {
                                "wrong"
                            } catch (e: Exception) {
                                e.message ?: "error"
                            }
                        }
                        busy = false
                        if (res == null) {
                            pwMsg = Tr.t("Password changed")
                            pwOk = true
                            oldPw = ""
                            newPw = ""
                            newPw2 = ""
                            tick++
                        } else {
                            pwOk = false
                            pwMsg = if (res == "wrong") Tr.t("Wrong password") else res
                        }
                    }
                },
                enabled = !busy && oldPw.isNotEmpty() && problem == null && newPw.isNotEmpty() && newPw == newPw2,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(Tr.t("Change password")) }
        }

        HorizontalDivider(Modifier.padding(vertical = 12.dp))

        var bioMsg by remember { mutableStateOf<String?>(null) }
        val bioAvailable = VaultBiometric.isAvailable(context)
        val bioOn = meta?.hasBiometric() == true
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(Tr.t("Fingerprint unlock"), style = MaterialTheme.typography.bodyMedium)
                Text(
                    Tr.t("Adding or changing fingerprints on the phone resets this — unlock with the password and enable it again."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!bioAvailable) Text(Tr.t("No fingerprint is set up on this phone."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (bioMsg != null) Text(bioMsg.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = bioOn,
                enabled = bioAvailable,
                onCheckedChange = { want ->
                    bioMsg = null
                    val m = VaultManager.readMeta(context)
                    if (m == null) {
                        bioMsg = "no vault"
                    } else if (want) {
                        if (activity == null) {
                            bioMsg = "unavailable"
                        } else {
                            VaultBiometric.enroll(activity, onDone = { tick++; bioMsg = null }, onErr = { bioMsg = it })
                        }
                    } else {
                        VaultManager.writeMeta(context, m.withoutBiometric())
                        VaultBiometric.reset()
                        tick++
                    }
                },
            )
        }

        HorizontalDivider(Modifier.padding(vertical = 12.dp))

        VaultTrashSection(tick = tick, onChanged = { tick++ })

        HorizontalDivider(Modifier.padding(vertical = 12.dp))

        Button(
            onClick = {
                VaultManager.lock()
                onLocked()
            },
            modifier = Modifier.padding(horizontal = 20.dp).fillMaxWidth(),
        ) { Text(Tr.t("Lock vault now")) }
    }
}

@Composable
private fun VaultTrashSection(tick: Int, onChanged: () -> Unit) {
    val context = LocalContext.current
    val index = remember(tick) { VaultManager.indexOrNull() }
    val trashed = remember(tick) {
        index?.let { idx ->
            idx.trashed().filter { e -> val pid = e.parentId; pid == null || idx.get(pid)?.trashed != true }
        }.orEmpty()
    }
    Text(
        Tr.t("Vault trash") + " (" + trashed.size + ")",
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
    )
    if (trashed.isEmpty()) {
        Text(
            Tr.t("Trash is empty"),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
    } else {
        for (e in trashed) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(e.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = {
                    index?.restore(e.id)
                    VaultManager.saveIndex(context)
                    onChanged()
                }) { Text(Tr.t("Restore")) }
                TextButton(onClick = {
                    VaultManager.deleteForever(context, e.id)
                    onChanged()
                }) { Text(Tr.t("Delete forever")) }
            }
        }
        OutlinedButton(
            onClick = {
                VaultManager.emptyTrash(context)
                onChanged()
            },
            modifier = Modifier.padding(horizontal = 20.dp).fillMaxWidth(),
        ) { Text(Tr.t("Empty trash")) }
    }
}
