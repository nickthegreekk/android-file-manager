package com.nikosm.filemanager.sftp

import net.schmizz.sshj.SSHClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class SftpKeyTest {
    @Test
    fun generateRoundTrip() {
        val g = SftpKey.generateEd25519("nikosm@phone")
        assertTrue(g.privatePem.contains("BEGIN OPENSSH PRIVATE KEY"))
        assertTrue(g.privatePem.contains("END OPENSSH PRIVATE KEY"))
        assertTrue(g.publicLine.startsWith("ssh-ed25519 "))
        val p = SftpKey.parsePrivate(g.privatePem)
        assertEquals(32, p.publicKey.size)
        assertEquals(32, p.seed.size)
        assertEquals("nikosm@phone", p.comment)
        assertEquals(SftpKey.publicLine(p.publicKey, p.comment), g.publicLine)
    }

    @Test
    fun importedKeyNormalises() {
        val g = SftpKey.generateEd25519("x")
        val p = SftpKey.parsePrivate(g.privatePem)
        val pem2 = SftpKey.encodePrivate(p.seed, p.publicKey, p.comment)
        val p2 = SftpKey.parsePrivate(pem2)
        assertArrayEquals(p.publicKey, p2.publicKey)
        assertArrayEquals(p.seed, p2.seed)
        assertEquals(g.publicLine, SftpKey.publicLine(p2.publicKey, p2.comment))
    }

    @Test
    fun sshjLoadsGeneratedKey() {
        val g = SftpKey.generateEd25519("t")
        val f = File.createTempFile("fmkey", ".pem")
        try {
            f.writeText(g.privatePem)
            val ssh = SSHClient()
            val kp = ssh.loadKeys(f.absolutePath)
            assertNotNull(kp)
            assertNotNull(kp.public)
            assertNotNull(kp.private)
        } finally {
            f.delete()
        }
    }

    @Test
    fun rejectsGarbage() {
        val bad = listOf("", "hello", "-----BEGIN OPENSSH PRIVATE KEY-----\nAAAA\n-----END OPENSSH PRIVATE KEY-----")
        for (b in bad) {
            try {
                SftpKey.parsePrivate(b)
                fail("should reject: " + b)
            } catch (e: SftpKey.BadKey) {
            }
        }
    }

    @Test
    fun rejectsTamperedKey() {
        val g = SftpKey.generateEd25519("t")
        val p = SftpKey.parsePrivate(g.privatePem)
        val other = SftpKey.generateEd25519("t")
        val q = SftpKey.parsePrivate(other.privatePem)
        val pem = SftpKey.encodePrivate(p.seed, q.publicKey, "")
        try {
            SftpKey.parsePrivate(pem)
            fail("mismatched seed/public must be rejected")
        } catch (e: SftpKey.BadKey) {
        }
    }
}
