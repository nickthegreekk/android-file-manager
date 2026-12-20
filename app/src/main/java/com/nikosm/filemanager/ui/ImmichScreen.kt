@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.ImmichAccount
import com.nikosm.filemanager.data.ImmichApi
import com.nikosm.filemanager.data.ImmichAsset
import com.nikosm.filemanager.data.ImmichBucket
import com.nikosm.filemanager.data.ImmichFs
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Small Immich thumbnails: memory LRU + disk cache in filesDir/immich_thumbs, at most 4 fetched at
 * once (the same rule as Thumbs for SMB/SFTP thumbnails).
 */
private object ImmichThumbs {
    private val memory = LruCache<String, ImageBitmap>(160)
    private val gate = Semaphore(4)

    private fun cacheDir(context: Context): File =
        File(context.applicationContext.filesDir, "immich_thumbs").apply { mkdirs() }

    private fun decode(file: File): ImageBitmap? {
        if (!file.exists()) return null
        val bmp = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
        if (bmp == null) {
            file.delete()
            return null
        }
        return bmp.asImageBitmap()
    }

    suspend fun load(context: Context, assetId: String): ImageBitmap? {
        memory.get(assetId)?.let { return it }
        val app = context.applicationContext
        val file = File(cacheDir(app), assetId + ".img")
        return withContext(Dispatchers.IO) {
            decode(file)?.let { memory.put(assetId, it); return@withContext it }
            gate.withPermit {
                decode(file)?.let { memory.put(assetId, it); return@withPermit it }
                val bytes = try {
                    ImmichApi.thumbnail(AppStore(app), assetId)
                } catch (e: Exception) {
                    null
                } ?: return@withPermit null
                runCatching { file.writeBytes(bytes) }
                val bmp = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                    ?: return@withPermit null
                val image = bmp.asImageBitmap()
                memory.put(assetId, image)
                image
            }
        }
    }

    fun clearMemory() = memory.evictAll()
}

@Composable
private fun rememberImmichThumb(context: Context, assetId: String): ImageBitmap? {
    val bitmap by produceState<ImageBitmap?>(null, assetId) {
        value = ImmichThumbs.load(context, assetId)
    }
    return bitmap
}

/**
 * Immich: sign in with email and password, then browse the library read-only by month with
 * thumbnails. Tapping a photo opens the image viewer, tapping a video the player — both stream the
 * original through ImmichFs (FsFactory resolves the "immich" storage id), so zoom, slideshow,
 * EXIF, share, print and playback all work as on any other storage.
 */
@Composable
fun ImmichScreen(onBack: () -> Unit, onOpenImage: (FsPath) -> Unit, onOpenVideo: (FsPath) -> Unit) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    var account by remember { mutableStateOf(ImmichApi.account(store)) }
    val current = account
    if (current == null) {
        ImmichLogin(onBack = onBack) { account = it }
    } else {
        ImmichLibrary(
            account = current,
            onBack = onBack,
            onOpenImage = onOpenImage,
            onOpenVideo = onOpenVideo,
            onSignOut = {
                ImmichApi.signOut(store)
                ImmichThumbs.clearMemory()
                account = null
            },
        )
    }
}

@Composable
private fun ImmichLogin(onBack: () -> Unit, onSignedIn: (ImmichAccount) -> Unit) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(Tr.t("Immich")) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                Tr.t("Sign in to your Immich server to browse its photos and videos (read-only)."),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = server,
                onValueChange = { server = it },
                label = { Text(Tr.t("Server address")) },
                placeholder = { Text("http://server:2283") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = email,
                onValueChange = { email = it },
                label = { Text(Tr.t("Email")) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text(Tr.t("Password")) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            if (error != null) {
                Text(error ?: "", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Button(
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            onSignedIn(ImmichApi.login(store, server, email, password))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: e::class.simpleName
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy && server.isNotBlank() && email.isNotBlank() && password.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = LocalContentColor.current,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(Tr.t("Sign in"))
            }
        }
    }
}

@Composable
private fun ImmichLibrary(
    account: ImmichAccount,
    onBack: () -> Unit,
    onOpenImage: (FsPath) -> Unit,
    onOpenVideo: (FsPath) -> Unit,
    onSignOut: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    var buckets by remember { mutableStateOf<List<ImmichBucket>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload) {
        error = null
        buckets = null
        try {
            buckets = withContext(Dispatchers.IO) { ImmichApi.buckets(store) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e::class.simpleName
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(Tr.t("Immich")) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                },
                actions = {
                    IconButton({ reload++ }) { Icon(Icons.Filled.Refresh, Tr.t("Refresh")) }
                    MoreMenu { close ->
                        ActionMenuItem(Tr.t("Sign out")) {
                            close()
                            onSignOut()
                        }
                    }
                },
            )
        },
    ) { padding ->
        val list = buckets
        when {
            error != null -> ErrorState(
                title = Tr.t("Could not load"),
                message = error,
                modifier = Modifier.padding(padding).fillMaxSize(),
                onRetry = { reload++ },
            )
            list == null -> LoadingState(Modifier.padding(padding))
            list.isEmpty() -> EmptyState(
                Tr.t("No photos or videos on this server"),
                modifier = Modifier.padding(padding).fillMaxSize(),
                icon = Icons.Filled.PhotoLibrary,
            )
            else -> LazyColumn(
                Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(bottom = 32.dp),
            ) {
                item {
                    Text(
                        (account.userName.ifEmpty { account.email }) + " · " + account.server,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
                items(list, key = { it.timeBucket }) { bucket ->
                    ImmichBucketBlock(bucket = bucket, onOpenImage = onOpenImage, onOpenVideo = onOpenVideo)
                }
            }
        }
    }
}

@Composable
private fun ImmichBucketBlock(bucket: ImmichBucket, onOpenImage: (FsPath) -> Unit, onOpenVideo: (FsPath) -> Unit) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    var assets by remember(bucket.timeBucket) { mutableStateOf<List<ImmichAsset>?>(null) }
    var error by remember(bucket.timeBucket) { mutableStateOf<String?>(null) }
    var reload by remember(bucket.timeBucket) { mutableIntStateOf(0) }
    LaunchedEffect(bucket.timeBucket, reload) {
        error = null
        try {
            val list = withContext(Dispatchers.IO) { ImmichApi.bucketAssets(store, bucket.timeBucket) }
            val names = ImmichFs.uniqueNames(list)
            ImmichFs.remember(bucket.name, list, names)
            assets = list
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e::class.simpleName
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                monthLabel(bucket.name),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            Text(
                "${bucket.count}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val list = assets
        when {
            error != null -> Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    error ?: "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton({ reload++ }) { Text(Tr.t("Retry")) }
            }
            list == null -> Row(
                Modifier.fillMaxWidth().padding(vertical = 16.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
            else -> {
                val names = remember(list) { ImmichFs.uniqueNames(list) }
                for (row in list.indices.chunked(3)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                        for (idx in row) {
                            val a = list[idx]
                            val path = FsPath.of(bucket.name).child(names[idx])
                            ImmichTile(
                                asset = a,
                                modifier = Modifier.weight(1f),
                                onClick = { if (a.isVideo) onOpenVideo(path) else onOpenImage(path) },
                            )
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImmichTile(asset: ImmichAsset, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val context = LocalContext.current
    val thumb = rememberImmichThumb(context, asset.id)
    Box(
        modifier
            .padding(2.dp)
            .aspectRatio(1f)
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb,
                contentDescription = asset.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                if (asset.isVideo) Icons.Filled.Movie else Icons.Filled.PhotoLibrary,
                null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(32.dp),
            )
        }
        if (asset.isVideo) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            ) {
                Icon(Icons.Filled.Movie, null, tint = Color.White, modifier = Modifier.size(14.dp))
            }
        }
    }
}

/** "2026-12-01" bucket name → "December 2026" in the current language. */
private fun monthLabel(name: String): String {
    return try {
        val parts = name.split("-")
        if (parts.size >= 2) {
            val cal = java.util.Calendar.getInstance()
            cal.clear()
            cal.set(parts[0].toInt(), parts[1].toInt() - 1, 1)
            SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(cal.time)
        } else name
    } catch (e: Exception) {
        name
    }
}
