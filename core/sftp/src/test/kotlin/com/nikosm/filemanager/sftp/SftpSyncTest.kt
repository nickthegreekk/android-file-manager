package com.nikosm.filemanager.sftp

import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.LocalFs
import com.nikosm.filemanager.fs.readAllBytes
import com.nikosm.filemanager.fs.writeAllBytes
import com.nikosm.filemanager.sync.InMemorySyncIndex
import com.nikosm.filemanager.sync.SyncExecutor
import com.nikosm.filemanager.sync.SyncMode
import com.nikosm.filemanager.sync.SyncPair
import kotlinx.coroutines.runBlocking
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The point of the Fs abstraction: the sync engine, written before SFTP existed, drives an SFTP
 * server with no changes at all.
 */
class SftpSyncTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: SshServer
    private var port = 0

    @Before
    fun start() {
        val root = tmp.newFolder("sftp-root").toPath()
        server = SshServer.setUpDefaultServer()
        server.port = 0
        server.keyPairProvider = SimpleGeneratorHostKeyProvider(tmp.root.toPath().resolve("hostkey.ser"))
        server.setPasswordAuthenticator { user, pass, _ -> user == "tester" && pass == "secret" }
        server.subsystemFactories = listOf(SftpSubsystemFactory())
        server.fileSystemFactory = VirtualFileSystemFactory(root)
        server.start()
        port = server.port
    }

    @After
    fun stop() {
        server.stop(true)
    }

    @Test
    fun `sync uploads over SFTP and the next run is a no-op`(): Unit = runBlocking {
        val local = LocalFs(tmp.newFolder("local").toPath())
        local.writeAllBytes(FsPath.of("a.txt"), "alpha".toByteArray())
        local.writeAllBytes(FsPath.of("dir/b.txt"), "beta".toByteArray())
        local.setMtime(FsPath.of("a.txt"), 1_700_000_000_000L)

        SftpFs(SftpTarget("127.0.0.1", "tester", port), "secret", HostKeyTrust.Promiscuous).use { remote ->
            val index = InMemorySyncIndex()
            val pair = SyncPair("sftp-test", local, FsPath.Root, remote, FsPath.Root, SyncMode.TWO_WAY)

            val first = SyncExecutor().run(pair, index)

            assertTrue(first.isComplete)
            assertEquals(2, first.transferredFiles)
            assertEquals("alpha", String(remote.readAllBytes(FsPath.of("a.txt"))))
            assertEquals("beta", String(remote.readAllBytes(FsPath.of("dir/b.txt"))))
            // SFTP v3 keeps whole seconds; the phone's side keeps its own mtime in its own row
            assertEquals(1_700_000_000_000L, remote.stat(FsPath.of("a.txt")).mtimeMillis)

            val second = SyncExecutor().run(pair, index)

            assertTrue("converged pair must plan nothing, planned ${second.actions}", second.actions.isEmpty())
        }
    }

    @Test
    fun `a change made on the server is pulled back`(): Unit = runBlocking {
        val local = LocalFs(tmp.newFolder("local").toPath())
        local.writeAllBytes(FsPath.of("a.txt"), "one".toByteArray())

        SftpFs(SftpTarget("127.0.0.1", "tester", port), "secret", HostKeyTrust.Promiscuous).use { remote ->
            val index = InMemorySyncIndex()
            val pair = SyncPair("sftp-test", local, FsPath.Root, remote, FsPath.Root, SyncMode.TWO_WAY)
            SyncExecutor().run(pair, index)

            remote.writeAllBytes(FsPath.of("notes.txt"), "written on the server".toByteArray())
            val report = SyncExecutor().run(pair, index)

            assertEquals(1, report.transferredFiles)
            assertEquals("written on the server", String(local.readAllBytes(FsPath.of("notes.txt"))))
        }
    }
}
