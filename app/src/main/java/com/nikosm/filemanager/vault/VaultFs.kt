package com.nikosm.filemanager.vault

import android.content.Context
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsException
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.FsStat
import com.nikosm.filemanager.fs.WriteMode
import com.nikosm.filemanager.vault.ChunkedFile
import com.nikosm.filemanager.vault.VaultEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom

/** The vault as an [Fs]: a virtual tree from the encrypted index, blobs encrypted on disk. */
class VaultFs(private val context: Context) : Fs {

    override val scheme: String = VaultManager.STORAGE_VAULT

    private fun idx(): VaultIndex = VaultManager.index()

    private fun entryOf(path: FsPath): VaultEntry? =
        if (path.isRoot) null else idx().findByPath(path.segments)

    private fun dirIdOf(path: FsPath): String? {
        if (path.isRoot) return null
        val e = idx().findByPath(path.segments)
        if (e == null || !e.isDir) throw FsException.NotFound(path)
        return e.id
    }

    override suspend fun stat(path: FsPath): FsStat = withContext(Dispatchers.IO) {
        if (path.isRoot) {
            FsStat(FsPath.Root, true, 0L, 0L)
        } else {
            val e = entryOf(path) ?: throw FsException.NotFound(path)
            FsStat(path, e.isDir, e.size, e.mtime, e.id)
        }
    }

    override suspend fun list(path: FsPath): List<FsStat> = withContext(Dispatchers.IO) {
        val parentId = dirIdOf(path)
        idx().children(parentId).map { c -> FsStat(path.child(c.name), c.isDir, c.size, c.mtime, c.id) }
    }

    override suspend fun openRead(path: FsPath, offset: Long): InputStream = withContext(Dispatchers.IO) {
        val e = entryOf(path) ?: throw FsException.NotFound(path)
        if (e.isDir) throw FsException.Unsupported("read a folder", path)
        val blob = VaultManager.blobFile(context, e.id)
        val k = VaultManager.key()
        try {
            val total = blob.length()
            ChunkedFile.RangeInput({ off -> FileInputStream(blob).also { s -> s.channel.position(off) } }, total, k, offset)
        } catch (ex: Exception) {
            throw FsException.Other(path, ex)
        }
    }

    override suspend fun openWrite(path: FsPath, mode: WriteMode): OutputStream = withContext(Dispatchers.IO) {
        if (mode !is WriteMode.Truncate) throw FsException.Unsupported("append", path)
        val parent = path.parent ?: throw FsException.Other(path, IOException("cannot write at the vault root"))
        val parentId = dirIdOf(parent)
        val id = newId()
        val blob = VaultManager.blobFile(context, id)
        val enc = ChunkedFile.Output(FileOutputStream(blob), VaultManager.key())
        object : OutputStream() {
            private var bytes = 0L
            private var closed = false

            override fun write(b: Int) {
                enc.write(b)
                bytes++
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                enc.write(b, off, len)
                bytes += len
            }

            override fun close() {
                if (closed) return
                closed = true
                try {
                    enc.close()
                    synchronized(VaultManager.indexLock) {
                        val index = VaultManager.index()
                        val old = index.children(parentId).firstOrNull { it.name == path.name }
                        // A file cannot replace a folder: removing the folder entry would orphan its
                        // whole subtree (children and their blobs would become unreachable).
                        if (old != null && old.isDir) {
                            throw FsException.Other(path, IOException("Is a directory"))
                        }
                        // New entry first and commit the index, and only then delete the replaced
                        // blob: a failed save (out of space …) leaves the old file intact.
                        val snapshot = VaultIndex(index.all())
                        if (old != null) index.remove(old.id)
                        index.put(VaultEntry(id, parentId, path.name, false, bytes, System.currentTimeMillis()))
                        try {
                            VaultManager.saveIndex(context)
                        } catch (ex: Exception) {
                            index.replaceWith(snapshot)
                            throw ex
                        }
                        if (old != null) VaultManager.blobFile(context, old.id).delete()
                    }
                } catch (ex: Exception) {
                    blob.delete()
                    throw ex
                }
            }
        }
    }

    override suspend fun createDirectory(path: FsPath) = withContext(Dispatchers.IO) {
        val parent = path.parent ?: throw FsException.Other(path, IOException("cannot create at the vault root"))
        synchronized(VaultManager.indexLock) {
            val parentId = dirIdOf(parent)
            val index = idx()
            if (index.children(parentId).any { it.name == path.name }) throw FsException.Other(path, IOException("already exists"))
            val snapshot = VaultIndex(index.all())
            index.put(VaultEntry(newId(), parentId, path.name, true, 0L, System.currentTimeMillis()))
            try {
                VaultManager.saveIndex(context)
            } catch (ex: Exception) {
                index.replaceWith(snapshot)
                throw ex
            }
        }
    }

    /** Delete inside the vault = move to the encrypted vault trash (restorable). */
    override suspend fun delete(path: FsPath, recursive: Boolean) = withContext(Dispatchers.IO) {
        synchronized(VaultManager.indexLock) {
            val index = idx()
            val e = entryOf(path) ?: throw FsException.NotFound(path)
            if (e.isDir && !recursive && index.children(e.id).isNotEmpty()) {
                throw FsException.Other(path, IOException("folder not empty"))
            }
            val snapshot = VaultIndex(index.all())
            index.trash(e.id, System.currentTimeMillis())
            try {
                VaultManager.saveIndex(context)
            } catch (ex: Exception) {
                index.replaceWith(snapshot)
                throw ex
            }
        }
    }

    override suspend fun rename(from: FsPath, to: FsPath, replace: Boolean) = withContext(Dispatchers.IO) {
        synchronized(VaultManager.indexLock) {
            val index = idx()
            val e = entryOf(from) ?: throw FsException.NotFound(from)
            val toParent = to.parent ?: throw FsException.Other(to, IOException("bad target"))
            val parentId = dirIdOf(toParent)
            // A folder cannot move into itself or into one of its own descendants: that would
            // detach the subtree into a cycle (infinite loops in pathOf / children walks).
            if (e.isDir) {
                var cur: String? = parentId
                while (cur != null) {
                    if (cur == e.id) throw FsException.Other(to, IOException("cannot move a folder into itself"))
                    cur = index.get(cur)?.parentId
                }
            }
            val clash = index.children(parentId).firstOrNull { it.name == to.name && it.id != e.id }
            if (clash != null && !replace) throw FsException.Other(to, IOException("already exists"))
            val snapshot = VaultIndex(index.all())
            if (clash != null) index.trash(clash.id, System.currentTimeMillis())
            index.put(e.copy(parentId = parentId, name = to.name))
            try {
                VaultManager.saveIndex(context)
            } catch (ex: Exception) {
                index.replaceWith(snapshot)
                throw ex
            }
        }
    }

    override suspend fun setMtime(path: FsPath, mtimeMillis: Long) = withContext(Dispatchers.IO) {
        synchronized(VaultManager.indexLock) {
            val index = idx()
            val e = entryOf(path) ?: throw FsException.NotFound(path)
            val snapshot = VaultIndex(index.all())
            index.put(e.copy(mtime = mtimeMillis))
            try {
                VaultManager.saveIndex(context)
            } catch (ex: Exception) {
                index.replaceWith(snapshot)
                throw ex
            }
        }
    }

    private fun newId(): String {
        val b = ByteArray(16)
        SecureRandom().nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }
}
