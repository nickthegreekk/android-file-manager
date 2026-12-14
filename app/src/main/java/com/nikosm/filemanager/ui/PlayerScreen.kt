@file:OptIn(ExperimentalMaterial3Api::class)
@file:androidx.annotation.OptIn(UnstableApi::class)

package com.nikosm.filemanager.ui

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.nikosm.filemanager.data.PlaybackPositions
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.playback.PREFERRED_SUBTITLE_LANGUAGES
import com.nikosm.filemanager.playback.FsUriDataSourceFactory
import com.nikosm.filemanager.playback.PlaybackService
import com.nikosm.filemanager.playback.externalSubtitles
import com.nikosm.filemanager.playback.fsMediaUri
import com.nikosm.filemanager.playback.subtitleLanguageName
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * The media screen. The actual player lives in [PlaybackService] (a MediaSessionService), so
 * audio keeps playing in the background and shows in the media notification; this screen only
 * holds a [MediaController] and a PlayerView. The media item's URI is `sbfs://…`, resolved by
 * FsUriDataSource back to the storage + FsPath, so SMB/SFTP streams play with no local copy.
 *
 * Subtitles: embedded tracks (MKV/MP4) are picked up from the file, external `Name.srt` /
 * `Name.en.srt` / `Name.pt-BR.srt` / `.vtt` siblings are discovered next to the video. Preferred
 * languages are en → el → es → pt → pt-BR; the CC button lets you choose any track or turn them off.
 * Leaving a video stops playback; a saved position resumes with a "Resumed at …" notice.
 */
@Composable
fun PlayerScreen(storageId: String, path: FsPath, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var controller by remember { mutableStateOf<Player?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var audioNotice by remember { mutableStateOf<String?>(null) }
    var resumedNotice by remember { mutableStateOf<String?>(null) }
    var textTracks by remember { mutableStateOf<List<Tracks.Group>>(emptyList()) }
    var ccMenu by remember { mutableStateOf(false) }

    val externalSubs by produceState<List<MediaItem.SubtitleConfiguration>?>(initialValue = null, storageId, path) {
        value = externalSubtitles(context, storageId, path)
    }

    LaunchedEffect(resumedNotice) {
        if (resumedNotice != null) {
            delay(4000)
            resumedNotice = null
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun rememberPosition(player: Player?) {
        val c = player ?: return
        val pos = c.currentPosition
        if (pos <= 0) return
        PlaybackPositions.save(context, storageId, path, pos, c.duration)
    }

    DisposableEffect(storageId, path, externalSubs) {
        val subs = externalSubs
        if (subs == null) {
            onDispose { }
        } else {
            var resumed = false
            fun buildListener(c: Player) = object : Player.Listener {
                override fun onPlayerError(e: PlaybackException) {
                    error = "${e.errorCodeName}: ${e.message}"
                }

                override fun onTracksChanged(tracks: Tracks) {
                    val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                    audioNotice = if (audio.isNotEmpty() && audio.none { it.isSupported }) {
                        "This file's audio has no decoder on this device. Open it with VLC to hear it."
                    } else {
                        null
                    }
                    textTracks = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.isSupported }
                }

                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY && !resumed) {
                        resumed = true
                        val saved = PlaybackPositions.get(context, storageId, path)
                        val duration = c.duration
                        if (saved > 0 && (duration <= 0 || saved < duration - 10_000)) {
                            c.seekTo(saved)
                            val totalSeconds = saved / 1000
                            val h = totalSeconds / 3600
                            val m = (totalSeconds % 3600) / 60
                            val s = totalSeconds % 60
                            resumedNotice = "Resumed at " + if (h > 0) {
                                String.format(Locale.US, "%d:%02d:%02d", h, m, s)
                            } else {
                                String.format(Locale.US, "%d:%02d", m, s)
                            }
                        }
                    } else if (state == Player.STATE_ENDED) {
                        PlaybackPositions.clear(context, storageId, path)
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!isPlaying) rememberPosition(c)
                }
            }
            fun start(c: Player) {
                c.addListener(buildListener(c))
                c.setMediaItem(
                    MediaItem.Builder()
                        .setUri(fsMediaUri(storageId, path))
                        .setSubtitleConfigurations(subs)
                        .build(),
                )
                c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
                    .setPreferredTextLanguages(*PREFERRED_SUBTITLE_LANGUAGES)
                    .build()
                c.prepare()
                c.playWhenReady = true
                controller = c
            }
            if (isVideo(path.name)) {
                // A MediaController gets no cues from the MediaSession, so a video needs its own
                // local player for subtitles; a video also must not keep playing off-screen.
                val renderers = DefaultRenderersFactory(context)
                    .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                val exo = ExoPlayer.Builder(context, renderers)
                    .setMediaSourceFactory(DefaultMediaSourceFactory(FsUriDataSourceFactory(context)))
                    .build()
                start(exo)
                onDispose {
                    rememberPosition(controller)
                    exo.stop()
                    exo.release()
                    controller = null
                }
            } else {
                val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
                val future = MediaController.Builder(context, token).buildAsync()
                future.addListener({
                    try {
                        start(future.get())
                    } catch (e: Exception) {
                        error = e.message ?: "playback service unavailable"
                    }
                }, ContextCompat.getMainExecutor(context))
                onDispose {
                    rememberPosition(controller)
                    MediaController.releaseFuture(future)
                    controller = null
                }
            }
        }
    }

    val notice = audioNotice ?: resumedNotice

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(path.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    if (textTracks.isNotEmpty()) {
                        IconButton(onClick = { ccMenu = true }) { Icon(Icons.Filled.Subtitles, "Subtitles") }
                        DropdownMenu(expanded = ccMenu, onDismissRequest = { ccMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Off") },
                                onClick = {
                                    ccMenu = false
                                    controller?.let { c ->
                                        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
                                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                            .build()
                                    }
                                },
                            )
                            val ordered = textTracks.sortedBy { g ->
                                val f = g.getTrackFormat(0)
                                if (f.label != null || (f.language != null && f.language != "und")) 0 else 1
                            }
                            var unnamed = 0
                            ordered.forEach { group ->
                                val format = group.getTrackFormat(0)
                                val named = format.label
                                    ?: subtitleLanguageName(format.language)?.takeIf { it != "und" }
                                val label = named ?: "Subtitle ${++unnamed}"
                                DropdownMenuItem(
                                    text = { Text((if (group.isSelected) "\u2713 " else "") + label) },
                                    onClick = {
                                        ccMenu = false
                                        controller?.let { c ->
                                            c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
                                                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
                                                .build()
                                        }
                                    },
                                )
                            }
                        }
                    }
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
                update = { it.player = controller },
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
            notice?.let { text ->
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        if (audioNotice != null) {
                            TextButton(onClick = {
                                scope.launch { launchOpenWith(context, storageId, path) }
                            }) { Text("Open with") }
                        }
                    }
                }
            }
        }
    }
}
