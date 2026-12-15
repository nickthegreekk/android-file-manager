package com.nikosm.filemanager.sftp

import com.nikosm.filemanager.fs.FsException
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.WriteMode
import com.nikosm.filemanager.fs.readAllBytes
import com.nikosm.filemanager.fs.writeAllBytes
import kotlinx.coroutines.runBlocking
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * SftpFs against a real SFTP server, running in-process: Apache MINA sshd on 127.0.0.1, rooted at a
 * temp directory. No network beyond loopback, no external sshd to configure.
 */
class SftpFsTest {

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

    private fun newFs() = SftpFs(SftpTarget("127.0.0.1", "tester", port), "secret", HostKeyTrust.Promiscuous)

    @Test
    fun `write then read roundtrip creates parent directories`(): Unit = runBlocking {
        newFs().use { fs ->
            val text = "héllo sftp\n"
            fs.writeAllBytes(FsPath.of("a/b/hello.txt"), text.toByteArray())

            assertEquals(text, String(fs.readAllBytes(FsPath.of("a/b/hello.txt"))))
            val stat = fs.stat(FsPath.of("a/b/hello.txt"))
            assertFalse(stat.isDirectory)
            assertEquals(text.toByteArray().size.toLong(), stat.size)
            assertTrue(stat.mtimeMillis > 0L)
            assertEquals("SFTP v3 timestamps are whole seconds", 0L, stat.mtimeMillis % 1000L)
        }
    }

    @Test
    fun `list puts directories first, then names case-insensitively`(): Unit = runBlocking {
        newFs().use { fs ->
            fs.createDirectory(FsPath.of("dir"))
            fs.writeAllBytes(FsPath.of("b.txt"), ByteArray(0))
            fs.writeAllBytes(FsPath.of("A.txt"), ByteArray(0))

            assertEquals(listOf("dir", "A.txt", "b.txt"), fs.list(FsPath.Root).map { it.path.name })
        }
    }

    @Test
    fun `offset read resumes mid-file`(): Unit = runBlocking {
        newFs().use { fs ->
            fs.writeAllBytes(FsPath.of("x.bin"), "0123456789".toByteArray())

            assertEquals("456789", String(fs.openRead(FsPath.of("x.bin"), offset = 4).use { it.readBytes() }))
        }
    }

    @Test
    fun `resume write overwrites from the offset and keeps the prefix`(): Unit = runBlocking {
        newFs().use { fs ->
            val p = FsPath.of("r.bin")
            fs.writeAllBytes(p, "0123456789".toByteArray())

            fs.openWrite(p, WriteMode.Resume(4)).use { it.write("AB".toByteArray()) }

            assertEquals("0123AB6789", String(fs.readAllBytes(p)))
        }
    }

    @Test
    fun `resume past the end is refused`(): Unit = runBlocking {
        newFs().use { fs ->
            val p = FsPath.of("short.bin")
            fs.writeAllBytes(p, "0123".toByteArray())

            assertThrows(FsException.Other::class.java) {
                runBlocking { fs.openWrite(p, WriteMode.Resume(10)).close() }
            }
        }
    }

    @Test
    fun `rename moves and refuses to overwrite unless asked`(): Unit = runBlocking {
        newFs().use { fs ->
            fs.writeAllBytes(FsPath.of("one.txt"), "1".toByteArray())
            fs.writeAllBytes(FsPath.of("two.txt"), "2".toByteArray())

            fs.rename(FsPath.of("one.txt"), FsPath.of("three.txt"))
            assertEquals("1", String(fs.readAllBytes(FsPath.of("three.txt"))))

            assertThrows(FsException.Other::class.java) {
                runBlocking { fs.rename(FsPath.of("three.txt"), FsPath.of("two.txt")) }
            }
            fs.rename(FsPath.of("three.txt"), FsPath.of("two.txt"), replace = true)
            assertEquals("1", String(fs.readAllBytes(FsPath.of("two.txt"))))
        }
    }

    @Test
    fun `delete recursive removes the tree`(): Unit = runBlocking {
        newFs().use { fs ->
            fs.writeAllBytes(FsPath.of("d/e/f.txt"), "x".toByteArray())

            fs.delete(FsPath.of("d"), recursive = true)

            assertThrows(FsException.NotFound::class.java) {
                runBlocking { fs.stat(FsPath.of("d")) }
            }
        }
    }

    @Test
    fun `stat of a missing path is NotFound`(): Unit = runBlocking {
        newFs().use { fs ->
            assertThrows(FsException.NotFound::class.java) {
                runBlocking { fs.stat(FsPath.of("nope")) }
            }
        }
    }

    @Test
    fun `setMtime is observable to the second and sub-second part is dropped`(): Unit = runBlocking {
        newFs().use { fs ->
            val p = FsPath.of("t.txt")
            fs.writeAllBytes(p, "x".toByteArray())
            val stamp = 1_600_000_000_000L

            fs.setMtime(p, stamp + 456)

            assertEquals(stamp, fs.stat(p).mtimeMillis)
        }
    }

    @Test
    fun `host keys go through the trust callback and a refusal fails the connection`(): Unit = runBlocking {
        val seen = java.util.Collections.synchronizedList(ArrayList<java.security.PublicKey>())
        val accept = HostKeyTrust { _, _, key -> seen.add(key); true }
        SftpFs(SftpTarget("127.0.0.1", "tester", port), "secret", accept).use { fs -> fs.list(FsPath.Root) }
        SftpFs(SftpTarget("127.0.0.1", "tester", port), "secret", accept).use { fs -> fs.list(FsPath.Root) }
        org.junit.Assert.assertTrue("the server key should be reported on every handshake", seen.size >= 2)
        org.junit.Assert.assertEquals("same server, same key", 1, seen.distinct().size)

        val reject = HostKeyTrust { _, _, _ -> false }
        assertThrows(com.nikosm.filemanager.fs.FsException.Other::class.java) {
            runBlocking {
                SftpFs(SftpTarget("127.0.0.1", "tester", port), "secret", reject).use { fs -> fs.list(FsPath.Root) }
            }
        }
    }
}
