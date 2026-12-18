package com.nikosm.filemanager.vault

import android.content.Context
import android.os.Environment
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.vault.VaultEntry
import com.nikosm.filemanager.vault.VaultMeta
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom

/**
 * The one vault: `Internal storage/Vault`, self-contained. On disk: scrambled blobs + `.vault/`
 * (meta, encrypted index, encrypted thumbs). [key]/[index] live in memory only while unlocked.
 */
object VaultManager {
    const val STORAGE_VAULT = "vault"
    const val DIR_NAME = "Vault"
    const val META_DIR = ".vault"
    private const val INDEX_AAD = "fmvault:index:v1"

    private val random = SecureRandom()
    private val _unlocked = MutableStateFlow(false)
    val unlocked: StateFlow<Boolean> = _unlocked

    @Volatile private var vaultKey: ByteArray? = null
    @Volatile private var index: VaultIndex? = null

    fun dir(context: Context): File = File(Environment.getExternalStorageDirectory(), DIR_NAME)
    fun metaDir(context: Context): File = File(dir(context), META_DIR)
    fun metaFile(context: Context): File = File(metaDir(context), "meta")
    fun indexFile(context: Context): File = File(metaDir(context), "index")
    fun thumbsDir(context: Context): File = File(metaDir(context), "thumbs")
    fun blobFile(context: Context, id: String): File = File(dir(context), id)

    fun exists(context: Context): Boolean = metaFile(context).isFile
    fun isUnlocked(): Boolean = vaultKey != null

    fun key(): ByteArray { return vaultKey ?: throw IllegalStateException("vault locked") }
    fun index(): VaultIndex { return index ?: throw IllegalStateException("vault locked") }
    fun indexOrNull(): VaultIndex? = index

    /** A fresh Fs over the unlocked vault, or null when locked. */
    fun fs(context: Context): Fs? = if (isUnlocked()) VaultFs(context) else null

    fun readMeta(context: Context): VaultMeta? {
        val f = metaFile(context)
        if (!f.isFile) return null
        return VaultMeta.decode(f.readText())
    }

    fun writeMeta(context: Context, meta: VaultMeta) {
        val d = metaDir(context)
        d.mkdirs()
        atomicWrite(metaFile(context), meta.encode().toByteArray(Charsets.UTF_8))
    }

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: Exception) {
                // No atomic move on this filesystem/Java runtime: replace the target directly;
                // the temp file is removed in the finally block either way (also after a crash
                // the leftover .tmp is simply written again next time).
                target.writeBytes(bytes)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /** Creates the vault dir and a new random key wrapped by [password]. */
    fun create(context: Context, password: String) {
        val (meta, key) = VaultMeta.newVault(password)
        dir(context).mkdirs()
        metaDir(context).mkdirs()
        thumbsDir(context).mkdirs()
        writeMeta(context, meta)
        vaultKey = key
        index = VaultIndex()
        saveIndex(context)
        _unlocked.value = true
    }

    fun loadIndex(context: Context, key: ByteArray): VaultIndex {
        val f = indexFile(context)
        if (!f.isFile) return VaultIndex()
        val bytes = f.readBytes()
        if (bytes.size < AesGcm.NONCE_BYTES + AesGcm.TAG_BYTES) throw IOException("bad index file")
        val nonce = bytes.copyOfRange(0, AesGcm.NONCE_BYTES)
        val ct = bytes.copyOfRange(AesGcm.NONCE_BYTES, bytes.size)
        val plain = AesGcm.open(key, nonce, ct, INDEX_AAD.toByteArray(Charsets.US_ASCII))
        return VaultIndex.decode(plain)
    }

    fun saveIndex(context: Context) {
        val idx = index ?: throw IllegalStateException("vault locked")
        val key = key()
        val nonce = ByteArray(AesGcm.NONCE_BYTES).also { random.nextBytes(it) }
        val ct = AesGcm.seal(key, nonce, idx.encode(), INDEX_AAD.toByteArray(Charsets.US_ASCII))
        metaDir(context).mkdirs()
        atomicWrite(indexFile(context), nonce + ct)
        pruneThumbs(context, idx)
    }

    /** Deletes cached encrypted thumbnails that no longer belong to any entry (renamed, replaced, deleted). */
    private fun pruneThumbs(context: Context, idx: VaultIndex) {
        runCatching {
            val keep = HashSet<String>()
            for (e in idx.all()) {
                val p = com.nikosm.filemanager.fs.FsPath.of(idx.pathOf(e).joinToString("/"))
                keep += com.nikosm.filemanager.ui.Thumbs.vaultThumbName(p, e.size, e.mtime)
            }
            thumbsDir(context).listFiles()?.forEach { f -> if (f.isFile && f.name !in keep) f.delete() }
        }
    }

    fun unlockPassword(context: Context, password: String) {
        val meta = readMeta(context) ?: throw IOException("no vault")
        val now = System.currentTimeMillis()
        if (meta.isLocked(now)) throw VaultLockedOutException(meta.lockedUntil, now)
        val k = try {
            meta.unwrapVaultKey(password)
        } catch (e: WrongPasswordException) {
            writeMeta(context, meta.registerFailure(now))
            throw e
        }
        val idx = loadIndex(context, k)
        if (meta.failedAttempts != 0 || meta.lockedUntil != 0L) writeMeta(context, meta.registerSuccess())
        vaultKey = k
        index = idx
        _unlocked.value = true
    }

    /** Called after a biometric (Keystore) unwrap returned the vault key. */
    fun unlockWithKey(context: Context, k: ByteArray) {
        val meta = readMeta(context) ?: throw IOException("no vault")
        val idx = loadIndex(context, k)
        if (meta.failedAttempts != 0 || meta.lockedUntil != 0L) writeMeta(context, meta.registerSuccess())
        vaultKey = k
        index = idx
        _unlocked.value = true
    }

    fun lock() {
        com.nikosm.filemanager.ui.Thumbs.clearMemory()
        vaultKey = null
        index = null
        _unlocked.value = false
    }

    fun changePassword(context: Context, oldPassword: String, newPassword: String) {
        val meta = readMeta(context) ?: throw IOException("no vault")
        val k = meta.unwrapVaultKey(oldPassword)
        writeMeta(context, meta.rewrapPassword(k, newPassword))
    }

    /** Permanently removes one trashed entry (and its subtree, blobs, thumbs). */
    fun deleteForever(context: Context, id: String) {
        val idx = index()
        val e = idx.get(id) ?: return
        fun removeRec(x: VaultEntry) {
            for (c in idx.children(x.id, includeTrash = true)) removeRec(c)
            if (!x.isDir) blobFile(context, x.id).delete()
            if (x.thumb != null) File(thumbsDir(context), x.thumb).delete()
            idx.remove(x.id)
        }
        removeRec(e)
        saveIndex(context)
    }

    /** Removes trashed entries and their blobs for good. */
    fun emptyTrash(context: Context) {
        val idx = index()
        for (e in idx.trashed()) {
            if (!e.isDir) blobFile(context, e.id).delete()
            if (e.thumb != null) File(thumbsDir(context), e.thumb).delete()
            idx.remove(e.id)
        }
        saveIndex(context)
    }

    /** Creates the `Vault` folder if missing. Existing metadata is left untouched. */
    fun ensureDirs(context: Context) {
        dir(context).mkdirs()
        metaDir(context).mkdirs()
        thumbsDir(context).mkdirs()
    }
}
