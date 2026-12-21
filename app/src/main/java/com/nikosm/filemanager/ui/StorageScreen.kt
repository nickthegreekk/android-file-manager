@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.StorageAnalysis
import com.nikosm.filemanager.data.StorageAnalyzer
import com.nikosm.filemanager.data.StorageCategory
import com.nikosm.filemanager.data.StorageFile
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

private val AppsSystemColor = Color(0xFF90A4AE)

private fun categoryColor(c: StorageCategory): Color = when (c) {
    StorageCategory.VIDEOS -> Color(0xFFE53935)
    StorageCategory.PHOTOS -> Color(0xFFFB8C00)
    StorageCategory.MUSIC -> Color(0xFF8E24AA)
    StorageCategory.DOCUMENTS -> Color(0xFF1E88E5)
    StorageCategory.ARCHIVES -> Color(0xFF00897B)
    StorageCategory.APKS -> Color(0xFF43A047)
    StorageCategory.OTHER -> Color(0xFF757575)
}

private data class StorageSlice(val label: String, val bytes: Long, val color: Color, val category: StorageCategory?)

/** What the donut is cut into: the file categories plus whatever the files do not account for. */
private fun sliceList(a: StorageAnalysis): List<StorageSlice> {
    val out = a.categories.map { StorageSlice(it.category.label, it.bytes, categoryColor(it.category), it.category) }.toMutableList()
    val rest = a.usedBytes - a.categories.sumOf { it.bytes }
    if (rest > 0) out += StorageSlice(Tr.t("Apps & system"), rest, AppsSystemColor, null)
    return out
}

/**
 * Storage analysis, opened from the Storage card on Home: a donut of what uses the shared storage,
 * a category list, the biggest files of each category, and the files over 10 MB. Every category
 * and the "More" button open the full list, biggest file first.
 */
@Composable
fun StorageScreen(
    onBack: () -> Unit,
    onOpenCategory: (StorageCategory) -> Unit,
    onOpenLarge: () -> Unit,
    onOpenSystem: () -> Unit,
) {
    val context = LocalContext.current
    var analysis by remember { mutableStateOf<StorageAnalysis?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload) {
        try {
            analysis = withContext(Dispatchers.IO) { StorageAnalyzer.analyze(context) }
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
                title = { Text(Tr.t("Storage analysis")) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                },
            )
        },
    ) { padding ->
        val a = analysis
        when {
            error != null -> ErrorState(
                title = Tr.t("Could not load"),
                message = error,
                modifier = Modifier.padding(padding).fillMaxSize(),
                onRetry = {
                    error = null
                    analysis = null
                    reload++
                },
            )
            a == null -> LoadingState(Modifier.padding(padding))
            else -> {
            LazyColumn(
                Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(bottom = 32.dp),
            ) {
                item { StorageOverviewCard(a) }
                if (a.systemTotalBytes > 0) {
                    item {
                        Card(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                                .clickable { onOpenSystem() },
                        ) {
                            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.SdStorage, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                                Spacer(Modifier.width(16.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(Tr.t("System storage"), style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "${formatBytes(a.systemUsedBytes)} " + "of " + formatBytes(a.systemTotalBytes) + " · " + Tr.t("read-only"),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                item { SectionTitle(Tr.t("Storage")) }
                item {
                    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                        Column {
                            sliceList(a).forEachIndexed { i, slice ->
                                if (i > 0) HorizontalDivider(Modifier.padding(start = 16.dp, end = 16.dp))
                                StorageSliceRow(slice) { slice.category?.let(onOpenCategory) }
                            }
                        }
                    }
                }
                a.categories.forEach { usage ->
                    val top = a.topByCategory[usage.category].orEmpty()
                    if (top.isNotEmpty()) {
                        item(key = "h_${usage.category.name}") {
                            SectionTitle(usage.category.label + " · " + formatBytes(usage.bytes))
                        }
                        item(key = "c_${usage.category.name}") {
                            TopFilesCard(top) { onOpenCategory(usage.category) }
                        }
                    }
                }
                if (a.largeCount > 0 && a.largeTop.isNotEmpty()) {
                    item {
                        SectionTitle(Tr.t("Large files") + " · " + formatBytes(a.largeBytes))
                    }
                    item {
                        TopFilesCard(a.largeTop, subtitle = Tr.t("Files larger than 10 MB")) { onOpenLarge() }
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun StorageOverviewCard(a: StorageAnalysis) {
    val slices = sliceList(a)
    val total = a.totalBytes.coerceAtLeast(1)
    val percent = (a.usedBytes.coerceAtLeast(0) * 100 / total).toInt()
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(128.dp), contentAlignment = Alignment.Center) {
                val track = MaterialTheme.colorScheme.surfaceVariant
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = 18.dp.toPx()
                    val inset = stroke / 2
                    val arcSize = Size(size.width - stroke, size.height - stroke)
                    val topLeft = Offset(inset, inset)
                    drawArc(track, 0f, 360f, false, topLeft, arcSize, style = Stroke(stroke))
                    val sum = slices.sumOf { it.bytes }.coerceAtLeast(1L)
                    var start = -90f
                    for (slice in slices) {
                        val sweep = 360f * slice.bytes / sum
                        drawArc(slice.color, start, sweep, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Butt))
                        start += sweep
                    }
                }
                Text("$percent%", style = MaterialTheme.typography.titleMedium)
            }
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(Tr.t("Internal storage"), style = MaterialTheme.typography.titleMedium)
                Text(
                    "${formatBytes(a.usedBytes)} used of ${formatBytes(a.totalBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "${formatBytes(a.freeBytes)} free",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StorageSliceRow(slice: StorageSlice, onClick: () -> Unit) {
    val clickable = slice.category != null
    val base = Modifier.fillMaxWidth().then(if (clickable) Modifier.clickable(onClick = onClick) else Modifier)
    Row(base.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(slice.color))
        Spacer(Modifier.width(12.dp))
        Text(slice.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Text(formatBytes(slice.bytes), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (clickable) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The biggest files of one category, with a More button that opens the full list. */
@Composable
private fun TopFilesCard(files: List<StorageFile>, subtitle: String? = null, onMore: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Column {
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                )
            }
            files.forEach { f -> FileRow(f) }
            HorizontalDivider(Modifier.padding(start = 16.dp, end = 16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onMore) { Text(Tr.t("More")) }
            }
        }
    }
}

@Composable
private fun FileRow(f: StorageFile) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(f.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(f.folder, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(12.dp))
        Text(formatBytes(f.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * One category, or the large files when [category] is null, biggest file first. Tapping a file
 * opens its folder in the browser.
 */
@Composable
fun StorageFilesScreen(category: StorageCategory?, onBack: () -> Unit, onOpenFolder: (String, FsPath) -> Unit) {
    val context = LocalContext.current
    var files by remember(category) { mutableStateOf<List<StorageFile>?>(null) }
    var error by remember(category) { mutableStateOf<String?>(null) }
    var reload by remember(category) { mutableIntStateOf(0) }
    LaunchedEffect(category, reload) {
        try {
            files = withContext(Dispatchers.IO) {
                if (category == null) StorageAnalyzer.largeFiles(context)
                else StorageAnalyzer.categoryFiles(context, category)
            }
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
                title = { Text(category?.label ?: Tr.t("Large files")) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                },
            )
        },
    ) { padding ->
        val list = files
        when {
            error != null -> ErrorState(
                title = Tr.t("Could not load"),
                message = error,
                modifier = Modifier.padding(padding).fillMaxSize(),
                onRetry = {
                    error = null
                    files = null
                    reload++
                },
            )
            list == null -> LoadingState(Modifier.padding(padding))
            else -> {
            LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                item {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                        if (category == null) {
                            Text(Tr.t("Files larger than 10 MB"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(
                            "${formatBytes(list.sumOf { it.size })} · ${list.size}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (list.isEmpty()) {
                    item {
                        EmptyState(
                            Tr.t("No files"),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                            icon = Icons.Filled.InsertDriveFile,
                        )
                    }
                }
                items(list, key = { it.storageId + ":" + it.path.toString() }) { f ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable { onOpenFolder(f.storageId, f.path.parent ?: FsPath.Root) }
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(f.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(f.folder, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(formatBytes(f.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 20.dp))
                }
            }
            }
        }
    }
}
