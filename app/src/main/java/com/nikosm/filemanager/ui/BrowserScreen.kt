package com.nikosm.filemanager.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.FsStat
import com.nikosm.filemanager.fs.LocalFs
import com.nikosm.filemanager.fs.writeAllBytes
import kotlinx.coroutines.launch

/**
 * Base smoke screen: lists the app's own external files directory *through [Fs]*, so the
 * abstraction is exercised on a device before any UI depends on it. Deliberately not the real
 * browser yet — no navigation, no SAF, no share mounting.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen() {
    val context = LocalContext.current
    val root = remember { context.getExternalFilesDir(null) }
    val fileSystem = remember(root) { root?.let { LocalFs(it.toPath()) } }
    var entries by remember { mutableStateOf<List<FsStat>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(fileSystem, reload) {
        if (fileSystem == null) {
            error = "no external files directory on this device"
            return@LaunchedEffect
        }
        runCatching { fileSystem.list(FsPath.Root) }
            .onSuccess { entries = it; error = null }
            .onFailure { error = it.message }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Android File Manager") }) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                text = { Text("Write probe") },
                icon = {},
                onClick = {
                    val fs = fileSystem ?: return@ExtendedFloatingActionButton
                    scope.launch {
                        val stamp = System.currentTimeMillis()
                        runCatching {
                            fs.writeAllBytes(
                                FsPath.of("probe.txt"),
                                "written through the Fs abstraction at $stamp\n".toByteArray(),
                            )
                        }.onFailure { error = it.message }
                        reload++
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Text(
                text = root?.absolutePath ?: "?",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            error?.let {
                Text(
                    text = "error: $it",
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(16.dp),
                )
            }
            if (entries.isEmpty() && error == null) {
                Text("empty", modifier = Modifier.padding(16.dp))
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(entries, key = { it.path.toString() }) { entry ->
                    EntryRow(entry)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EntryRow(entry: FsStat) {
    ListItem(
        headlineContent = { Text(entry.path.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(if (entry.isDirectory) "directory" else "${entry.size} bytes · ${entry.mtimeMillis}")
        },
    )
    HorizontalDivider()
}
