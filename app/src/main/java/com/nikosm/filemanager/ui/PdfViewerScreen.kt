@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Print
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * PDF viewer on the platform [PdfRenderer] (no AGPL library). PdfRenderer needs a seekable file
 * descriptor, which an SMB/SFTP stream is not — so the document is copied to the app cache once,
 * rendered page by page, and the cache copy is deleted when the screen goes away.
 *
 * One page at a time in a [HorizontalPager]: pinch (or double-tap) zooms into the page and panning
 * moves around while zoomed; swiping changes page while at fit. Pages render at up to 1400 px wide
 * so zooming in stays sharp. The top bar has a Print action.
 */
@Composable
fun PdfViewerScreen(storageId: String, path: FsPath, onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val fs = remember(storageId) { FsFactory.resolve(context, store, storageId) }
    val scope = rememberCoroutineScope()

    var tempFile by remember { mutableStateOf<File?>(null) }
    var renderer by remember { mutableStateOf<PdfRenderer?>(null) }
    var pageCount by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(fs, path) {
        if (fs == null) {
            error = Tr.t("Storage not available")
            loading = false
            return@LaunchedEffect
        }
        try {
            tempFile = withContext(Dispatchers.IO) {
                val out = File.createTempFile("view-", ".pdf", context.cacheDir)
                try {
                    fs.openRead(path).use { input -> out.outputStream().use { input.copyTo(it) } }
                    out
                } catch (e: Exception) {
                    // Cancelled or failed mid-copy: do not orphan the temp file in cacheDir.
                    runCatching { out.delete() }
                    throw e
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: Tr.t("cannot read the PDF")
        } finally {
            loading = false
        }
    }

    DisposableEffect(tempFile) {
        val file = tempFile
        if (file == null) {
            onDispose { }
        } else {
            var pfd: ParcelFileDescriptor? = null
            var r: PdfRenderer? = null
            try {
                pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                r = PdfRenderer(pfd)
                renderer = r
                pageCount = r.pageCount
            } catch (e: Exception) {
                error = "Not a readable PDF: ${e.message}"
                runCatching { r?.close() }
                runCatching { pfd?.close() }
            }
            onDispose {
                // Pages render under synchronized(renderer); closing must take the same lock or
                // the native renderer is closed under a running render.
                if (r != null) synchronized(r) { runCatching { r.close() } } else runCatching { r?.close() }
                runCatching { pfd?.close() }
                renderer = null
                file.delete()
            }
        }
    }

    val density = LocalDensity.current
    val widthPx = with(density) { LocalConfiguration.current.screenWidthDp.dp.roundToPx() }
    // Higher than the screen so that zooming in reveals more detail instead of blur.
    val renderWidth = remember(widthPx) { min(max(widthPx * 2, 1200), 1400) }
    val pagerState = rememberPagerState(pageCount = { pageCount })
    var zoomed by remember { mutableStateOf(false) }
    LaunchedEffect(pagerState.currentPage) { zoomed = false }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(path.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (pageCount > 0) {
                            Text(
                                "${pagerState.currentPage + 1} / $pageCount",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) } },
                actions = {
                    MoreMenu { close ->
                        ActionMenuItem(Tr.t("Print"), Icons.Filled.Print) {
                            close()
                            scope.launch {
                                launchPrint(context, storageId, path).onFailure { e ->
                                    Toast.makeText(context, "Print failed: ${e.message ?: e::class.simpleName}", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        val current = renderer
        Box(Modifier.padding(padding).fillMaxSize().background(Color.Black)) {
            when {
                loading -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
                error != null -> Text(
                    error ?: "",
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    textAlign = TextAlign.Center,
                )
                current == null -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
                pageCount == 0 -> Text(Tr.t("Empty PDF"), color = Color.White, modifier = Modifier.align(Alignment.Center))
                else -> HorizontalPager(
                    state = pagerState,
                    userScrollEnabled = !zoomed,
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    ZoomablePdfPage(
                        renderer = current,
                        index = page,
                        renderWidth = renderWidth,
                        isCurrent = page == pagerState.currentPage,
                        onZoomedChange = { z -> if (page == pagerState.currentPage) zoomed = z },
                    )
                }
            }
        }
    }
}

/**
 * One rendered page: pinch to zoom (double tap toggles 2.5×), pan while zoomed, swipe at fit is
 * left to the pager. The same gesture model as the photo viewer.
 */
@Composable
private fun ZoomablePdfPage(
    renderer: PdfRenderer,
    index: Int,
    renderWidth: Int,
    isCurrent: Boolean,
    onZoomedChange: (Boolean) -> Unit,
) {
    var bitmap by remember(index, renderWidth) { mutableStateOf<Bitmap?>(null) }
    var scale by remember(index) { mutableFloatStateOf(1f) }
    var offset by remember(index) { mutableStateOf(Offset.Zero) }
    var viewSize by remember(index) { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(renderer, index, renderWidth) {
        bitmap = withContext(Dispatchers.IO) {
            try {
                synchronized(renderer) {
                    val page = renderer.openPage(index)
                    try {
                        val heightPx = (renderWidth.toFloat() * page.height / page.width).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(renderWidth, heightPx, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    } finally {
                        page.close()
                    }
                }
            } catch (e: Exception) {
                null
            }
        }
    }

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
            .pointerInput(index) {
                detectTapGestures(onDoubleTap = { pos ->
                    if (scale > 1.001f || offset != Offset.Zero) {
                        scale = 1f
                        offset = Offset.Zero
                    } else {
                        val target = 2.5f
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val ratio = target / scale
                        val next = offset * ratio + (pos - center) * (1f - ratio)
                        scale = target
                        offset = clampOffset(target, next)
                    }
                })
            }
            .pointerInput(index) {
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
                    // 1 bitmap px = 1 screen px at 1/fit; allow going a bit past that.
                    val maxScale = max(4f, 2f / fit)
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
                                val new = (old * zoom).coerceIn(1f, maxScale)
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
        val page = bitmap
        if (page != null) {
            Image(
                bitmap = page.asImageBitmap(),
                contentDescription = "Page ${index + 1}",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
            )
        } else {
            CircularProgressIndicator(color = Color.White)
        }
    }
}
