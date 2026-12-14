package com.nikosm.filemanager.ui

import android.content.Context
import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.SqliteSyncIndex
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.LocalFs
import com.nikosm.filemanager.fs.WriteMode
import com.nikosm.filemanager.smb.SmbFs
import com.nikosm.filemanager.smb.SmbTarget
import com.nikosm.filemanager.sync.SyncAction
import com.nikosm.filemanager.sync.SyncExecutor
import com.nikosm.filemanager.sync.SyncListener
import com.nikosm.filemanager.sync.SyncMode
import com.nikosm.filemanager.sync.SyncPair
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

private const val TAG = "SyncTest"
private const val BIG = "big.bin"
private const val PAIR_ID = "harness"

/**
 * Development harness for the sync engine: make a big file, sync it, verify both sides by hash, and
 * survive being killed in the middle. Not a product screen — the real one arrives with the browser.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncTestScreen(
    initialHost: String,
    initialShare: String,
    initialUser: String,
    initialLocal: String,
    initialRemote: String,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var host by remember { mutableStateOf(initialHost) }
    var share by remember { mutableStateOf(initialShare) }
    var user by remember { mutableStateOf(initialUser) }
    var localName by remember { mutableStateOf(initialLocal) }
    var remoteDir by remember { mutableStateOf(initialRemote) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var lines by remember { mutableStateOf(emptyList<String>()) }

    fun log(line: String) {
        Log.i(TAG, line)
        lines = lines + line
    }

    fun run(block: suspend () -> Unit) {
        busy = true
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                log("ERROR ${e::class.simpleName}: ${e.message}")
            } finally {
                busy = false
            }
        }
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Sync harness") }) }) { padding ->
        Column(
            Modifier.padding(padding).padding(12.dp).fillMaxSize().verticalScroll(rememberScrollState()),
        ) {
            OutlinedTextField(host, { host = it }, label = { Text("Host") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(share, { share = it }, label = { Text("Share") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(user, { user = it }, label = { Text("User") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                password, { password = it }, label = { Text("Password") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(localName, { localName = it }, label = { Text("Local folder (under app files dir)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(remoteDir, { remoteDir = it }, label = { Text("Folder on the share") }, singleLine = true, modifier = Modifier.fillMaxWidth())

            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Button(
                    onClick = {
                        run {
                            val local = LocalFs(localDir(context, localName).toPath())
                            log("writing 200 MB into ${localName}/$BIG ...")
                            val started = System.currentTimeMillis()
                            makeBigFile(local, FsPath.of(BIG), 200)
                            log("wrote it in ${(System.currentTimeMillis() - started) / 1000}s")
                        }
                    },
                    enabled = !busy,
                ) { Text("Make 200 MB") }
                Button(
                    onClick = {
                        run {
                            val local = LocalFs(localDir(context, localName).toPath())
                            val target = SmbTarget(host.trim(), share.trim(), user.trim())
                            withContext(Dispatchers.IO) {
                                SmbFs(target, password).use { remote ->
                                    remote.createDirectory(FsPath.of(remoteDir))
                                    scan(remote, FsPath.of(remoteDir), ::log)
                                    val index = SqliteSyncIndex(context, PAIR_ID)
                                    try {
                                        val pair = SyncPair(PAIR_ID, local, FsPath.Root, remote, FsPath.of(remoteDir), SyncMode.TWO_WAY, false)
                                        val report = SyncExecutor().run(pair, index, object : SyncListener {
                                            override fun onAction(action: SyncAction) = log("plan $action")
                                            override fun onProgress(path: FsPath, done: Long, total: Long) {
                                                if (done == total || done % (16L * 1024 * 1024) < 64 * 1024) {
                                                    log("  ${path.name}: $done / $total")
                                                }
                                            }
                                            override fun onConflict(path: FsPath, keptAs: FsPath) = log("conflict $path kept as $keptAs")
                                        })
                                        log("planned ${report.actions.size}, transferred ${report.transferredFiles} files, ${report.transferredBytes} bytes")
                                        log("conflicts=${report.conflicts.size} failures=${report.failures.size} aborted=${report.aborted}")
                                        report.failures.forEach { log("  FAIL ${it.path}: ${it.error.message}") }
                                        log(if (report.isComplete) "SYNC COMPLETE" else "SYNC INCOMPLETE")
                                    } finally {
                                        index.close()
                                    }
                                }
                            }
                        }
                    },
                    enabled = !busy && password.isNotEmpty(),
                    modifier = Modifier.padding(end = 8.dp),
                ) { Text("Sync") }
                Button(
                    onClick = {
                        run {
                            val local = LocalFs(localDir(context, localName).toPath())
                            val target = SmbTarget(host.trim(), share.trim(), user.trim())
                            withContext(Dispatchers.IO) {
                                SmbFs(target, password).use { remote ->
                                    val here = sha256(local, FsPath.of(BIG))
                                    val there = sha256(remote, FsPath.of(remoteDir).child(BIG))
                                    log("local  $here")
                                    log("remote $there")
                                    log(if (here == there) "VERIFIED: both sides identical" else "MISMATCH between sides")
                                }
                            }
                        }
                    },
                    enabled = !busy && password.isNotEmpty(),
                ) { Text("Verify") }
            }

            lines.forEach { line -> Text(line, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

private fun localDir(context: Context, name: String): File =
    File(context.getExternalFilesDir(null), name).apply { mkdirs() }

private suspend fun scan(fs: Fs, dir: FsPath, log: (String) -> Unit) {
    val entries = try {
        fs.list(dir)
    } catch (e: Exception) {
        log("cannot list $dir: ${e.message}")
        return
    }
    log("remote $dir holds ${entries.size} entries:")
    entries.forEach { log("  ${it.path.name} ${it.size} bytes mtime=${it.mtimeMillis}") }
}

private suspend fun makeBigFile(fs: LocalFs, path: FsPath, megabytes: Int): Unit = withContext(Dispatchers.IO) {
    val chunk = ByteArray(1024 * 1024)
    fs.openWrite(path, WriteMode.Truncate).use { out ->
        for (block in 0 until megabytes) {
            for (i in chunk.indices) chunk[i] = ((block + i) and 0xFF).toByte()
            out.write(chunk)
        }
    }
}

private suspend fun sha256(fs: Fs, path: FsPath): String = withContext(Dispatchers.IO) {
    val digest = MessageDigest.getInstance("SHA-256")
    fs.openRead(path).use { input ->
        val buffer = ByteArray(256 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    digest.digest().joinToString("") { "%02x".format(it) }
}
