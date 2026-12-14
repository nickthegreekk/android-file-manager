package com.nikosm.filemanager.ui

import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.readAllBytes
import com.nikosm.filemanager.fs.writeAllBytes
import com.nikosm.filemanager.smb.SmbFs
import com.nikosm.filemanager.smb.SmbTarget
import kotlinx.coroutines.launch

/**
 * A development harness, not a product screen: proves [SmbFs] against a real share from a real
 * device, one step at a time, so a failure names the operation that broke.
 *
 * It only ever touches `<dir>/smoke-<timestamp>.part|txt` and deletes what it created. The
 * password is typed on the device and never leaves it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmbTestScreen(
    initialHost: String,
    initialShare: String,
    initialUser: String,
    initialDir: String,
) {
    var host by remember { mutableStateOf(initialHost) }
    var share by remember { mutableStateOf(initialShare) }
    var user by remember { mutableStateOf(initialUser) }
    var dir by remember { mutableStateOf(initialDir) }
    var password by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var lines by remember { mutableStateOf(emptyList<String>()) }
    val scope = rememberCoroutineScope()

    Scaffold(topBar = { TopAppBar(title = { Text("SMB smoke test") }) }) { padding ->
        Column(Modifier.padding(padding).padding(16.dp).fillMaxSize()) {
            OutlinedTextField(host, { host = it }, label = { Text("Host") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(share, { share = it }, label = { Text("Share") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(user, { user = it }, label = { Text("User") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                password,
                { password = it },
                label = { Text("Password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(dir, { dir = it }, label = { Text("Folder on the share") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(
                onClick = {
                    running = true
                    lines = emptyList()
                    scope.launch {
                        smoke(
                            target = SmbTarget(host = host.trim(), share = share.trim(), username = user.trim()),
                            password = password,
                            dir = dir.trim(),
                            log = { line ->
                                Log.i("SmbSmoke", line)
                                lines = lines + line
                            },
                        )
                        running = false
                    }
                },
                enabled = !running && host.isNotBlank() && share.isNotBlank(),
                modifier = Modifier.padding(vertical = 12.dp),
            ) {
                Text(if (running) "Running…" else "Run smoke test")
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(lines) { line -> Text(line, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

private suspend fun smoke(
    target: SmbTarget,
    password: String,
    dir: String,
    log: (String) -> Unit,
) {
    var failed = false

    suspend fun step(name: String, block: suspend () -> String) {
        if (failed) return
        try {
            log("OK   $name — ${block()}")
        } catch (e: Exception) {
            failed = true
            log("FAIL $name — ${e::class.simpleName}: ${e.message}")
        }
    }

    val fs = SmbFs(target, password)
    val stamp = System.currentTimeMillis()
    val base = FsPath.of(dir)
    val part = base.child("smoke-$stamp.part")
    val done = base.child("smoke-$stamp.txt")
    val payload = "hello from SmbFs at $stamp\n".toByteArray()

    log("target ${target.toString()} dir=/$dir")
    try {
        step("connect and list root") { "${fs.list(FsPath.Root).size} entries" }
        step("mkdir /$dir") { fs.createDirectory(base); "ok" }
        step("write ${part.name}") { fs.writeAllBytes(part, payload); "${payload.size} bytes" }
        step("stat the .part") {
            val s = fs.stat(part)
            "${s.size} bytes, id=${s.fileId}, mtime=${s.mtimeMillis}"
        }
        step("rename .part -> .txt (atomic commit path)") { fs.rename(part, done); "ok" }
        step("setMtime and read it back") {
            val wanted = stamp - 86_400_000L
            fs.setMtime(done, wanted)
            val got = fs.stat(done).mtimeMillis
            if (got == wanted) "took ($got)" else "SERVER IGNORED IT — asked $wanted, got $got"
        }
        step("read back") {
            val back = String(fs.readAllBytes(done))
            if (back == String(payload)) "content matches" else "MISMATCH: $back"
        }
        step("delete") { fs.delete(done); "ok" }
    } finally {
        runCatching { fs.close() }
    }
    log(if (failed) "STOPPED at the failing step" else "DONE — every step passed")
}
