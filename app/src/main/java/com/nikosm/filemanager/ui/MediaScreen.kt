@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.MediaIndex
import com.nikosm.filemanager.data.MediaItem
import com.nikosm.filemanager.data.MediaKind
import com.nikosm.filemanager.data.PlaybackPositions
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun mediaIcon(kind: MediaKind): ImageVector = when (kind) {
    MediaKind.VIDEO -> Icons.Filled.Movie
    MediaKind.IMAGE -> Icons.Filled.PhotoLibrary
    MediaKind.AUDIO -> Icons.Filled.MusicNote
}

/** All videos / photos / music on the device, via MediaStore, newest first. */
@Composable
fun MediaScreen(
    kind: MediaKind,
    onOpenImage: (String, FsPath) -> Unit,
    onPlay: (String, FsPath) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(FsFactory.hasSharedAccess()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = FsFactory.hasSharedAccess()
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var items by remember { mutableStateOf<List<MediaItem>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(kind, granted, reload) {
        if (!granted) return@LaunchedEffect
        try {
            items = withContext(Dispatchers.IO) { MediaIndex.list(context, kind) }
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e::class.simpleName
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(kind.label) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            val current = items
            when {
                !granted -> PermissionPanel { FsFactory.openAllFilesSettings(context) }
                error != null -> Text(error ?: "", modifier = Modifier.align(Alignment.Center).padding(24.dp))
                current == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                current.isEmpty() -> Text(
                    "No ${kind.label.lowercase()} found on this device",
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(current, key = { it.storageId + ":" + it.path.toString() }) { item ->
                        MediaRow(item, kind, resumeTick) {
                            if (kind == MediaKind.IMAGE) onOpenImage(item.storageId, item.path)
                            else onPlay(item.storageId, item.path)
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaRow(item: MediaItem, kind: MediaKind, resumeTick: Int, onClick: () -> Unit) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(mediaIcon(kind), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val meta = buildString {
                append(formatBytes(item.size))
                append(" · ")
                append(formatDate(item.dateMillis))
                item.bucket?.let { append(" · "); append(it) }
                item.durationMillis?.takeIf { it > 0 }?.let {
                    append(" · ")
                    val totalSeconds = it / 1000
                    append("${totalSeconds / 60}:${(totalSeconds % 60).toString().padStart(2, '0')}")
                }
                if (kind != MediaKind.IMAGE && resumeTick >= 0) {
                    PlaybackPositions.label(context, item.storageId, item.path)?.let { append(" · "); append(it) }
                }
            }
            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}
