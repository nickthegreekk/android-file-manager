@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * PDF viewer on the platform [PdfRenderer] (no AGPL library). PdfRenderer needs a seekable file
 * descriptor, which an SMB/SFTP stream is not — so the document is copied to the app cache once,
 * rendered page by page, and the cache copy is deleted when the screen goes away.
 */
@Composable
fun PdfViewerScreen(storageId: String, path: FsPath, onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val fs = remember(storageId) { FsFactory.resolve(context, store, storageId) }

    var tempFile by remember { mutableStateOf<File?>(null) }
    var renderer by remember { mutableStateOf<PdfRenderer?>(null) }
    var pageCount by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(fs, path) {
        if (fs == null) {
            error = "Storage not available"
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
            error = e.message ?: "cannot read the PDF"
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
                // PdfPage renders under synchronized(renderer); closing must take the same lock or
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(path.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            val current = renderer
            when {
                loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                error != null -> Text(
                    error ?: "",
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    textAlign = TextAlign.Center,
                )
                current == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                pageCount == 0 -> Text("Empty PDF", modifier = Modifier.align(Alignment.Center))
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(pageCount) { index -> PdfPage(current, index, widthPx) }
                }
            }
        }
    }
}

@Composable
private fun PdfPage(renderer: PdfRenderer, index: Int, widthPx: Int) {
    val bitmap by produceState<Bitmap?>(initialValue = null, renderer, index, widthPx) {
        value = withContext(Dispatchers.IO) {
            try {
                synchronized(renderer) {
                    val page = renderer.openPage(index)
                    try {
                        val heightPx = (widthPx.toFloat() * page.height / page.width).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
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
    val page = bitmap
    if (page != null) {
        Image(
            bitmap = page.asImageBitmap(),
            contentDescription = "Page ${index + 1}",
            contentScale = ContentScale.FillWidth,
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        )
    } else {
        Box(Modifier.fillMaxWidth().height(420.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
    }
}
