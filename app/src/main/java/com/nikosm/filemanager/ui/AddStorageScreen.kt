@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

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
import com.nikosm.filemanager.data.Storage
import com.nikosm.filemanager.data.StorageKind
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@Composable
fun AddStorageScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val scope = rememberCoroutineScope()

    var kind by remember { mutableStateOf(StorageKind.SMB) }
    var name by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("445") }
    var share by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }

    val portInt = port.toIntOrNull()
    val valid = host.isNotBlank() && user.isNotBlank() && portInt != null &&
        (kind != StorageKind.SMB || share.isNotBlank())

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
                title = { Text("Add storage") },
                navigationIcon = {
                    IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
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
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            OutlinedTextField(host, { host = it }, label = { Text("Host") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            OutlinedTextField(
                port, { port = it }, label = { Text("Port") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            if (kind == StorageKind.SMB) {
                OutlinedTextField(share, { share = it }, label = { Text("Share") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
            OutlinedTextField(user, { user = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            OutlinedTextField(
                pass, { pass = it }, label = { Text("Password") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )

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
                                    fs = FsFactory.open(context, probeStorage(), pass)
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
                        Text("Test connection")
                    }
                }
                Spacer(Modifier.width(12.dp))
                Button(
                    enabled = valid && !testing,
                    onClick = {
                        val storage = Storage(
                            id = UUID.randomUUID().toString(),
                            name = name.trim().ifEmpty { host.trim() },
                            kind = kind,
                            host = host.trim(),
                            port = portInt ?: 0,
                            share = share.trim(),
                            username = user.trim(),
                        )
                        store.saveStorage(storage, pass)
                        onDone()
                    },
                ) { Text("Save") }
            }
            result?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp)) }
        }
    }
}
