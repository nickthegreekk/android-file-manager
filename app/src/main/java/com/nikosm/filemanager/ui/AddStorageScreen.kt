@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import android.content.Context
import com.nikosm.filemanager.sftp.SftpKey
import android.content.ClipboardManager
import android.content.ClipData
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.text.selection.SelectionContainer
import com.nikosm.filemanager.i18n.Tr

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.FsSessions
import com.nikosm.filemanager.data.PinnedHostKeys
import com.nikosm.filemanager.data.Storage
import com.nikosm.filemanager.data.StorageKind
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.smb.SmbShare
import com.nikosm.filemanager.smb.SmbShares
import com.nikosm.filemanager.smb.SmbTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@Composable
fun AddStorageScreen(onDone: () -> Unit, editId: String? = null) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val scope = rememberCoroutineScope()

    // Edit mode: an existing storage prefilled; a blank password field keeps the saved one.
    val existing = remember { editId?.let { store.storage(it) } }
    val savedSecret = remember(existing) { existing?.let { store.storagePassword(it.id) } ?: "" }

    var kind by remember { mutableStateOf(existing?.kind ?: StorageKind.SMB) }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var host by remember { mutableStateOf(existing?.host ?: "") }
    var port by remember { mutableStateOf(existing?.port?.takeIf { it > 0 }?.toString() ?: "445") }
    var share by remember { mutableStateOf(existing?.share ?: "") }
    var user by remember { mutableStateOf(existing?.username ?: "") }
    var pass by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var finding by remember { mutableStateOf(false) }
    var shares by remember { mutableStateOf<List<SmbShare>?>(null) }
    var useKey by remember { mutableStateOf(existing?.let { store.sftpKey(it.id) != null } ?: false) }
    var keyPem by remember { mutableStateOf(existing?.let { store.sftpKey(it.id) } ?: "") }

    val portInt = port.toIntOrNull()
    val keyParsed = remember(keyPem) { runCatching { SftpKey.parsePrivate(keyPem) }.getOrNull() }
    val valid = host.isNotBlank() && user.isNotBlank() && portInt != null &&
        (kind != StorageKind.SMB || share.isNotBlank()) &&
        (kind != StorageKind.SFTP || !useKey || keyParsed != null)

    fun probeStorage() = Storage(
        id = "probe",
        name = "probe",
        kind = kind,
        host = host.trim(),
        port = portInt ?: 0,
        share = share.trim(),
        username = user.trim(),
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (existing != null) Tr.t("Edit storage") else Tr.t("Add storage")) },
                navigationIcon = {
                    IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState()),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = kind == StorageKind.SMB,
                    onClick = { kind = StorageKind.SMB; if (port == "22") port = "445" },
                    label = { Text("SMB") },
                )
                FilterChip(
                    selected = kind == StorageKind.SFTP,
                    onClick = { kind = StorageKind.SFTP; if (port == "445") port = "22" },
                    label = { Text("SFTP") },
                )
            }
            OutlinedTextField(name, { name = it }, label = { Text(Tr.t("Name")) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            OutlinedTextField(host, { host = it }, label = { Text(Tr.t("Host")) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            OutlinedTextField(
                port, { port = it }, label = { Text(Tr.t("Port")) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            if (kind == StorageKind.SMB) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    OutlinedTextField(
                        share, { share = it }, label = { Text(Tr.t("Share")) }, singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        enabled = !finding && host.isNotBlank() && user.isNotBlank() && portInt != null,
                        onClick = {
                            finding = true
                            result = null
                            scope.launch {
                                val outcome = withContext(Dispatchers.IO) {
                                    runCatching {
                                        SmbShares.list(
                                            SmbTarget(host = host.trim(), share = "", username = user.trim(), port = portInt ?: 445),
                                            pass.ifEmpty { savedSecret },
                                        )
                                    }
                                }
                                finding = false
                                outcome.onSuccess { all ->
                                    val disk = all.filter { it.isDisk }
                                        .sortedWith(compareBy({ it.isHidden }, { it.name.lowercase() }))
                                    if (disk.isEmpty()) result = Tr.t("The server listed no shares — type the share name above")
                                    else shares = disk
                                }.onFailure { e ->
                                    result = "Could not list shares: ${e.message ?: e::class.simpleName}"
                                }
                            }
                        },
                    ) {
                        if (finding) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(Tr.t("Find shares"))
                    }
                }
            }
            OutlinedTextField(user, { user = it }, label = { Text(Tr.t("Username")) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            if (kind == StorageKind.SFTP) {
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !useKey, onClick = { useKey = false }, label = { Text(Tr.t("Password")) })
                    FilterChip(selected = useKey, onClick = { useKey = true }, label = { Text(Tr.t("Private key")) })
                }
            }
            if (kind != StorageKind.SFTP || !useKey) {
                OutlinedTextField(
                    pass, { pass = it }, label = { Text(Tr.t("Password")) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    placeholder = if (existing != null) {
                        { Text(Tr.t("Leave empty to keep the saved password")) }
                    } else null,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
            if (kind == StorageKind.SFTP && useKey) {
                Text(
                    Tr.t("Private key (OpenSSH ed25519, no passphrase). It is stored encrypted on this phone."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
                OutlinedTextField(
                    value = keyPem, onValueChange = { keyPem = it },
                    label = { Text(Tr.t("Private key")) },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    minLines = 4, maxLines = 8,
                )
                TextButton(onClick = {
                    val g = SftpKey.generateEd25519(user.trim() + "@" + host.trim())
                    keyPem = g.privatePem
                }) { Text(Tr.t("Generate new key")) }
                if (keyPem.isNotBlank()) {
                    if (keyParsed == null) {
                        Text(
                            Tr.t("Not a valid OpenSSH ed25519 private key (or it has a passphrase)"),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        Text(Tr.t("Public key — add this line to ~/.ssh/authorized_keys on the server:"), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                        SelectionContainer {
                            Text(SftpKey.publicLine(keyParsed.publicKey, keyParsed.comment), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                        }
                        TextButton(onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText(Tr.t("public key"), SftpKey.publicLine(keyParsed.publicKey, keyParsed.comment)))
                        }) { Text(Tr.t("Copy public key")) }
                    }
                }
            }

            Row(Modifier.padding(top = 16.dp)) {
                OutlinedButton(
                    enabled = !testing && valid,
                    onClick = {
                        testing = true
                        result = null
                        scope.launch {
                            val message = withContext(Dispatchers.IO) {
                                var fs: Fs? = null
                                try {
                                    fs = FsFactory.open(context, probeStorage(), pass.ifEmpty { savedSecret }, keyPem = if (kind == StorageKind.SFTP && useKey) keyPem else null)
                                    "Connected — root lists ${fs.list(FsPath.Root).size} entries"
                                } catch (e: Exception) {
                                    "ERROR ${e::class.simpleName}: ${e.message}"
                                } finally {
                                    FsFactory.close(fs)
                                }
                            }
                            testing = false
                            result = message
                        }
                    },
                ) {
                    if (testing) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text(Tr.t("Test connection"))
                    }
                }
                Spacer(Modifier.width(12.dp))
                Button(
                    enabled = valid && !testing,
                    onClick = {
                        val old = existing
                        val storage = Storage(
                            id = old?.id ?: UUID.randomUUID().toString(),
                            name = name.trim().ifEmpty { host.trim() },
                            kind = kind,
                            host = host.trim(),
                            port = portInt ?: 0,
                            share = if (kind == StorageKind.SMB) share.trim() else "",
                            username = user.trim(),
                        )
                        store.saveStorage(storage, pass.ifEmpty { savedSecret })
                        if (kind == StorageKind.SFTP) {
                            store.setSftpKey(storage.id, if (useKey) keyPem.trim() + "\n" else null)
                        }
                        if (old != null) {
                            // Cached connections used the old host/port/password (or kind): drop them.
                            FsSessions.evict(old.id)
                            if (old.kind == StorageKind.SFTP && (old.host != storage.host || old.port != storage.port)) {
                                PinnedHostKeys.forget(context, old.host, old.port)
                            }
                        }
                        onDone()
                    },
                ) { Text(Tr.t("Save")) }
            }
            result?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp)) }
        }
    }

    shares?.let { list ->
        AlertDialog(
            onDismissRequest = { shares = null },
            title = { Text("Shares on ${host.trim()}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    list.forEach { s ->
                        Column(
                            Modifier.fillMaxWidth().clickable {
                                share = s.name
                                shares = null
                                result = null
                            }.padding(vertical = 8.dp),
                        ) {
                            Text(s.name + if (s.isHidden) Tr.t("  (hidden)") else "", style = MaterialTheme.typography.bodyLarge)
                            if (s.remark.isNotBlank()) {
                                Text(
                                    s.remark,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { shares = null }) { Text(Tr.t("Cancel")) } },
        )
    }
}
