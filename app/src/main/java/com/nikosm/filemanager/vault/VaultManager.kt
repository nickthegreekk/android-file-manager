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
    @Volatile private var appContext: android.content.Context? = null

    /** Serialises index mutations + saveIndex (VaultFs, VaultManager, thumbnails), reentrant. */
    val indexLock = Any()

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
                // ATOMIC_MOVE unsupported here: a plain rename/move is still atomic on the same
                // filesystem on Android (rename(2)). Only if that fails too fall back to writing
                // the target in place (fsynced), which can truncate on a crash.
                try {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } catch (e2: Exception) {
                    FileOutputStream(target).use { out ->
                        out.write(bytes)
                        out.fd.sync()
                    }
                }
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /** Creates the vault dir and a new random key wrapped by [password]. */
    fun create(context: Context, password: String) {
        appContext = context.applicationContext
        lockWhenIdle = false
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
        synchronized(indexLock) {
            val idx = index ?: throw IllegalStateException("vault locked")
            val key = key()
            val nonce = ByteArray(AesGcm.NONCE_BYTES).also { random.nextBytes(it) }
            val ct = AesGcm.seal(key, nonce, idx.encode(), INDEX_AAD.toByteArray(Charsets.US_ASCII))
            metaDir(context).mkdirs()
            atomicWrite(indexFile(context), nonce + ct)
            pruneThumbs(context, idx)
        }
    }

    /** Thumb pruning is a full directory scan: run it at most every few seconds, not on every save. */
    @Volatile private var lastThumbPrune = 0L

    /** Deletes cached encrypted thumbnails that no longer belong to any entry (renamed, replaced, deleted). */
    private fun pruneThumbs(context: Context, idx: VaultIndex) {
        val now = System.currentTimeMillis()
        if (now - lastThumbPrune < 5_000L) return
        lastThumbPrune = now
        runCatching {
            val keep = HashSet<String>()
            for (e in idx.all()) {
                // Build the FsPath from segments: FsPath.of("/…") would split a backslash in a name.
                val p = com.nikosm.filemanager.fs.FsPath(idx.pathOf(e))
                keep += com.nikosm.filemanager.ui.Thumbs.vaultThumbName(p, e.size, e.mtime)
            }
            thumbsDir(context).listFiles()?.forEach { f -> if (f.isFile && f.name !in keep) f.delete() }
        }
    }

    fun unlockPassword(context: Context, password: String) {
        lockWhenIdle = false
        appContext = context.applicationContext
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
        lockWhenIdle = false
        appContext = context.applicationContext
        val meta = readMeta(context) ?: throw IOException("no vault")
        val idx = loadIndex(context, k)
        if (meta.failedAttempts != 0 || meta.lockedUntil != 0L) writeMeta(context, meta.registerSuccess())
        vaultKey = k
        index = idx
        _unlocked.value = true
    }

    fun lock() {
        lockWhenIdle = false
        val hadKey = synchronized(indexLock) {
            val had = vaultKey != null
            com.nikosm.filemanager.ui.Thumbs.clearMemory()
            vaultKey = null
            index = null
            _unlocked.value = false
            had
        }
        if (!hadKey) return
        // Plaintext copies handed to other apps (Open with) from the vault must not outlive it.
        // Delete them off the calling thread (lock() runs on the main thread from onStop()) and
        // outside indexLock so disk I/O never blocks the vault. Only files written before the lock
        // are removed: after an immediate re-unlock a newly opened vault file keeps its copy.
        val ctx = appContext
        val stamp = System.currentTimeMillis()
        if (ctx != null) {
            Thread {
                runCatching { com.nikosm.filemanager.ui.clearOpenWithCache(ctx, stamp) }
            }.start()
        }
    }

    @Volatile private var lockWhenIdle = false

    /**
     * Called when the app goes to the background: lock now, or — when a copy/move/export that
     * touches the vault is still running — as soon as it finishes (locking mid-transfer would
     * fail the write). [onVaultTransferFinished] completes the deferred lock.
     */
    fun lockOnBackground() {
        if (!isUnlocked()) {
            lockWhenIdle = false
            return
        }
        // Set the flag BEFORE re-checking the transfer: if FileCopier finished between its own
        // check and this call, its onVaultTransferFinished() saw the flag false and returned, and
        // this re-check (now seeing vaultTransfer false) does the lock instead. Both sides write a
        // volatile and then read the other's, so at least one of them always sees the other.
        lockWhenIdle = true
        if (!com.nikosm.filemanager.data.FileCopier.vaultTransfer.value) lock()
    }

    /** Called when the user comes back to the app: a backgrounded lock no longer applies. */
    fun cancelBackgroundLock() {
        lockWhenIdle = false
    }

    /** Called by FileCopier when its run ended (whether it touched the vault or not). */
    fun onVaultTransferFinished() {
        if (lockWhenIdle && !com.nikosm.filemanager.data.FileCopier.vaultTransfer.value) {
            lock()
        }
    }

    fun changePassword(context: Context, oldPassword: String, newPassword: String) {
        val meta = readMeta(context) ?: throw IOException("no vault")
        val now = System.currentTimeMillis()
        if (meta.isLocked(now)) throw VaultLockedOutException(meta.lockedUntil, now)
        val k = try {
            meta.unwrapVaultKey(oldPassword)
        } catch (e: WrongPasswordException) {
            writeMeta(context, meta.registerFailure(now))
            throw e
        }
        writeMeta(context, meta.rewrapPassword(k, newPassword).registerSuccess())
    }

    /** Permanently removes one trashed entry (and its subtree, blobs, thumbs). */
    fun deleteForever(context: Context, id: String) {
        synchronized(indexLock) {
            val idx = index()
            val e = idx.get(id) ?: return
            val entries = ArrayList<VaultEntry>()
            fun collectEntries(x: VaultEntry) {
                for (c in idx.children(x.id, includeTrash = true)) collectEntries(c)
                entries += x
            }
            collectEntries(e)
            val snapshot = VaultIndex(idx.all())
            for (x in entries) idx.remove(x.id)
            try {
                saveIndex(context)
            } catch (ex: Exception) {
                idx.replaceWith(snapshot)
                throw ex
            }
            // Blobs go only after the index without them is safely on disk.
            for (x in entries) {
                if (!x.isDir) blobFile(context, x.id).delete()
                if (x.thumb != null) File(thumbsDir(context), x.thumb).delete()
            }
        }
    }

    /** Removes trashed entries and their blobs for good. */
    fun emptyTrash(context: Context) {
        synchronized(indexLock) {
            val idx = index()
            val entries = idx.trashed()
            if (entries.isEmpty()) return
            val snapshot = VaultIndex(idx.all())
            for (x in entries) idx.remove(x.id)
            try {
                saveIndex(context)
            } catch (ex: Exception) {
                idx.replaceWith(snapshot)
                throw ex
            }
            for (x in entries) {
                if (!x.isDir) blobFile(context, x.id).delete()
                if (x.thumb != null) File(thumbsDir(context), x.thumb).delete()
            }
        }
    }

    /** Creates the `Vault` folder if missing. Existing metadata is left untouched. */
    fun ensureDirs(context: Context) {
        dir(context).mkdirs()
        metaDir(context).mkdirs()
        thumbsDir(context).mkdirs()
    }
}
