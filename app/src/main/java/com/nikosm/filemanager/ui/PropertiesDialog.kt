package com.nikosm.filemanager.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.FsStat
import com.nikosm.filemanager.fs.listRecursive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Details / properties for one entry: name, location, type, size (folders measured recursively),
 * modified date and the backend's id when it has one. returns nothing while it reads.
 */
@Composable
fun PropertiesDialog(context: Context, storageId: String, path: FsPath, onDismiss: () -> Unit) {
    val store = remember { AppStore(context) }
    var stat by remember(storageId, path) { mutableStateOf<FsStat?>(null) }
    var extra by remember(storageId, path) { mutableStateOf<String?>(null) }
    var failed by remember(storageId, path) { mutableStateOf(false) }
    LaunchedEffect(storageId, path) {
        withContext(Dispatchers.IO) {
            try {
                val fs = FsFactory.resolve(context, store, storageId) ?: return@withContext
                val st = fs.stat(path)
                if (st.isDirectory) {
                    val walk = fs.listRecursive(path)
                    extra = "${walk.files.size} file(s) · ${formatBytes(walk.files.sumOf { it.size })}" +
                        if (walk.failures.isNotEmpty()) " · ${walk.failures.size} unreadable" else ""
                }
                stat = st
            } catch (e: Exception) {
                failed = true
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Details") },
        text = {
            Column {
                val st = stat
                if (st == null) {
                    if (failed) {
                        Text("Could not read the details.", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                            Text("Reading…", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                } else {
                    PropRow("Name", path.name)
                    PropRow("Location", "${storageLabel(context, storageId)}:${path.toString()}")
                    PropRow("Type", if (st.isDirectory) "Folder" else mimeTypeOf(path.name))
                    if (st.isDirectory) {
                        PropRow("Size", extra ?: "Measuring…")
                    } else {
                        PropRow("Size", formatBytes(st.size))
                    }
                    PropRow("Modified", formatDate(st.mtimeMillis))
                    st.fileId?.let { PropRow("Id", it) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun PropRow(label: String, value: String) {
    Row(Modifier.padding(vertical = 3.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(84.dp),
        )
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}
