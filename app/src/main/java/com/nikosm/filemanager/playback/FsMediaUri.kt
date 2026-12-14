package com.nikosm.filemanager.playback

import android.net.Uri
import android.util.Base64
import com.nikosm.filemanager.fs.FsPath

const val FS_MEDIA_SCHEME = "sbfs"

/** Base64url of the FsPath, so slashes/spaces in names cannot break a URI. */
fun encodeFsPath(path: FsPath): String =
    Base64.encodeToString(
        path.toString().toByteArray(Charsets.UTF_8),
        Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
    )

fun decodeFsPath(encoded: String?): FsPath? {
    if (encoded.isNullOrEmpty()) return FsPath.Root
    return try {
        FsPath.of(String(Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8))
    } catch (e: Exception) {
        null
    }
}

/** `sbfs://file?storage=<storageId>&path=<base64url>` — what a MediaItem carries. */
fun fsMediaUri(storageId: String, path: FsPath): Uri =
    Uri.Builder().scheme(FS_MEDIA_SCHEME).authority("file")
        .appendQueryParameter("storage", storageId)
        .appendQueryParameter("path", encodeFsPath(path))
        .build()

fun parseFsMediaUri(uri: Uri): Pair<String, FsPath>? {
    if (uri.scheme != FS_MEDIA_SCHEME) return null
    val storage = uri.getQueryParameter("storage") ?: return null
    val path = decodeFsPath(uri.getQueryParameter("path")) ?: return null
    return storage to path
}
