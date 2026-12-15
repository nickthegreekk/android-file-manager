package com.nikosm.filemanager.smb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class SmbSharesTest {

    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { i -> s.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    private fun hexOf(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    // Captured against Samba 4.22.11 (standalone server, shares share1, share2, myshare3, IPC$) with
    // an impacket client on 2026-12-15. These are the exact PDUs sent and received on the wire.
    private val bindSent = "05000b03100000004800000001000000b810b810000000000100000000000100c84f324b7016d30112785a47bf6ee18803000000045d888aeb1cc9119fe808002b10486002000000"
    private val bindAck = "05000c03100000004400000001000000b810b81057a000000d005c706970655c73727673766300000100000000000000045d888aeb1cc9119fe808002b10486002000000"
    private val enumSent = "05000003100000003c000000010000002400000000000f00000000000100000001000000f48d00000000000000000000ffffffff1508000000000000"
    private val enumResponse = "0500020310000000a8010000010000009001000000000000010000000100000008000200040000000c0002000400000010000200000000001400020018000200000000001c00020020000200000000002400020028000200030000802c0002000700000000000000070000007300680061007200650031000000000001000000000000000100000000000000070000000000000007000000730068006100720065003200000000000d000000000000000d0000007300650063006f006e006400200073006800610072006500000000000900000000000000090000006d00790073006800610072006500330000000000010000000000000001000000000000000500000000000000050000004900500043002400000000003a000000000000003a0000004900500043002000530065007200760069006300650020002800530061006d0062006100200034002e00320032002e00310031002d00440065006200690061006e002d0034002e00320032002e00310031002b0064006600730067002d0030002b0064006500620031003300750032002900000004000000300002000000000000000000"

    @Test
    fun `bind pdu matches the captured Samba exchange`() {
        assertEquals(bindSent, hexOf(buildBindPdu(1)))
    }

    @Test
    fun `share enum request differs from the capture only in the pointer ids`() {
        // The capture used the pointer referents f48d0000 (container) and 15080000 (ResumeHandle);
        // every other byte of the 60-byte PDU must be identical.
        val ours = hexOf(buildShareEnumRequest(1, containerRef = 0x00008df4, resumeRef = 0x00000815))
        assertEquals(enumSent, ours)
    }

    @Test
    fun `bind ack is accepted`() {
        checkBindAck(hex(bindAck))
    }

    @Test
    fun `bind nak and refused result are reported`() {
        val nak = hex(bindAck); nak[2] = 0x0D
        assertThrows(SmbSharesException::class.java) { checkBindAck(nak) }
        val refused = hex(bindAck); refused[44] = 2
        assertThrows(SmbSharesException::class.java) { checkBindAck(refused) }
    }

    @Test
    fun `parses the captured share list`() {
        val shares = parseShareEnumResponse(hex(enumResponse))
        assertEquals(4, shares.size)
        assertEquals(SmbShare("share1", 0, ""), shares[0])
        assertEquals(SmbShare("share2", 0, "second share"), shares[1])
        assertEquals(SmbShare("myshare3", 0, ""), shares[2])
        assertEquals("IPC$", shares[3].name)
        assertEquals(0x80000003.toInt(), shares[3].type)
        assertEquals("IPC Service (Samba 4.22.11-Debian-4.22.11+dfsg-0+deb13u2)", shares[3].remark)
        println("SHARES: " + shares.joinToString(" | ") { "${it.name} type=${it.type} remark=${it.remark}" })
    }

    @Test
    fun `share flags separate disk shares from pipes and hidden shares`() {
        val disk = SmbShare("share1", 0, "")
        assertTrue(disk.isDisk)
        assertFalse(disk.isHidden)
        val ipc = SmbShare("IPC$", 0x80000003.toInt(), "")
        assertFalse(ipc.isDisk)
        assertTrue(ipc.isHidden)
        val hiddenDisk = SmbShare("secret$", 0x80000000.toInt(), "")
        assertTrue(hiddenDisk.isDisk)
        assertTrue(hiddenDisk.isHidden)
    }
}
