@file:OptIn(ExperimentalMaterial3Api::class)
@file:androidx.annotation.OptIn(UnstableApi::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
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
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import android.app.PictureInPictureParams
import android.util.Rational
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.ui.platform.LocalConfiguration
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.MediaInfo
import com.nikosm.filemanager.data.PlaybackPositions
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.playback.AudioRenderersFactory
import com.nikosm.filemanager.playback.PREFERRED_SUBTITLE_LANGUAGES
import com.nikosm.filemanager.playback.FsUriDataSourceFactory
import com.nikosm.filemanager.playback.PlaybackService
import com.nikosm.filemanager.playback.externalSubtitles
import com.nikosm.filemanager.playback.fsMediaUri
import com.nikosm.filemanager.playback.subtitleLanguageName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The media screen. Audio plays in [PlaybackService] (a MediaSessionService) so it keeps going in
 * the background with the media notification and this screen holds a [MediaController]. Video plays
 * on a local [ExoPlayer]: a MediaSession does not carry subtitle cues to a MediaController, and a
 * video must not keep playing off-screen anyway. The media item's URI is `sbfs://…`, resolved by
 * FsUriDataSource back to the storage + FsPath, so SMB/SFTP streams play with no local copy.
 *
 * Subtitles: embedded tracks (MKV/MP4) are picked up from the file, external `Name.srt` /
 * `Name.en.srt` / `Name.pt-BR.srt` / `.vtt` siblings are discovered next to the video. Preferred
 * languages are en → el → es → pt → pt-BR; the CC button lets you choose any track or turn them off.
 * Leaving a video stops playback; a saved position resumes with a "Resumed at …" notice.
 *
 * Video is full screen (no Scaffold top bar, system bars hidden while here) and draws its own
 * controls: single tap toggles them (title/back/CC on top, seek bar + play/pause + fit/fill below),
 * double tap pauses/resumes, a vertical swipe on the left half changes the window brightness, on
 * the right half the media volume, over the whole screen. Audio focus is requested
 * (handleAudioFocus), so a phone call or another player pauses us and we resume after a transient
 * loss. Audio keeps the native PlayerView controller and the normal Scaffold top bar.
 */
@Composable
fun PlayerScreen(storageId: String, path: FsPath, onBack: () -> Unit, forceVideo: Boolean = false) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val store = remember { AppStore(context) }
    // A video with no (or an unknown) extension is recognised by its bytes and flagged by the route.
    val video = forceVideo || isVideo(path.name)
    var controller by remember { mutableStateOf<Player?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var audioNotice by remember { mutableStateOf<String?>(null) }
    var resumedNotice by remember { mutableStateOf<String?>(null) }
    var textTracks by remember { mutableStateOf<List<Tracks.Group>>(emptyList()) }
    var playing by remember { mutableStateOf(false) }
    var positionMs by remember { mutableStateOf(0L) }
    var durationMs by remember { mutableStateOf(0L) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubMs by remember { mutableStateOf(0L) }
    var controlsVisible by remember { mutableStateOf(video) }
    var gestureLabel by remember { mutableStateOf<String?>(null) }
    var fillScreen by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var infoRows by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var infoError by remember { mutableStateOf<String?>(null) }

    val externalSubs by produceState<List<MediaItem.SubtitleConfiguration>?>(initialValue = null, storageId, path) {
        value = externalSubtitles(context, storageId, path)
    }

    LaunchedEffect(resumedNotice) {
        if (resumedNotice != null) {
            delay(4000)
            resumedNotice = null
        }
    }

    LaunchedEffect(gestureLabel) {
        if (gestureLabel != null) {
            delay(900)
            gestureLabel = null
        }
    }

    LaunchedEffect(controlsVisible, playing, scrubbing) {
        if (controlsVisible && playing && !scrubbing) {
            delay(4000)
            controlsVisible = false
        }
    }

    LaunchedEffect(controller, controlsVisible, scrubbing) {
        if (!controlsVisible) return@LaunchedEffect
        val c = controller ?: return@LaunchedEffect
        while (true) {
            if (!scrubbing) positionMs = c.currentPosition.coerceAtLeast(0)
            val d = c.duration
            if (d > 0) durationMs = d
            delay(250)
        }
    }

    // Sensor rotation for video only, and only for this activity — the system auto-rotate setting
    // is never touched. The manifest's configChanges keeps the player alive through the rotation.
    val activity = remember(context) { context.findActivity() }
    // Picture-in-Picture: a playing video keeps going in a small window when the user leaves the
    // app. LocalConfiguration makes this recompose when the activity enters/leaves PiP.
    val configuration = LocalConfiguration.current
    val inPip = remember(configuration, activity) { activity?.isInPictureInPictureMode == true }

    fun videoAspect(): Rational {
        val vs = (controller as? ExoPlayer)?.videoSize
        val w = vs?.width ?: 0
        val h = vs?.height ?: 0
        if (w <= 0 || h <= 0) return Rational(16, 9)
        val r = (w.toFloat() / h).coerceIn(0.42f, 2.39f)
        return Rational((r * 1000).roundToInt(), 1000)
    }

    fun enterPip() {
        val act = activity ?: return
        if (act.isInPictureInPictureMode) return
        runCatching {
            act.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(videoAspect()).build())
        }
    }

    DisposableEffect(video, playing, activity) {
        if (video && playing) {
            val action: () -> Boolean = {
                val act = activity
                if (act == null || act.isInPictureInPictureMode) {
                    false
                } else {
                    runCatching {
                        act.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(videoAspect()).build())
                    }.getOrDefault(false)
                }
            }
            VideoPip.enter = action
            onDispose { if (VideoPip.enter === action) VideoPip.enter = null }
        } else {
            onDispose { }
        }
    }
    val baseOrientation = remember(activity) {
        activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    DisposableEffect(activity, video) {
        if (activity != null && video) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
            onDispose { activity.requestedOrientation = baseOrientation }
        } else {
            onDispose { }
        }
    }

    // Full screen for video: no system bars, they come back transiently on an edge swipe and are
    // restored when the player screen is left.
    DisposableEffect(video, inPip) {
        val window = activity?.window
        if (video && window != null && !inPip) {
            val bars = WindowCompat.getInsetsController(window, view)
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
            onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) }
        } else {
            onDispose { }
        }
    }

    // The brightness gesture changes only this window; put it back when the player is left.
    DisposableEffect(Unit) {
        onDispose { context.clearWindowBrightness() }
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

    // Video/audio info: the tracks the player picked (codec, resolution, bitrates …) come from the
    // player on the main thread; the file size streams from the storage on IO.
    fun openInfo() {
        val c = controller
        val selection = MediaInfo.selection(
            c?.currentTracks,
            (c?.duration ?: 0L).takeIf { it > 0 } ?: durationMs,
        )
        infoRows = null
        infoError = null
        showInfo = true
        scope.launch {
            try {
                infoRows = withContext(Dispatchers.IO) {
                    val fs = FsFactory.resolve(context, store, storageId)
                    val size = try { fs?.stat(path)?.size ?: -1L } catch (e: Exception) { -1L }
                    MediaInfo.rows(selection, size)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                infoError = e.message ?: e::class.simpleName
            }
        }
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
                        Tr.t("This file's audio has no decoder on this device. Open it with VLC to hear it.")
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
                            resumedNotice = Tr.t("Resumed at ") + if (h > 0) {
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
                    playing = isPlaying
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
            if (video) {
                // A MediaController gets no cues from the MediaSession, so a video needs its own
                // local player for subtitles; a video also must not keep playing off-screen.
                val renderers = AudioRenderersFactory(context)
                    .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                // Audio focus: a phone call or another player takes focus → ExoPlayer pauses, and
                // after a transient loss (a call) it resumes on its own.
                val audioAttrs = AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build()
                val exo = ExoPlayer.Builder(context, renderers)
                    .setMediaSourceFactory(DefaultMediaSourceFactory(FsUriDataSourceFactory(context)))
                    .setAudioAttributes(audioAttrs, /* handleAudioFocus = */ true)
                    .setHandleAudioBecomingNoisy(true)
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
                        error = e.message ?: Tr.t("playback service unavailable")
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
            if (!video) {
                TopAppBar(
                    title = { Text(path.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                    },
                    actions = {
                        IconButton(onClick = { openInfo() }) { Icon(Icons.Filled.Info, Tr.t("Info")) }
                        SubtitleAction(textTracks, controller)
                        MoreMenu { close ->
                            ActionMenuItem(Tr.t("Share"), Icons.Filled.Share) {
                                close()
                                scope.launch { launchShare(context, storageId, listOf(path)) }
                            }
                        }
                    },
                )
            }
        },
    ) { padding ->
        Box(
            (if (video) Modifier.fillMaxSize() else Modifier.padding(padding).fillMaxSize())
                .background(Color.Black),
        ) {
            AndroidView(
                factory = {
                    PlayerView(it).apply {
                        // Video draws its own gesture-aware controls; audio keeps the native controller.
                        useController = !video
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        subtitleView?.setStyle(subtitleStyle())
                    }
                },
                update = {
                    it.player = controller
                    it.useController = !video
                    it.keepScreenOn = video && playing
                    it.resizeMode = if (fillScreen) {
                        AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    } else {
                        AspectRatioFrameLayout.RESIZE_MODE_FIT
                    }
                    it.subtitleView?.setStyle(subtitleStyle())
                },
                modifier = Modifier.fillMaxSize(),
            )
            if (video) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(controller, inPip) {
                            if (inPip) return@pointerInput
                            detectTapGestures(
                                onTap = { controlsVisible = !controlsVisible },
                                onDoubleTap = {
                                    controller?.let { c -> if (c.isPlaying) c.pause() else c.play() }
                                    controlsVisible = false
                                },
                            )
                        }
                        .pointerInput(controller, inPip) {
                            if (inPip) return@pointerInput
                            var brightness = false
                            var startFraction = 0f
                            var moved = 0f
                            detectVerticalDragGestures(
                                onDragStart = { start ->
                                    brightness = start.x < size.width / 2f
                                    startFraction = if (brightness) {
                                        context.currentBrightness()
                                    } else {
                                        context.currentVolumeFraction()
                                    }
                                    moved = 0f
                                },
                                onVerticalDrag = { change, dragAmount ->
                                    change.consume()
                                    moved += -dragAmount / size.height
                                    val f = (startFraction + moved).coerceIn(0f, 1f)
                                    if (brightness) {
                                        context.setWindowBrightness(f)
                                        gestureLabel = Tr.t("Brightness") + " ${(f * 100).roundToInt()}%"
                                    } else {
                                        val actual = context.setVolumeFraction(f)
                                        gestureLabel = Tr.t("Volume") + " ${(actual * 100).roundToInt()}%"
                                    }
                                },
                            )
                        },
                )
                gestureLabel?.let { label ->
                    Surface(
                        color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.92f),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.align(Alignment.Center),
                    ) {
                        Text(
                            label,
                            color = MaterialTheme.colorScheme.inverseOnSurface,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                        )
                    }
                }
                if (controlsVisible && !inPip) {
                    Row(
                        Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = Tr.t("Back"), tint = Color.White)
                        }
                        Text(
                            path.name,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                        )
                        IconButton(onClick = { openInfo() }) {
                            Icon(Icons.Filled.Info, contentDescription = Tr.t("Info"), tint = Color.White)
                        }
                        IconButton(onClick = { enterPip() }) {
                            Icon(Icons.Filled.PictureInPictureAlt, contentDescription = Tr.t("Picture-in-picture"), tint = Color.White)
                        }
                        SubtitleAction(textTracks, controller, tint = Color.White)
                    }
                    Column(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.6f))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val shown = if (scrubbing) scrubMs else positionMs
                            Text(timeLabel(shown), color = Color.White, style = MaterialTheme.typography.labelMedium)
                            Slider(
                                value = shown.coerceIn(0L, maxOf(durationMs, 1L)).toFloat(),
                                valueRange = 0f..maxOf(durationMs, 1L).toFloat(),
                                onValueChange = {
                                    scrubbing = true
                                    scrubMs = it.toLong()
                                },
                                onValueChangeFinished = {
                                    controller?.seekTo(scrubMs)
                                    positionMs = scrubMs
                                    scrubbing = false
                                },
                                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                            )
                            Text(timeLabel(durationMs), color = Color.White, style = MaterialTheme.typography.labelMedium)
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = {
                                controller?.let { c -> if (c.isPlaying) c.pause() else c.play() }
                            }) {
                                Icon(
                                    if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    contentDescription = if (playing) Tr.t("Pause") else Tr.t("Play"),
                                    tint = Color.White,
                                )
                            }
                            IconButton(onClick = { fillScreen = !fillScreen }) {
                                Icon(
                                    Icons.Filled.FitScreen,
                                    contentDescription = if (fillScreen) Tr.t("Fit to screen") else Tr.t("Fill screen"),
                                    tint = if (fillScreen) MaterialTheme.colorScheme.primary else Color.White,
                                )
                            }
                        }
                    }
                }
            }
            error?.let {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                ) {
                    Text(it, color = Color.White, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    OpenWithFallbackButton(storageId = storageId, path = path, dark = true, onFailed = { error = it })
                }
            }
            if (!inPip) notice?.let { text ->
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
                            OpenWithFallbackButton(storageId, path, label = Tr.t("Open with"), textButton = true)
                        }
                    }
                }
            }
        }
    }

    if (showInfo) {
        MediaInfoDialog(
            title = if (video) Tr.t("Video info") else Tr.t("Audio info"),
            rows = infoRows,
            error = infoError,
            onDismiss = { showInfo = false },
        )
    }
}

/** Label/value rows dialog like Picture info; [rows] is null while loading. */
@Composable
private fun MediaInfoDialog(
    title: String,
    rows: List<Pair<String, String>>?,
    error: String?,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val small = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 15.sp)
                when {
                    error != null -> Text(
                        Tr.t("Could not read the media info:") + " " + error,
                        style = small,
                        color = MaterialTheme.colorScheme.error,
                    )
                    rows == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(Tr.t("Reading…"), style = small)
                    }
                    rows.isEmpty() -> Text(Tr.t("No information found for this file."), style = small)
                    else -> rows.forEach { (label, value) ->
                        Row(Modifier.padding(vertical = 2.dp)) {
                            Text(
                                label,
                                style = small,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(104.dp),
                            )
                            Text(value, style = small)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(Tr.t("Close")) } },
    )
}

/** CC button + track menu, shared by the audio top bar and the video controls overlay. */
/**
 * Subtitle look: white medium-weight text with a dark outline (the semi-bold edge) and nothing
 * behind it — the media3 default draws a solid black box behind every cue.
 */
private fun subtitleStyle(): CaptionStyleCompat = CaptionStyleCompat(
    android.graphics.Color.WHITE,                    // foreground
    android.graphics.Color.TRANSPARENT,              // no box behind the glyphs
    android.graphics.Color.TRANSPARENT,              // no full-width window
    CaptionStyleCompat.EDGE_TYPE_OUTLINE,            // outline around the letters
    android.graphics.Color.argb(200, 0, 0, 0),       // semi-opaque dark edge
    android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL),
)

@Composable
private fun SubtitleAction(
    textTracks: List<Tracks.Group>,
    controller: Player?,
    tint: Color = LocalContentColor.current,
) {
    if (textTracks.isEmpty()) return
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }) {
            Icon(Icons.Filled.Subtitles, contentDescription = Tr.t("Subtitles"), tint = tint)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(Tr.t("Off")) },
                onClick = {
                    menu = false
                    controller?.let { c ->
                        // Clearing overrides alone is not enough: the preferred-language
                        // auto-selection would pick the same track straight back.
                        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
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
                        menu = false
                        controller?.let { c ->
                            c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
                                .build()
                        }
                    },
                )
            }
        }
    }
}

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** The window's own brightness if the gesture already set it, else the system slider value. */
private fun Context.currentBrightness(): Float {
    val windowValue = findActivity()?.window?.attributes?.screenBrightness ?: -1f
    if (windowValue >= 0f) return windowValue
    val system = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
    return (system / 255f).coerceIn(0f, 1f)
}

private fun Context.setWindowBrightness(value: Float) {
    val activity = findActivity() ?: return
    val lp = activity.window.attributes
    lp.screenBrightness = value.coerceIn(0.01f, 1f)
    activity.window.attributes = lp
}

private fun Context.clearWindowBrightness() {
    val activity = findActivity() ?: return
    val lp = activity.window.attributes
    lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    activity.window.attributes = lp
}

private fun Context.currentVolumeFraction(): Float {
    val am = getSystemService(AudioManager::class.java) ?: return 0f
    val min = am.getStreamMinVolume(AudioManager.STREAM_MUSIC)
    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    if (max <= min) return 0f
    return ((am.getStreamVolume(AudioManager.STREAM_MUSIC) - min).toFloat() / (max - min)).coerceIn(0f, 1f)
}

/** Sets the media volume from a 0..1 fraction and returns the level the phone actually took. */
private fun Context.setVolumeFraction(fraction: Float): Float {
    val am = getSystemService(AudioManager::class.java) ?: return fraction
    val min = am.getStreamMinVolume(AudioManager.STREAM_MUSIC)
    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    if (max <= min) return 0f
    val index = (min + fraction.coerceIn(0f, 1f) * (max - min)).roundToInt().coerceIn(min, max)
    if (am.getStreamVolume(AudioManager.STREAM_MUSIC) != index) {
        am.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
    }
    // Volume moves in discrete steps (15 here): report the real index, not the drag fraction,
    // so the chip never claims a change the phone did not make.
    return (am.getStreamVolume(AudioManager.STREAM_MUSIC) - min).toFloat() / (max - min)
}

private fun timeLabel(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}
