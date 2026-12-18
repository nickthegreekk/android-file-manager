package com.nikosm.filemanager.sync

import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsException
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.FsStat
import com.nikosm.filemanager.fs.LocalFs
import com.nikosm.filemanager.fs.readAllBytes
import com.nikosm.filemanager.fs.writeAllBytes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FilterInputStream
import java.io.InputStream

class SyncExecutorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val executor = SyncExecutor(chunkSize = 1024)

    private fun newRoots(): Pair<LocalFs, LocalFs> =
        LocalFs(tmp.newFolder().toPath()) to LocalFs(tmp.newFolder().toPath())

    private fun pair(
        local: Fs,
        remote: Fs,
        mode: SyncMode = SyncMode.TWO_WAY,
        propagateDeletes: Boolean = false,
    ) = SyncPair("test", local, FsPath.Root, remote, FsPath.Root, mode, propagateDeletes)

    @Test
    fun `first run uploads everything and the second run does nothing`(): Unit = runBlocking {
        val (local, remote) = newRoots()
        local.writeAllBytes(FsPath.of("a.txt"), "alpha".toByteArray())
        local.writeAllBytes(FsPath.of("dir/b.txt"), "beta".toByteArray())
        val index = InMemorySyncIndex()

        val first = executor.run(pair(local, remote), index)

        assertTrue(first.isComplete)
        assertEquals(2, first.transferredFiles)
        assertEquals("alpha", String(remote.readAllBytes(FsPath.of("a.txt"))))
        assertEquals("beta", String(remote.readAllBytes(FsPath.of("dir/b.txt"))))

        val second = executor.run(pair(local, remote), index)

        assertTrue(second.isComplete)
        assertEquals(0, second.transferredFiles)
        assertTrue("a converged pair must plan nothing, but planned ${second.actions}", second.actions.isEmpty())
    }

    @Test
    fun `mtime survives the trip`(): Unit = runBlocking {
        val (local, remote) = newRoots()
        local.writeAllBytes(FsPath.of("t.txt"), "x".toByteArray())
        local.setMtime(FsPath.of("t.txt"), 1_700_000_000_000L)

        executor.run(pair(local, remote), InMemorySyncIndex())

        assertEquals(1_700_000_000_000L, remote.stat(FsPath.of("t.txt")).mtimeMillis)
    }

    @Test
    fun `a modified file is uploaded again`(): Unit = runBlocking {
        val (local, remote) = newRoots()
        local.writeAllBytes(FsPath.of("a.txt"), "one".toByteArray())
        val index = InMemorySyncIndex()
        executor.run(pair(local, remote), index)

        local.writeAllBytes(FsPath.of("a.txt"), "one and more".toByteArray())
        val report = executor.run(pair(local, remote), index)

        assertEquals(1, report.transferredFiles)
        assertEquals("one and more", String(remote.readAllBytes(FsPath.of("a.txt"))))
    }

    @Test
    fun `two-way brings a server-side change down`(): Unit = runBlocking {
        val (local, remote) = newRoots()
        val index = InMemorySyncIndex()
        local.writeAllBytes(FsPath.of("a.txt"), "one".toByteArray())
        executor.run(pair(local, remote), index)

        remote.writeAllBytes(FsPath.of("b.txt"), "from the server".toByteArray())
        val report = executor.run(pair(local, remote), index)

        assertEquals(1, report.transferredFiles)
        assertEquals("from the server", String(local.readAllBytes(FsPath.of("b.txt"))))
    }

    @Test
    fun `both sides changed keeps both files on both sides and then converges`(): Unit = runBlocking {
        val (local, remote) = newRoots()
        val index = InMemorySyncIndex()
        local.writeAllBytes(FsPath.of("a.txt"), "base".toByteArray())
        executor.run(pair(local, remote), index)

        local.writeAllBytes(FsPath.of("a.txt"), "the local version".toByteArray())
        remote.writeAllBytes(FsPath.of("a.txt"), "the server version!".toByteArray())

        val report = executor.run(pair(local, remote), index)

        assertEquals(listOf(FsPath.of("a.txt")), report.conflicts)
        // the canonical name holds the local version, on both sides
        assertEquals("the local version", String(local.readAllBytes(FsPath.of("a.txt"))))
        assertEquals("the local version", String(remote.readAllBytes(FsPath.of("a.txt"))))

        // the server's version survives under a conflict name, on both sides
        val kept = remote.list(FsPath.Root).map { it.path.name }.single { it.contains("conflict") }
        assertTrue(kept, kept.startsWith("a (conflict ") && kept.endsWith(".txt"))
        assertEquals("the server version!", String(remote.readAllBytes(FsPath.of(kept))))
        assertEquals("the server version!", String(local.readAllBytes(FsPath.of(kept))))

        val after = executor.run(pair(local, remote), index)
        assertTrue("resolution must converge, but planned ${after.actions}", after.actions.isEmpty())
    }

    @Test
    fun `a delete is not propagated unless the pair asks`(): Unit = runBlocking {
        val (local, remote) = newRoots()
        val index = InMemorySyncIndex()
        local.writeAllBytes(FsPath.of("a.txt"), "keep me".toByteArray())
        executor.run(pair(local, remote), index)

        local.delete(FsPath.of("a.txt"))
        val quiet = executor.run(pair(local, remote), index)

        assertTrue(quiet.isComplete)
        assertTrue("deletes are off by default, planned ${quiet.actions}", quiet.actions.isEmpty())
        assertEquals("keep me", String(remote.readAllBytes(FsPath.of("a.txt"))))

        val loud = executor.run(pair(local, remote, propagateDeletes = true), index)

        assertTrue(loud.isComplete)
        assertThrows(FsException.NotFound::class.java) {
            runBlocking { remote.stat(FsPath.of("a.txt")) }
        }
    }

    @Test
    fun `an interrupted transfer resumes from the leftover part file`(): Unit = runBlocking {
        val (local, remote) = newRoots()
        val payload = ByteArray(50_000) { (it % 251).toByte() }
        local.writeAllBytes(FsPath.of("big.bin"), payload)

        // exactly what a run killed at 40% leaves behind: the .part and its source-version marker
        remote.openWrite(FsPath.of("big.bin.part")).use { it.write(payload, 0, 20_000) }
        val srcStat = local.stat(FsPath.of("big.bin"))
        remote.openWrite(FsPath.of(".big.bin.part.meta")).use {
            it.write("${srcStat.size}:${srcStat.mtimeMillis}".toByteArray())
        }

        val counting = CountingFs(local)
        val report = executor.run(pair(counting, remote), InMemorySyncIndex())

        assertTrue(report.isComplete)
        assertArrayEquals(payload, remote.readAllBytes(FsPath.of("big.bin")))
        // only the missing tail was read from the source: it resumed, it did not start over
        assertEquals(payload.size.toLong() - 20_000L, counting.bytesRead)
        assertThrows(FsException.NotFound::class.java) {
            runBlocking { remote.stat(FsPath.of("big.bin.part")) }
        }
    }

    @Test
    fun `a leftover part without its source marker is discarded, not resumed`(): Unit = runBlocking {
        val (local, remote) = newRoots()
        val payload = ByteArray(50_000) { (it % 251).toByte() }
        local.writeAllBytes(FsPath.of("big.bin"), payload)
        remote.openWrite(FsPath.of("big.bin.part")).use { it.write(payload, 0, 20_000) }

        val counting = CountingFs(local)
        val report = executor.run(pair(counting, remote), InMemorySyncIndex())

        assertTrue(report.isComplete)
        assertArrayEquals(payload, remote.readAllBytes(FsPath.of("big.bin")))
        assertEquals(payload.size.toLong(), counting.bytesRead)
    }

    @Test
    fun `a part made from an older source version is discarded, not stitched`(): Unit = runBlocking {
        val (local, remote) = newRoots()
        val payload = ByteArray(50_000) { (it % 251).toByte() }
        local.writeAllBytes(FsPath.of("big.bin"), payload)
        // the part is a prefix of some other version of the file (different marker)
        remote.openWrite(FsPath.of("big.bin.part")).use { it.write(payload, 0, 20_000) }
        remote.openWrite(FsPath.of(".big.bin.part.meta")).use { it.write("12345:1".toByteArray()) }

        val counting = CountingFs(local)
        val report = executor.run(pair(counting, remote), InMemorySyncIndex())

        assertTrue(report.isComplete)
        assertArrayEquals(payload, remote.readAllBytes(FsPath.of("big.bin")))
        assertEquals(payload.size.toLong(), counting.bytesRead)
    }

    @Test
    fun `a server that rejects setMtime after the rename still records the transfer`(): Unit = runBlocking {
        val (local, realRemote) = newRoots()
        val remote = object : Fs by realRemote {
            override suspend fun setMtime(path: FsPath, mtimeMillis: Long) {
                throw FsException.AccessDenied(path)
            }
        }
        local.writeAllBytes(FsPath.of("a.txt"), "alpha".toByteArray())
        val index = InMemorySyncIndex()

        val first = executor.run(pair(local, remote), index)
        assertTrue(first.isComplete)
        assertEquals(1, first.transferredFiles)
        assertEquals(1, index.entries().size)
    }

    @Test
    fun `a server that ignores setMtime still converges`(): Unit = runBlocking {
        val (local, realRemote) = newRoots()
        val remote = object : Fs by realRemote {
            override suspend fun setMtime(path: FsPath, mtimeMillis: Long) = Unit // the server drops it
        }
        local.writeAllBytes(FsPath.of("a.txt"), "alpha".toByteArray())
        val index = InMemorySyncIndex()

        val first = executor.run(pair(local, remote), index)
        assertEquals(1, first.transferredFiles)

        val second = executor.run(pair(local, remote), index)
        assertTrue("must converge without mtime support, planned ${second.actions}", second.actions.isEmpty())
    }

    @Test
    fun `the index records what each side reports, not what we asked for`(): Unit = runBlocking {
        val (local, realRemote) = newRoots()
        val remote = object : Fs by realRemote {
            override suspend fun setMtime(path: FsPath, mtimeMillis: Long) = Unit
        }
        local.writeAllBytes(FsPath.of("a.txt"), "alpha".toByteArray())
        local.setMtime(FsPath.of("a.txt"), 1_600_000_000_000L)
        val index = InMemorySyncIndex()

        executor.run(pair(local, remote), index)

        val row = index.entries().single()
        assertEquals(1_600_000_000_000L, row.local.mtimeMillis)
        assertTrue("remote must hold what Samba actually reported", row.remote.mtimeMillis != row.local.mtimeMillis)
    }

    @Test
    fun `a listing failure aborts the run instead of treating files as deleted`(): Unit = runBlocking {
        val (local, remote) = newRoots()
        local.writeAllBytes(FsPath.of("keep/a.txt"), "alpha".toByteArray())
        remote.writeAllBytes(FsPath.of("keep/a.txt"), "alpha".toByteArray())
        val index = InMemorySyncIndex(listOf(SyncIndexEntry(FsPath.of("keep/a.txt"), SyncSide(5, 0), SyncSide(5, 0))))

        val partlyUnreadable = object : Fs by local {
            override suspend fun list(path: FsPath): List<FsStat> =
                if (path == FsPath.of("keep")) throw FsException.AccessDenied(path) else local.list(path)
        }

        val report = executor.run(pair(partlyUnreadable, remote, propagateDeletes = true), index)

        assertFalse(report.isComplete)
        assertNotNull(report.aborted)
        assertTrue(report.actions.isEmpty())
        assertEquals("alpha", String(remote.readAllBytes(FsPath.of("keep/a.txt"))))
    }

    @Test
    fun `every unreadable directory is reported, on both sides`(): Unit = runBlocking {
        val (local, remote) = newRoots()
        local.writeAllBytes(FsPath.of("one/a.txt"), "a".toByteArray())
        local.writeAllBytes(FsPath.of("two/b.txt"), "b".toByteArray())
        remote.writeAllBytes(FsPath.of("three/c.txt"), "c".toByteArray())
        val index = InMemorySyncIndex()

        val localFake = object : Fs by local {
            override suspend fun list(path: FsPath): List<FsStat> =
                if (path == FsPath.of("one")) throw FsException.AccessDenied(path) else local.list(path)
        }
        val remoteFake = object : Fs by remote {
            override suspend fun list(path: FsPath): List<FsStat> =
                if (path == FsPath.of("three")) throw FsException.AccessDenied(path) else remote.list(path)
        }

        val report = executor.run(pair(localFake, remoteFake, propagateDeletes = true), index)

        assertNotNull(report.aborted)
        assertEquals(setOf(FsPath.of("one"), FsPath.of("three")), report.failures.map { it.path }.toSet())
    }

    @Test
    fun `ask policy leaves both versions alone and reports the conflict`(): Unit = runBlocking {
        val (local, remote) = newRoots()
        val index = InMemorySyncIndex()
        local.writeAllBytes(FsPath.of("a.txt"), "base".toByteArray())
        executor.run(pair(local, remote), index)

        local.writeAllBytes(FsPath.of("a.txt"), "the local version".toByteArray())
        remote.writeAllBytes(FsPath.of("a.txt"), "the server version!".toByteArray())
        val ask = SyncPair("test", local, FsPath.Root, remote, FsPath.Root, SyncMode.TWO_WAY, false, ConflictPolicy.ASK)

        val report = executor.run(ask, index)

        assertEquals(listOf(FsPath.of("a.txt")), report.unresolved)
        assertEquals(1, report.unresolvedInfo.size)
        assertEquals(17L, report.unresolvedInfo[0].localSize)
        assertEquals(19L, report.unresolvedInfo[0].remoteSize)
        assertTrue(report.unresolvedInfo[0].localMtimeMillis > 0L)
        assertTrue(report.unresolvedInfo[0].remoteMtimeMillis > 0L)
        assertTrue(report.conflicts.isEmpty())
        assertEquals(0, report.transferredFiles)
        assertEquals("the local version", String(local.readAllBytes(FsPath.of("a.txt"))))
        assertEquals("the server version!", String(remote.readAllBytes(FsPath.of("a.txt"))))

        // asking again changes nothing
        val again = executor.run(ask, index)
        assertEquals(listOf(FsPath.of("a.txt")), again.unresolved)

        // the user picks the local copy: it overwrites the server copy and the pair converges
        executor.resolve(ask, FsPath.of("a.txt"), ConflictResolution.KEEP_LOCAL, index)
        assertEquals("the local version", String(remote.readAllBytes(FsPath.of("a.txt"))))
        val after = executor.run(ask, index)
        assertTrue("after a manual decision nothing is left, but planned ${after.actions}", after.actions.isEmpty())
    }

    @Test
    fun `a manual keep remote and keep both settle the conflict`(): Unit = runBlocking {
        val (local, remote) = newRoots()
        val index = InMemorySyncIndex()
        local.writeAllBytes(FsPath.of("a.txt"), "base".toByteArray())
        executor.run(pair(local, remote), index)
        val ask = SyncPair("test", local, FsPath.Root, remote, FsPath.Root, SyncMode.TWO_WAY, false, ConflictPolicy.ASK)

        local.writeAllBytes(FsPath.of("a.txt"), "local 2".toByteArray())
        local.setMtime(FsPath.of("a.txt"), 1_700_000_100_000L)
        remote.writeAllBytes(FsPath.of("a.txt"), "remote 2!".toByteArray())
        remote.setMtime(FsPath.of("a.txt"), 1_700_000_200_000L)
        assertEquals(listOf(FsPath.of("a.txt")), executor.run(ask, index).unresolved)
        executor.resolve(ask, FsPath.of("a.txt"), ConflictResolution.KEEP_REMOTE, index)
        assertEquals("remote 2!", String(local.readAllBytes(FsPath.of("a.txt"))))
        assertTrue(executor.run(ask, index).actions.isEmpty())

        local.writeAllBytes(FsPath.of("a.txt"), "local 3".toByteArray())
        local.setMtime(FsPath.of("a.txt"), 1_700_000_300_000L)
        remote.writeAllBytes(FsPath.of("a.txt"), "remote 3!".toByteArray())
        remote.setMtime(FsPath.of("a.txt"), 1_700_000_400_000L)
        assertEquals(listOf(FsPath.of("a.txt")), executor.run(ask, index).unresolved)
        executor.resolve(ask, FsPath.of("a.txt"), ConflictResolution.KEEP_BOTH, index)

        assertEquals("local 3", String(local.readAllBytes(FsPath.of("a.txt"))))
        assertEquals("local 3", String(remote.readAllBytes(FsPath.of("a.txt"))))
        val kept = remote.list(FsPath.Root).map { it.path.name }.single { it.contains("conflict") }
        assertEquals("remote 3!", String(remote.readAllBytes(FsPath.of(kept))))
        assertEquals("remote 3!", String(local.readAllBytes(FsPath.of(kept))))
        assertTrue(executor.run(ask, index).actions.isEmpty())
    }

    @Test
    fun `newer policy uploads a newer local edit over the server copy`(): Unit = runBlocking {
        val (local, remote) = newRoots()
        val index = InMemorySyncIndex()
        local.writeAllBytes(FsPath.of("a.txt"), "base".toByteArray())
        executor.run(pair(local, remote), index)
        val newer = SyncPair("test", local, FsPath.Root, remote, FsPath.Root, SyncMode.TWO_WAY, false, ConflictPolicy.NEWER)

        local.writeAllBytes(FsPath.of("a.txt"), "local edit".toByteArray())
        local.setMtime(FsPath.of("a.txt"), 1_700_000_100_000L)
        remote.writeAllBytes(FsPath.of("a.txt"), "server edit!!".toByteArray())
        remote.setMtime(FsPath.of("a.txt"), 1_700_000_000_000L)

        val report = executor.run(newer, index)

        assertTrue(report.isComplete)
        assertEquals(1, report.transferredFiles)
        assertEquals(listOf(FsPath.of("a.txt")), report.conflicts)
        assertTrue(report.unresolved.isEmpty())
        assertEquals("local edit", String(remote.readAllBytes(FsPath.of("a.txt"))))
        assertTrue(executor.run(newer, index).actions.isEmpty())
    }

    @Test
    fun `newer policy downloads a newer server edit, and keeps both on a tie`(): Unit = runBlocking {
        val (local, remote) = newRoots()
        val index = InMemorySyncIndex()
        local.writeAllBytes(FsPath.of("a.txt"), "base".toByteArray())
        executor.run(pair(local, remote), index)
        val newer = SyncPair("test", local, FsPath.Root, remote, FsPath.Root, SyncMode.TWO_WAY, false, ConflictPolicy.NEWER)

        local.writeAllBytes(FsPath.of("a.txt"), "local edit".toByteArray())
        local.setMtime(FsPath.of("a.txt"), 1_700_000_000_000L)
        remote.writeAllBytes(FsPath.of("a.txt"), "server edit!!".toByteArray())
        remote.setMtime(FsPath.of("a.txt"), 1_700_000_100_000L)

        val report = executor.run(newer, index)
        assertEquals(1, report.transferredFiles)
        assertEquals(listOf(FsPath.of("a.txt")), report.conflicts)
        assertEquals("server edit!!", String(local.readAllBytes(FsPath.of("a.txt"))))
        assertTrue(executor.run(newer, index).actions.isEmpty())

        // same timestamp, different content: nothing to choose by, so both are kept
        local.writeAllBytes(FsPath.of("b.txt"), "base".toByteArray())
        executor.run(newer, index)
        local.writeAllBytes(FsPath.of("b.txt"), "local b".toByteArray())
        local.setMtime(FsPath.of("b.txt"), 1_700_000_200_000L)
        remote.writeAllBytes(FsPath.of("b.txt"), "server b!".toByteArray())
        remote.setMtime(FsPath.of("b.txt"), 1_700_000_200_000L)

        val tie = executor.run(newer, index)
        assertEquals(2, tie.transferredFiles)
        assertEquals(listOf(FsPath.of("b.txt")), tie.conflicts)
        assertEquals("local b", String(local.readAllBytes(FsPath.of("b.txt"))))
        assertTrue(remote.list(FsPath.Root).any { it.path.name.startsWith("b (conflict ") })
    }

    @Test
    fun `a kept conflict copy never picks a name that already exists`(): Unit = runBlocking {
        val (local, remote) = newRoots()
        val fixed = SyncExecutor(chunkSize = 1024, clock = { 1_700_000_000_000L })
        val index = InMemorySyncIndex()
        local.writeAllBytes(FsPath.of("a.txt"), "base".toByteArray())
        fixed.run(pair(local, remote), index)

        // an older kept copy already occupies the stamp the clock hands out, on both sides
        val stale = FsPath.of("a (conflict 1700000000000).txt")
        local.writeAllBytes(stale, "older kept".toByteArray())
        remote.writeAllBytes(stale, "older kept".toByteArray())
        local.setMtime(stale, 1_600_000_000_000L)
        remote.setMtime(stale, 1_600_000_000_000L)

        local.writeAllBytes(FsPath.of("a.txt"), "the local version".toByteArray())
        remote.writeAllBytes(FsPath.of("a.txt"), "the server version!".toByteArray())

        val report = fixed.run(pair(local, remote), index)

        assertTrue(report.isComplete)
        assertEquals(listOf(FsPath.of("a.txt")), report.conflicts)
        assertEquals("older kept", String(remote.readAllBytes(stale)))
        assertEquals("the server version!", String(remote.readAllBytes(FsPath.of("a (conflict 1700000000001).txt"))))
        assertEquals("the server version!", String(local.readAllBytes(FsPath.of("a (conflict 1700000000001).txt"))))

        val after = fixed.run(pair(local, remote), index)
        assertTrue("resolution must converge, but planned ${after.actions}", after.actions.isEmpty())
    }
}

/** Counts what the engine actually read from the source side, to prove a resume was a resume. */
private class CountingFs(private val delegate: Fs) : Fs by delegate {

    var bytesRead = 0L
        private set

    override suspend fun openRead(path: FsPath, offset: Long): InputStream {
        val stream = delegate.openRead(path, offset)
        return object : FilterInputStream(stream) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, len)
                if (n > 0) bytesRead += n
                return n
            }
        }
    }
}
