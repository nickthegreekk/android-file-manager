@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.FsSessions
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.playback.FsDataSourceFactory

/**
 * The real media viewer: plays whatever [Fs] the route names (SMB, SFTP or local) through
 * [FsDataSourceFactory] — nothing is copied to the device first. PlayerView brings the seek bar,
 * play/pause and fullscreen controls.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(storageId: String, path: FsPath, onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val isLocal = storageId == LOCAL_STORAGE_ID
    val storage = remember(storageId) { if (isLocal) null else store.storage(storageId) }
    val fs: Fs? = remember(storageId) {
        when {
            isLocal -> FsFactory.localRoot(context)
            storage != null -> FsSessions.get(store, storage)
            else -> null
        }
    }

    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose { player?.release() }
    }

    LaunchedEffect(fs, path) {
        if (fs == null) {
            error = "Storage not found"
            return@LaunchedEffect
        }
        val exo = ExoPlayer.Builder(context).build()
        exo.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                error = "${e.errorCodeName}: ${e.message}"
            }
        })
        val uri = android.net.Uri.Builder().scheme("fs").authority(storageId).appendPath("file")
            .apply { path.segments.forEach { appendPath(it) } }
            .build()
        val source = ProgressiveMediaSource.Factory(FsDataSourceFactory(fs, path))
            .createMediaSource(MediaItem.fromUri(uri))
        exo.setMediaSource(source)
        exo.prepare()
        exo.playWhenReady = true
        player = exo
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(path.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().background(Color.Black)) {
            AndroidView(
                factory = {
                    PlayerView(it).apply {
                        useController = true
                        keepScreenOn = true
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    }
                },
                update = { it.player = player },
                modifier = Modifier.fillMaxSize(),
            )
            error?.let {
                Text(
                    it,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
            }
        }
    }
}
