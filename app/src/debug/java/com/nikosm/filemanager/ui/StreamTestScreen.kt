package com.nikosm.filemanager.ui

import android.net.Uri
import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.LocalFs
import com.nikosm.filemanager.fs.readAllBytes
import com.nikosm.filemanager.fs.writeAllBytes
import com.nikosm.filemanager.playback.FsDataSourceFactory
import com.nikosm.filemanager.smb.SmbFs
import com.nikosm.filemanager.smb.SmbTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val STREAM_TAG = "StreamTest"
private const val LOCAL_VIDEO = "video.mp4"

/**
 * Development harness for streaming media straight from a share: upload a local test clip to the
 * share, delete the local copy, then play it from the share with no local file existing at all.
 * Not a product screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun StreamTestScreen(
    initialHost: String,
    initialShare: String,
    initialUser: String,
    initialPath: String,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var host by remember { mutableStateOf(initialHost) }
    var share by remember { mutableStateOf(initialShare) }
    var user by remember { mutableStateOf(initialUser) }
    var remotePath by remember { mutableStateOf(initialPath) }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var lines by remember { mutableStateOf(emptyList<String>()) }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var playerFs by remember { mutableStateOf<SmbFs?>(null) }
    var poller by remember { mutableStateOf<Job?>(null) }

    fun log(line: String) {
        Log.i(STREAM_TAG, line)
        lines = lines + line
    }

    fun stopPlayer() {
        poller?.cancel()
        poller = null
        player?.release()
        player = null
        runCatching { playerFs?.close() }
        playerFs = null
    }

    DisposableEffect(Unit) {
        onDispose { stopPlayer() }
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

    Scaffold(topBar = { TopAppBar(title = { Text("Stream harness") }) }) { padding ->
        Column(
            Modifier.padding(padding).padding(12.dp).fillMaxSize().verticalScroll(rememberScrollState()),
        ) {
            OutlinedTextField(host, { host = it }, label = { Text("Host") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(share, { share = it }, label = { Text("Share") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(user, { user = it }, label = { Text("User") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                pass, { pass = it }, label = { Text("Password") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(remotePath, { remotePath = it }, label = { Text("Path on the share") }, singleLine = true, modifier = Modifier.fillMaxWidth())

            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Button(
                    enabled = !busy && pass.isNotEmpty(),
                    onClick = {
                        run {
                            val local = LocalFs(localDir(context, "sync-local").toPath())
                            val target = SmbTarget(host.trim(), share.trim(), user.trim())
                            withContext(Dispatchers.IO) {
                                SmbFs(target, pass).use { remote ->
                                    val bytes = local.readAllBytes(FsPath.of(LOCAL_VIDEO))
                                    remote.writeAllBytes(FsPath.of(remotePath.trim()), bytes)
                                    log("uploaded ${bytes.size} bytes to /${remotePath.trim()}")
                                }
                            }
                        }
                    },
                    modifier = Modifier.padding(end = 6.dp),
                ) { Text("Upload local") }
                Button(
                    enabled = !busy,
                    onClick = {
                        run {
                            val local = LocalFs(localDir(context, "sync-local").toPath())
                            withContext(Dispatchers.IO) { local.delete(FsPath.of(LOCAL_VIDEO)) }
                            log("deleted the local copy: ${LOCAL_VIDEO}")
                        }
                    },
                    modifier = Modifier.padding(end = 6.dp),
                ) { Text("Delete local") }
                Button(
                    enabled = !busy && pass.isNotEmpty(),
                    onClick = {
                        stopPlayer()
                        val target = SmbTarget(host.trim(), share.trim(), user.trim())
                        val fs = SmbFs(target, pass)
                        playerFs = fs
                        val fsPath = FsPath.of(remotePath.trim())
                        val uri = Uri.Builder().scheme("fs").authority("smb").appendPath("share")
                            .apply { for (segment in fsPath.segments) appendPath(segment) }
                            .build()
                        val source = ProgressiveMediaSource.Factory(FsDataSourceFactory(fs, fsPath))
                            .createMediaSource(MediaItem.fromUri(uri))
                        val exo = ExoPlayer.Builder(context).build()
                        exo.addListener(object : Player.Listener {
                            override fun onPlaybackStateChanged(state: Int) {
                                log(
                                    "state " + when (state) {
                                        Player.STATE_IDLE -> "IDLE"
                                        Player.STATE_BUFFERING -> "BUFFERING"
                                        Player.STATE_READY -> "READY"
                                        Player.STATE_ENDED -> "ENDED"
                                        else -> "$state"
                                    },
                                )
                            }

                            override fun onIsPlayingChanged(isPlaying: Boolean) {
                                log("isPlaying=$isPlaying")
                            }

                            override fun onPlayerError(error: PlaybackException) {
                                log("PLAYER ERROR ${error.errorCodeName}: ${error.message}")
                            }
                        })
                        exo.setMediaSource(source)
                        exo.prepare()
                        exo.playWhenReady = true
                        player = exo
                        log("playing /${remotePath.trim()} straight from the share (position 0)")
                        poller = scope.launch {
                            while (isActive) {
                                delay(1000)
                                val pos = exo.currentPosition
                                val dur = exo.duration
                                log("position ${pos / 1000}s / ${if (dur > 0) "${dur / 1000}s" else "?"}")
                            }
                        }
                    },
                ) { Text("Play from share") }
            }

            AndroidView(
                factory = { PlayerView(it).apply { useController = true } },
                update = { it.player = player },
                modifier = Modifier.fillMaxWidth().height(220.dp),
            )

            lines.forEach { line -> Text(line, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

private fun localDir(context: android.content.Context, name: String): File =
    File(context.getExternalFilesDir(null), name).apply { mkdirs() }
