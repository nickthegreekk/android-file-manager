package com.nikosm.filemanager.sync

import com.nikosm.filemanager.fs.FsPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPlannerTest {

    private fun e(path: String, size: Long = 10, mtime: Long = 100) =
        SyncEntry(FsPath.of(path), size, mtime)

    private fun ix(path: String, size: Long = 10, mtime: Long = 100) =
        SyncIndexEntry(FsPath.of(path), size, mtime)

    private fun twoWay(propagateDeletes: Boolean = false) = SyncPlanner(SyncMode.TWO_WAY, propagateDeletes)
    private fun upload() = SyncPlanner(SyncMode.UPLOAD)
    private fun download() = SyncPlanner(SyncMode.DOWNLOAD)

    @Test
    fun `a file created locally is uploaded`() {
        assertEquals(
            listOf(SyncAction.Upload(FsPath.of("a.txt"))),
            twoWay().plan(listOf(e("a.txt")), emptyList(), emptyList()),
        )
    }

    @Test
    fun `a file created on the share is downloaded`() {
        assertEquals(
            listOf(SyncAction.Download(FsPath.of("a.txt"))),
            twoWay().plan(emptyList(), listOf(e("a.txt")), emptyList()),
        )
    }

    @Test
    fun `unchanged on both sides means no actions`() {
        assertTrue(twoWay().plan(listOf(e("a.txt")), listOf(e("a.txt")), listOf(ix("a.txt"))).isEmpty())
    }

    @Test
    fun `a locally modified file is uploaded`() {
        assertEquals(
            listOf(SyncAction.Upload(FsPath.of("a.txt"))),
            twoWay().plan(listOf(e("a.txt", size = 11)), listOf(e("a.txt")), listOf(ix("a.txt"))),
        )
    }

    @Test
    fun `a remotely modified file is downloaded`() {
        assertEquals(
            listOf(SyncAction.Download(FsPath.of("a.txt"))),
            twoWay().plan(listOf(e("a.txt")), listOf(e("a.txt", mtime = 200)), listOf(ix("a.txt"))),
        )
    }

    @Test
    fun `modified on both sides is a conflict, never a delete`() {
        assertEquals(
            listOf(SyncAction.Conflict(FsPath.of("a.txt"))),
            twoWay().plan(listOf(e("a.txt", size = 11)), listOf(e("a.txt", size = 12)), listOf(ix("a.txt"))),
        )
    }

    @Test
    fun `both sides changed in upload mode still uploads`() {
        assertEquals(
            listOf(SyncAction.Upload(FsPath.of("a.txt"))),
            upload().plan(listOf(e("a.txt", size = 12)), listOf(e("a.txt", size = 13)), listOf(ix("a.txt"))),
        )
    }

    @Test
    fun `upload mode never pulls`() {
        assertTrue(upload().plan(emptyList(), listOf(e("remote.txt")), emptyList()).isEmpty())
    }

    @Test
    fun `download mode never pushes`() {
        assertTrue(download().plan(listOf(e("local.txt")), emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun `a delete is not propagated unless asked`() {
        val local = listOf(e("a.txt"))
        val index = listOf(ix("a.txt"))

        assertTrue(twoWay().plan(local, emptyList(), index).isEmpty())
        assertEquals(
            listOf(SyncAction.DeleteLocal(FsPath.of("a.txt"))),
            twoWay(propagateDeletes = true).plan(local, emptyList(), index),
        )
    }

    @Test
    fun `a file that existed only in the index is dropped silently`() {
        assertTrue(twoWay().plan(emptyList(), emptyList(), listOf(ix("gone.txt"))).isEmpty())
    }

    @Test
    fun `actions come back in path order`() {
        val actions = twoWay().plan(
            listOf(e("z.txt"), e("a/b.txt"), e("m.txt")),
            emptyList(),
            emptyList(),
        )
        assertEquals(listOf("a/b.txt", "m.txt", "z.txt"), actions.map { it.path.toString().removePrefix("/") })
    }
}
