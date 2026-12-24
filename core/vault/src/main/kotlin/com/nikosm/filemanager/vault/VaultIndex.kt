package com.nikosm.filemanager.vault

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/** One node of the vault tree: a file (blob named by [id]) or a virtual folder. */
data class VaultEntry(
    val id: String,
    val parentId: String?,
    val name: String,
    val isDir: Boolean,
    val size: Long = 0L,
    val mtime: Long = 0L,
    val deletedAt: Long = 0L,
    val thumb: String? = null,
) {
    val trashed: Boolean get() = deletedAt > 0L
}

/** The vault's file tree. Lives encrypted in `.vault/index`; only the vault knows the real names. */
class VaultIndex(initial: List<VaultEntry> = emptyList()) {
    private val map = LinkedHashMap<String, VaultEntry>()

    init {
        for (e in initial) map[e.id] = e
    }

    val size: Int @Synchronized get() = map.size

    @Synchronized
    fun all(): List<VaultEntry> = map.values.toList()

    @Synchronized
    fun get(id: String): VaultEntry? = map[id]

    /** Replaces all entries with [other]'s (rollback after a failed save). */
    @Synchronized
    fun replaceWith(other: VaultIndex) {
        map.clear()
        map.putAll(other.map)
    }

    @Synchronized
    fun put(e: VaultEntry) {
        map[e.id] = e
    }

    @Synchronized
    fun remove(id: String): VaultEntry? = map.remove(id)

    @Synchronized
    fun children(parentId: String?, includeTrash: Boolean = false): List<VaultEntry> =
        map.values.filter { it.parentId == parentId && (includeTrash || !it.trashed) }
            .sortedWith(compareBy<VaultEntry> { !it.isDir }.thenBy { it.name.lowercase() })

    @Synchronized
    fun trashed(): List<VaultEntry> = map.values.filter { it.trashed }.sortedBy { it.deletedAt }

    /** Walk path segments from the root; intermediate segments must be folders. */
    @Synchronized
    fun findByPath(segments: List<String>): VaultEntry? {
        var parent: String? = null
        var found: VaultEntry? = null
        for ((i, seg) in segments.withIndex()) {
            val c = map.values.firstOrNull { it.parentId == parent && !it.trashed && it.name == seg } ?: return null
            if (i < segments.lastIndex && !c.isDir) return null
            found = c
            parent = c.id
        }
        return found
    }

    @Synchronized
    fun pathOf(entry: VaultEntry): List<String> {
        val out = ArrayList<String>()
        var cur: VaultEntry? = entry
        while (cur != null) {
            out.add(cur.name)
            cur = cur.parentId?.let { map[it] }
        }
        out.reverse()
        return out
    }

    /** Mark an entry and everything below it as trashed (deletedAt = now). */
    @Synchronized
    fun trash(id: String, now: Long) {
        val e = map[id] ?: return
        map[id] = e.copy(deletedAt = now)
        for (c in map.values.filter { it.parentId == id }) trash(c.id, now)
    }

    /** Clear deletedAt on an entry and everything below it. */
    @Synchronized
    fun restore(id: String) {
        val e = map[id] ?: return
        map[id] = e.copy(deletedAt = 0L)
        for (c in map.values.filter { it.parentId == id }) restore(c.id)
    }

    @Synchronized
    fun encode(): ByteArray {
        val bos = ByteArrayOutputStream()
        val out = DataOutputStream(bos)
        out.write(MAGIC.toByteArray(Charsets.US_ASCII))
        out.writeInt(VERSION)
        out.writeInt(map.size)
        for (e in map.values) {
            out.writeUTF(e.id)
            out.writeUTF(e.parentId ?: "")
            out.writeUTF(e.name)
            out.writeBoolean(e.isDir)
            out.writeLong(e.size)
            out.writeLong(e.mtime)
            out.writeLong(e.deletedAt)
            out.writeUTF(e.thumb ?: "")
        }
        out.flush()
        return bos.toByteArray()
    }

    companion object {
        const val MAGIC = "FMIDX001"
        const val VERSION = 1

        fun decode(bytes: ByteArray): VaultIndex {
            val inp = DataInputStream(ByteArrayInputStream(bytes))
            val magic = ByteArray(8)
            inp.readFully(magic)
            if (String(magic, Charsets.US_ASCII) != MAGIC) throw IOException("not a vault index")
            val ver = inp.readInt()
            if (ver != VERSION) throw IOException("unsupported index version $ver")
            val n = inp.readInt()
            if (n < 0 || n > 2_000_000) throw IOException("bad entry count $n")
            val idx = VaultIndex()
            repeat(n) {
                idx.put(
                    VaultEntry(
                        id = inp.readUTF(),
                        parentId = inp.readUTF().ifEmpty { null },
                        name = inp.readUTF(),
                        isDir = inp.readBoolean(),
                        size = inp.readLong(),
                        mtime = inp.readLong(),
                        deletedAt = inp.readLong(),
                        thumb = inp.readUTF().ifEmpty { null },
                    ),
                )
            }
            return idx
        }
    }
}
