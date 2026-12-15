package com.nikosm.filemanager.sync

import com.nikosm.filemanager.fs.FsPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPlannerTest {

    private fun e(path: String, size: Long = 10, mtime: Long = 100) =
        SyncEntry(FsPath.of(path), size, mtime)

    private fun ix(path: String, localMtime: Long = 100, remoteMtime: Long = 100, size: Long = 10) =
        SyncIndexEntry(FsPath.of(path), SyncSide(size, localMtime), SyncSide(size, remoteMtime))

    private fun twoWay() = SyncPlanner(SyncMode.TWO_WAY)
    private fun upload() = SyncPlanner(SyncMode.UPLOAD)
    private fun download() = SyncPlanner(SyncMode.DOWNLOAD)

    @Test
    fun `a file created locally is uploaded`() {
        assertEquals(listOf(SyncAction.Upload(FsPath.of("a.txt"))), twoWay().plan(listOf(e("a.txt")), emptyList(), emptyList()))
    }

    @Test
    fun `a file created on the share is downloaded`() {
        assertEquals(listOf(SyncAction.Download(FsPath.of("a.txt"))), twoWay().plan(emptyList(), listOf(e("a.txt")), emptyList()))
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
            twoWay().plan(listOf(e("a.txt")), listOf(e("a.txt", mtime = 10_000)), listOf(ix("a.txt"))),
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
            SyncPlanner(SyncMode.TWO_WAY, propagateDeletes = true).plan(local, emptyList(), index),
        )
    }

    @Test
    fun `upload mode with propagateDeletes re-uploads instead of deleting the local file`() {
        val planner = SyncPlanner(SyncMode.UPLOAD, propagateDeletes = true)
        assertEquals(
            listOf(SyncAction.Upload(FsPath.of("a.txt"))),
            planner.plan(listOf(e("a.txt")), emptyList(), listOf(ix("a.txt"))),
        )
    }

    @Test
    fun `download mode with propagateDeletes re-downloads instead of deleting the remote file`() {
        val planner = SyncPlanner(SyncMode.DOWNLOAD, propagateDeletes = true)
        assertEquals(
            listOf(SyncAction.Download(FsPath.of("a.txt"))),
            planner.plan(emptyList(), listOf(e("a.txt")), listOf(ix("a.txt"))),
        )
    }

    @Test
    fun `upload mode still propagates a local delete to the remote`() {
        val planner = SyncPlanner(SyncMode.UPLOAD, propagateDeletes = true)
        val actions = planner.plan(emptyList(), listOf(e("a.txt")), listOf(ix("a.txt")))
        assertEquals(listOf(SyncAction.DeleteRemote(FsPath.of("a.txt"))), actions)
    }

    @Test
    fun `download mode still propagates a remote delete to the local side`() {
        val planner = SyncPlanner(SyncMode.DOWNLOAD, propagateDeletes = true)
        assertEquals(
            listOf(SyncAction.DeleteLocal(FsPath.of("a.txt"))),
            planner.plan(listOf(e("a.txt")), emptyList(), listOf(ix("a.txt"))),
        )
    }

    @Test
    fun `a file that existed only in the index is dropped silently`() {
        assertTrue(twoWay().plan(emptyList(), emptyList(), listOf(ix("gone.txt"))).isEmpty())
    }

    @Test
    fun `actions come back in path order`() {
        val actions = twoWay().plan(listOf(e("z.txt"), e("a/b.txt"), e("m.txt")), emptyList(), emptyList())
        assertEquals(listOf("a/b.txt", "m.txt", "z.txt"), actions.map { it.path.toString().removePrefix("/") })
    }

    @Test
    fun `each side is compared against its own recorded mtime`() {
        // measured on the phone: FUSE reports .377, Samba .000 for the same file - both within slack
        val index = listOf(ix("a.txt", localMtime = 100_377, remoteMtime = 100_000))
        assertTrue(twoWay().plan(listOf(e("a.txt", mtime = 100_239)), listOf(e("a.txt", mtime = 100_000)), index).isEmpty())
    }

    @Test
    fun `a difference within the slack is rounding, a larger one is an edit`() {
        val index = listOf(ix("a.txt", localMtime = 100_000, remoteMtime = 100_000))

        assertTrue(twoWay().plan(listOf(e("a.txt", mtime = 101_999)), listOf(e("a.txt", mtime = 100_000)), index).isEmpty())
        assertEquals(
            listOf(SyncAction.Upload(FsPath.of("a.txt"))),
            twoWay().plan(listOf(e("a.txt", mtime = 105_000)), listOf(e("a.txt", mtime = 100_000)), index),
        )
    }

    @Test
    fun `already identical on both sides with no history is adopted, not re-copied`() {
        assertEquals(
            listOf(SyncAction.Adopt(FsPath.of("a.txt"))),
            twoWay().plan(listOf(e("a.txt", mtime = 100_000)), listOf(e("a.txt", mtime = 100_000)), emptyList()),
        )
    }

    @Test
    fun `identical on both sides but different size is still a conflict`() {
        assertEquals(
            listOf(SyncAction.Conflict(FsPath.of("a.txt"))),
            twoWay().plan(listOf(e("a.txt", size = 11)), listOf(e("a.txt", size = 12)), emptyList()),
        )
    }
}
