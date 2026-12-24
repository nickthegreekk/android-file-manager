@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

import android.media.MediaScannerConnection
import com.nikosm.filemanager.i18n.Tr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.PhotoExif
import com.nikosm.filemanager.data.Prefs
import com.nikosm.filemanager.data.Trash
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** Flat slideshow interval: no settings, every photo stays this long. */
private const val SLIDESHOW_INTERVAL_MS = 3_000L

/** One photo the viewer can page to; pages may come from different folders than the tapped one. */
data class PhotoRef(val storageId: String, val path: FsPath)

/**
 * The Photos screen's displayed list (sorted and album-filtered), in display order. The viewer
 * pages through it when it was opened from Photos, so swiping follows the gallery across folders.
 */
object PhotoGallery {
    @Volatile
    var items: List<PhotoRef> = emptyList()
}

/**
 * Photo viewer over any [Fs]. Opened from the Photos screen ([fromGallery]) it pages through that
 * list (across folders, in the order Photos shows them); opened from a browser it pages through
 * the images of the same folder, sorted by name. Swiping left goes to the previous photo and right
 * to the next one. Pinch zooms out below fit and in past the image's real pixel size; a zoomed
 * photo can be panned. Large images are downsampled to 2048 px.
 */
@Composable
fun ImageViewerScreen(storageId: String, path: FsPath, onBack: () -> Unit, fromGallery: Boolean = false) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val fs = remember(storageId) { FsFactory.resolve(context, store, storageId) }
    val startRef = remember(storageId, path) { PhotoRef(storageId, path) }
    // Snapshot of the gallery list at open time; it is the page set when it holds this photo.
    val galleryPages = remember {
        val listed = PhotoGallery.items
        if (fromGallery && listed.any { it == startRef }) listed else emptyList()
    }
    var siblings by remember(storageId, path) { mutableStateOf<List<PhotoRef>?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(fs, path, galleryPages) {
        if (galleryPages.isNotEmpty()) return@LaunchedEffect
        if (fs == null) {
            siblings = listOf(startRef)
            return@LaunchedEffect
        }
        siblings = withContext(Dispatchers.IO) {
            val parent = path.parent
            val found = try {
                if (parent == null) emptyList() else fs.list(parent)
                    .filter { !it.isDirectory && isImage(it.path.name) }
                    .map { PhotoRef(storageId, it.path) }
            } catch (e: Exception) {
                emptyList()
            }
            val all = if (found.any { it.path == path }) found else found + startRef
            all.sortedBy { it.path.name.lowercase() }
        }
    }

    val pages = if (galleryPages.isNotEmpty()) galleryPages else siblings
    if (pages == null) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Color.White)
        }
        return
    }
    // Pages count from the end, so a swipe left (towards the next page) shows the previous photo.
    val ordered = remember(pages) { pages.reversed().toMutableStateList() }
    val pagerState = rememberPagerState(initialPage = ordered.indexOf(startRef).coerceAtLeast(0)) { ordered.size }
    var zoomed by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var slideshow by remember { mutableStateOf(false) }
    val current = ordered.getOrNull(pagerState.currentPage) ?: startRef

    LaunchedEffect(pagerState.currentPage) { zoomed = false }

    // Slideshow: every 3 s the next photo in the swiping-right direction (back through the
    // reversed pager), wrapping at the end. Any manual swipe or delete restarts the 3 s timer
    // because the effect is keyed on the page. Stopped from the menu or when leaving the viewer.
    // scrollToPage, not animateScrollToPage: changing currentPage restarts this effect at once,
    // which cancelled a running slide half way and left the pager showing part of two photos.
    LaunchedEffect(slideshow, pagerState.currentPage, ordered.size) {
        if (!slideshow || ordered.size < 2) return@LaunchedEffect
        delay(SLIDESHOW_INTERVAL_MS)
        val next = if (pagerState.currentPage == 0) ordered.lastIndex else pagerState.currentPage - 1
        pagerState.scrollToPage(next)
    }
    val view = LocalView.current
    DisposableEffect(slideshow) {
        view.keepScreenOn = slideshow
        onDispose { view.keepScreenOn = false }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(current.path.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) } },
                actions = {
                    // (i) picture info, then a menu with Share / Print / Delete.
                    IconButton(onClick = { showInfo = true }) { Icon(Icons.Filled.Info, Tr.t("Info")) }
                    MoreMenu { close ->
                        if (ordered.size > 1 || slideshow) {
                            ActionMenuItem(if (slideshow) Tr.t("Stop slideshow") else Tr.t("Slideshow"), Icons.Filled.Slideshow) {
                                close()
                                slideshow = !slideshow
                            }
                        }
                        ActionMenuItem(Tr.t("Share"), Icons.Filled.Share) {
                            close()
                            scope.launch {
                                launchShare(context, current.storageId, listOf(current.path)).onFailure { e ->
                                    Toast.makeText(context, "Share failed: ${e.message ?: e::class.simpleName}", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                        ActionMenuItem(Tr.t("Print"), Icons.Filled.Print) {
                            close()
                            scope.launch {
                                launchPrint(context, current.storageId, current.path).onFailure { e ->
                                    Toast.makeText(context, "Print failed: ${e.message ?: e::class.simpleName}", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                        ActionMenuItem(Tr.t("Delete"), Icons.Filled.Delete) {
                            close()
                            confirmDelete = true
                        }
                    }
                },
            )
        },
    ) { padding ->
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = !zoomed,
            modifier = Modifier.padding(padding).fillMaxSize().background(Color.Black),
        ) { page ->
            val ref = ordered[page]
            val pageFs = remember(ref.storageId) { FsFactory.resolve(context, store, ref.storageId) }
            if (pageFs == null) {
                Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                    Text(Tr.t("Storage not available"), color = Color.White)
                }
            } else {
                ZoomableImage(
                    fs = pageFs,
                    path = ref.path,
                    storageId = ref.storageId,
                    isCurrent = page == pagerState.currentPage,
                    onZoomedChange = { z -> if (page == pagerState.currentPage) zoomed = z },
                )
            }
        }
    }

    if (confirmDelete) {
        val target = current
        val toTrash = isLocalStorageId(target.storageId) && Prefs.useTrash.value
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${target.path.name}?") },
            text = {
                Text(
                    if (toTrash) Tr.t("Move it to the Trash? You can restore it from Home.")
                    else Tr.t("Delete it permanently? This cannot be undone."),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !deleting,
                    onClick = {
                        deleting = true
                        scope.launch {
                            val res = runCatching {
                                if (toTrash) {
                                    Trash.move(context, target.storageId, storageLabel(context, target.storageId), listOf(target.path))
                                        .getOrThrow()
                                } else {
                                    withContext(Dispatchers.IO) {
                                        val f = FsFactory.openPrivate(context, store, target.storageId)
                                            ?: error(Tr.t("Storage not available"))
                                        try {
                                            f.delete(target.path)
                                        } finally {
                                            FsFactory.close(f)
                                        }
                                    }
                                }
                            }
                            deleting = false
                            confirmDelete = false
                            res.onSuccess {
                                // A deleted local photo must leave the MediaStore (Photos/Videos screens).
                                FsFactory.localRootFor(context, target.storageId)?.let { root ->
                                    val gone = java.io.File(root, target.path.segments.joinToString("/")).absolutePath
                                    MediaScannerConnection.scanFile(context, arrayOf(gone), null, null)
                                }
                                ordered.remove(target)
                                if (ordered.isEmpty()) {
                                    onBack()
                                } else if (pagerState.currentPage > ordered.lastIndex) {
                                    pagerState.scrollToPage(ordered.lastIndex)
                                }
                            }.onFailure { e ->
                                if (e is CancellationException) throw e
                                Toast.makeText(context, "Delete failed: ${e.message ?: e::class.simpleName}", Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                ) { Text(if (toTrash) Tr.t("Move to Trash") else Tr.t("Delete")) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(Tr.t("Cancel")) } },
        )
    }

    if (showInfo) {
        val ref = current
        val infoFs = remember(ref.storageId) { FsFactory.resolve(context, store, ref.storageId) }
        var rows by remember(ref) { mutableStateOf<List<Pair<String, String>>?>(null) }
        var infoError by remember(ref) { mutableStateOf<String?>(null) }
        LaunchedEffect(ref) {
            val f = infoFs
            if (f == null) {
                infoError = Tr.t("Storage not available")
                return@LaunchedEffect
            }
            try {
                rows = withContext(Dispatchers.IO) { PhotoExif.read(f, ref.path) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                infoError = e.message ?: e::class.simpleName
            }
        }
        AlertDialog(
            onDismissRequest = { showInfo = false },
            title = { Text(Tr.t("Picture info")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val small = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 15.sp)
                    val err = infoError
                    val list = rows
                    when {
                        err != null -> Text("Could not read the picture info: $err", style = small, color = MaterialTheme.colorScheme.error)
                        list == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(Tr.t("Reading…"), style = small)
                        }
                        list.isEmpty() -> Text(Tr.t("No information found for this picture."), style = small)
                        else -> list.forEach { (label, value) ->
                            Row(Modifier.padding(vertical = 2.dp)) {
                                Text(
                                    label,
                                    style = small,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.width(88.dp),
                                )
                                Text(value, style = small)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showInfo = false }) { Text(Tr.t("Close")) } },
        )
    }
}

@Composable
private fun ZoomableImage(
    fs: Fs,
    path: FsPath,
    storageId: String,
    isCurrent: Boolean,
    onZoomedChange: (Boolean) -> Unit,
) {
    var bitmap by remember(storageId, path) { mutableStateOf<Bitmap?>(null) }
    var error by remember(storageId, path) { mutableStateOf<String?>(null) }
    var loading by remember(storageId, path) { mutableStateOf(true) }
    var scale by remember(storageId, path) { mutableFloatStateOf(1f) }
    var offset by remember(storageId, path) { mutableStateOf(Offset.Zero) }
    var viewSize by remember(storageId, path) { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(fs, storageId, path) {
        loading = true
        error = null
        try {
            val decoded = withContext(Dispatchers.IO) { decodeSampled(fs, path) }
            if (decoded == null) error = Tr.t("Could not decode this image") else bitmap = decoded
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: Tr.t("could not read image")
        } finally {
            loading = false
        }
    }

    // A page that is no longer current goes back to fit, so returning to it starts fresh.
    LaunchedEffect(isCurrent) {
        if (!isCurrent) {
            scale = 1f
            offset = Offset.Zero
        }
    }

    LaunchedEffect(scale, offset) {
        onZoomedChange(scale > 1.001f || offset != Offset.Zero)
    }

    fun clampOffset(value: Float, off: Offset): Offset {
        val bmp = bitmap ?: return off
        val w = viewSize.width
        val h = viewSize.height
        if (w == 0 || h == 0) return off
        val fit = min(w.toFloat() / bmp.width, h.toFloat() / bmp.height)
        val shownW = bmp.width * fit * value
        val shownH = bmp.height * fit * value
        val maxX = ((shownW - w) / 2f).coerceAtLeast(0f)
        val maxY = ((shownH - h) / 2f).coerceAtLeast(0f)
        return Offset(off.x.coerceIn(-maxX, maxX), off.y.coerceIn(-maxY, maxY))
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { viewSize = it }
            .pointerInput(path) {
                detectTapGestures(onDoubleTap = { pos ->
                    if (scale > 1.001f || offset != Offset.Zero) {
                        scale = 1f
                        offset = Offset.Zero
                    } else {
                        val capped = bitmap
                        val fit = if (capped != null && size.width > 0 && size.height > 0) {
                            min(size.width.toFloat() / capped.width, size.height.toFloat() / capped.height)
                        } else {
                            1f
                        }
                        val target = maxOf(2.5f, 1f / fit)
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val ratio = target / scale
                        val next = offset * ratio + (pos - center) * (1f - ratio)
                        scale = target
                        offset = clampOffset(target, next)
                    }
                })
            }
            .pointerInput(path) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    val capped = bitmap
                    val vw = viewSize.width.toFloat()
                    val vh = viewSize.height.toFloat()
                    val fit = if (capped != null && vw > 0 && vh > 0) {
                        min(vw / capped.width, vh / capped.height)
                    } else {
                        1f
                    }
                    // 1 bitmap px = 1 screen px happens at 1/fit; allow going well past that.
                    val maxScale = max(8f, 2f / fit)
                    var transforming = scale > 1.001f || offset != Offset.Zero
                    var event: PointerEvent
                    do {
                        event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } >= 2) transforming = true
                        if (transforming) {
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = false)
                            if (zoom != 1f || pan != Offset.Zero) {
                                val old = scale
                                val new = (old * zoom).coerceIn(0.5f, maxScale)
                                val center = Offset(size.width / 2f, size.height / 2f)
                                val ratio = new / old
                                val next = offset * ratio + (centroid - center) * (1f - ratio) + pan
                                scale = new
                                offset = clampOffset(new, next)
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        when {
            loading -> LoadingState(color = Color.White)
            bitmap != null -> Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = path.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
            )
            else -> ErrorState(
                message = error ?: Tr.t("Could not open image"),
                color = Color.White,
                titleColor = Color.White,
                actions = { OpenWithFallbackButton(storageId = storageId, path = path, dark = true) },
            )
        }
    }
}

internal suspend fun decodeSampled(fs: Fs, path: FsPath): Bitmap? {
    // Small/medium images are read once and decoded from memory (bounds + decode + EXIF from the
    // same bytes); large ones keep the three streamed passes so the whole file is never in RAM.
    val size = runCatching { fs.stat(path).size }.getOrDefault(-1L)
    if (size in 1..16L * 1024 * 1024) {
        val bytes = fs.openRead(path).use { it.readBytes() }
        if (bytes.isNotEmpty()) return decodeSampledBytes(bytes)
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    fs.openRead(path).use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > 2048 || bounds.outHeight / sample > 2048) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    val decoded = fs.openRead(path).use { BitmapFactory.decodeStream(it, null, options) } ?: return null
    // Camera photos are often stored landscape with an EXIF rotation; BitmapFactory ignores it.
    val orientation = try {
        fs.openRead(path).use { stream ->
            ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }
    } catch (e: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }
    return applyExifOrientation(decoded, orientation)
}

private fun decodeSampledBytes(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > 2048 || bounds.outHeight / sample > 2048) sample *= 2
    val decoded = BitmapFactory.decodeByteArray(
        bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample },
    ) ?: return null
    val orientation = try {
        ExifInterface(java.io.ByteArrayInputStream(bytes))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (e: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }
    return applyExifOrientation(decoded, orientation)
}

fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.setRotate(90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.setRotate(-90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
        else -> return bitmap
    }
    return try {
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    } catch (e: Exception) {
        bitmap
    }
}
