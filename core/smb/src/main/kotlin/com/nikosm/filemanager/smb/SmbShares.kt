package com.nikosm.filemanager.smb

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ImpersonationLevel
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.PipeShare

/** One share as the server's share list (SRVSVC NetShareEnum level 1) reports it. */
data class SmbShare(val name: String, val type: Int, val remark: String) {
    /** STYPE_DISKTREE (0): a normal file share; pipes, printers and devices are not browsable. */
    val isDisk: Boolean get() = (type and 0xFF) == 0

    /** STYPE_SPECIAL: a hidden / administrative share (usually ends with $). */
    val isHidden: Boolean get() = type < 0
}

class SmbSharesException(message: String) : Exception(message)

/**
 * Asks an SMB server which shares it offers, so adding a storage does not require knowing the
 * share name in advance.
 *
 * smbj has no share enumeration, so this speaks the DCE/RPC call behind "net view" itself: open
 * the IPC$ pipe share, open the \\srvsvc named pipe, BIND the SRVSVC interface (NDR32) and send
 * NetrShareEnum level 1 (opnum 15). The wire format was checked against captured Samba 4.22 PDUs
 * (see SmbSharesTest).
 */
object SmbShares {

    /**
     * Lists the shares of [target]'s server (disk shares, IPC$, hidden shares — the caller filters
     * with [SmbShare.isDisk] / [SmbShare.isHidden]). Blocks: call from a worker thread. Throws on
     * connection, authentication or protocol errors.
     */
    fun list(target: SmbTarget, password: String): List<SmbShare> {
        SMBClient().use { client ->
            val connection = client.connect(target.host, target.port)
            val session = connection.authenticate(
                AuthenticationContext(target.username, password.toCharArray(), target.domain),
            )
            val ipc = session.connectShare("IPC$")
            try {
                val pipeShare = ipc as? PipeShare
                    ?: throw SmbSharesException("IPC\$ is not a named-pipe share")
                val pipe = pipeShare.open(
                    "srvsvc",
                    SMB2ImpersonationLevel.Impersonation,
                    setOf(AccessMask.FILE_READ_DATA, AccessMask.FILE_WRITE_DATA),
                    emptySet(),
                    setOf(SMB2ShareAccess.FILE_SHARE_READ, SMB2ShareAccess.FILE_SHARE_WRITE),
                    SMB2CreateDisposition.FILE_OPEN,
                    emptySet(),
                )
                try {
                    checkBindAck(pipe.transact(buildBindPdu(RPC_CALL_ID_BIND)))
                    return parseShareEnumResponse(pipe.transact(buildShareEnumRequest(RPC_CALL_ID_ENUM)))
                } finally {
                    runCatching { pipe.close() }
                }
            } finally {
                runCatching { ipc.close() }
            }
        }
    }
}

internal const val RPC_CALL_ID_BIND = 1
internal const val RPC_CALL_ID_ENUM = 2
private const val PTYPE_REQUEST = 0x00
private const val PTYPE_RESPONSE = 0x02
private const val PTYPE_FAULT = 0x03
private const val PTYPE_BIND = 0x0B
private const val PTYPE_BIND_ACK = 0x0C
private const val PTYPE_BIND_NAK = 0x0D
private const val PFC_FIRST_FRAG = 0x01
private const val PFC_LAST_FRAG = 0x02
private const val OP_NUM_NET_SHARE_ENUM = 15

private fun hex(s: String): ByteArray {
    require(s.length % 2 == 0)
    return ByteArray(s.length / 2) { i -> s.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}

private fun u16le(buf: ByteArray, off: Int): Int =
    (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8)

private fun u32le(buf: ByteArray, off: Int): Int =
    (buf[off].toInt() and 0xFF) or
        ((buf[off + 1].toInt() and 0xFF) shl 8) or
        ((buf[off + 2].toInt() and 0xFF) shl 16) or
        ((buf[off + 3].toInt() and 0xFF) shl 24)

private fun putU16(buf: ByteArray, off: Int, v: Int) {
    buf[off] = (v and 0xFF).toByte()
    buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
}

private fun putU32(buf: ByteArray, off: Int, v: Int) {
    buf[off] = (v and 0xFF).toByte()
    buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
    buf[off + 2] = ((v ushr 16) and 0xFF).toByte()
    buf[off + 3] = ((v ushr 24) and 0xFF).toByte()
}

/** Connection-oriented DCE/RPC common header (little-endian, single fragment). */
private fun pduHeader(ptype: Int, bodyLen: Int, callId: Int): ByteArray {
    val b = ByteArray(16)
    b[0] = 5
    b[1] = 0
    b[2] = ptype.toByte()
    b[3] = (PFC_FIRST_FRAG or PFC_LAST_FRAG).toByte()
    b[4] = 0x10 // data representation: little-endian, ASCII, IEEE
    putU16(b, 8, 16 + bodyLen)
    putU32(b, 12, callId)
    return b
}

/** BIND PDU for SRVSVC (4b324fc8-1670-01d3-1278-5a47bf6ee188 v3.0), NDR32 transfer syntax. */
internal fun buildBindPdu(callId: Int): ByteArray {
    val body = ByteArray(56)
    putU16(body, 0, 4280) // max xmit frag
    putU16(body, 2, 4280) // max recv frag
    // assoc_group (0) at 4..7
    body[8] = 1 // p_context_elem count
    // reserved 9..11
    putU16(body, 12, 0) // context id
    body[14] = 1 // transfer syntax count
    hex("c84f324b7016d30112785a47bf6ee18803000000").copyInto(body, 16) // abstract syntax + version 3.0
    hex("045d888aeb1cc9119fe808002b10486002000000").copyInto(body, 36) // NDR + version 2.0
    return pduHeader(PTYPE_BIND, body.size, callId) + body
}

/** REQUEST PDU for NetrShareEnum level 1 with a null server name (the local server). */
internal fun buildShareEnumRequest(callId: Int, containerRef: Int = 0x00020008, resumeRef: Int = 0x0002000C): ByteArray {
    val stub = ByteArray(36)
    putU32(stub, 0, 0) // ServerName: NULL
    putU32(stub, 4, 1) // Level 1
    putU32(stub, 8, 1) // union discriminant
    putU32(stub, 12, containerRef) // pointer to SHARE_INFO_1_CONTAINER
    putU32(stub, 16, 0) // EntriesRead
    putU32(stub, 20, 0) // Buffer: NULL
    putU32(stub, 24, -1) // PreferedMaximumLength = 0xffffffff
    putU32(stub, 28, resumeRef) // ResumeHandle pointer
    putU32(stub, 32, 0) // ResumeHandle value
    val reqHeader = ByteArray(8)
    putU32(reqHeader, 0, stub.size) // alloc_hint
    putU16(reqHeader, 4, 0) // context id
    putU16(reqHeader, 6, OP_NUM_NET_SHARE_ENUM)
    return pduHeader(PTYPE_REQUEST, reqHeader.size + stub.size, callId) + reqHeader + stub
}

/** Checks a BIND_ACK: calls the protocol a failure unless the context was accepted. */
internal fun checkBindAck(pdu: ByteArray) {
    if (pdu.size < 26 || pdu[0].toInt() != 5) throw SmbSharesException("short or invalid RPC bind reply")
    val ptype = pdu[2].toInt() and 0xFF
    if (ptype == PTYPE_BIND_NAK) throw SmbSharesException("the server rejected the RPC bind")
    if (ptype != PTYPE_BIND_ACK) throw SmbSharesException("unexpected RPC reply type $ptype to bind")
    val fragLen = u16le(pdu, 8)
    if (fragLen > pdu.size) throw SmbSharesException("truncated RPC bind reply")
    val secLen = u16le(pdu, 24)
    var p = (26 + secLen + 3) and 3.inv()
    if (p + 4 > fragLen) throw SmbSharesException("truncated RPC bind reply")
    val nResults = pdu[p].toInt() and 0xFF
    p += 4
    if (nResults < 1 || p + 2 > fragLen) throw SmbSharesException("RPC bind reply has no result")
    val result = u16le(pdu, p)
    if (result != 0) throw SmbSharesException("the server refused the SRVSVC interface (result $result)")
}

/** Parses a DCE/RPC response PDU carrying NetrShareEnum level 1. */
internal fun parseShareEnumResponse(pdu: ByteArray): List<SmbShare> {
    if (pdu.size < 24 || pdu[0].toInt() != 5) throw SmbSharesException("short or invalid RPC reply")
    val ptype = pdu[2].toInt() and 0xFF
    if (ptype == PTYPE_FAULT) {
        val status = if (pdu.size >= 20) u32le(pdu, 16) else 0
        throw SmbSharesException("RPC fault 0x%08x".format(status))
    }
    if (ptype != PTYPE_RESPONSE) throw SmbSharesException("unexpected RPC reply type $ptype")
    val fragLen = u16le(pdu, 8)
    if (fragLen < 24 || fragLen > pdu.size) throw SmbSharesException("truncated RPC reply")
    val flags = pdu[3].toInt() and 0xFF
    if (flags and PFC_LAST_FRAG == 0) throw SmbSharesException("the share list reply is unexpectedly fragmented")
    return parseShareEnumStub(pdu.copyOfRange(24, fragLen))
}

/** Parses the NetrShareEnumResponse stub: InfoStruct level 1, the deferred strings, then TotalEntries/ResumeHandle/ErrorCode. */
internal fun parseShareEnumStub(stub: ByteArray): List<SmbShare> {
    var p = 0
    fun need(n: Int) {
        if (p + n > stub.size) throw SmbSharesException("truncated share list")
    }
    fun u32(): Int {
        need(4)
        val v = u32le(stub, p)
        p += 4
        return v
    }
    fun align4() {
        p = (p + 3) and 3.inv()
    }

    val level = u32()
    if (level != 1) throw SmbSharesException("unexpected share list level $level")
    val tag = u32()
    if (tag != 1) throw SmbSharesException("unexpected share list discriminator $tag")
    val containerRef = u32()
    val out = ArrayList<SmbShare>()
    if (containerRef != 0) {
        val entries = u32()
        val bufferRef = u32()
        if (bufferRef != 0 && entries > 0) {
            if (entries > 100_000) throw SmbSharesException("implausible share count $entries")
            u32() // conformant array max_count
            val netRefs = IntArray(entries)
            val types = IntArray(entries)
            val remarkRefs = IntArray(entries)
            for (i in 0 until entries) {
                netRefs[i] = u32()
                types[i] = u32()
                remarkRefs[i] = u32()
            }
            fun readStr(ref: Int): String {
                if (ref == 0) return ""
                u32() // max_count
                val offset = u32()
                val actual = u32()
                if (offset != 0 || actual < 0 || actual > 65536) throw SmbSharesException("bad string in share list")
                need(actual * 2)
                val s = String(stub, p, actual * 2, Charsets.UTF_16LE)
                p += actual * 2
                align4()
                return s.trimEnd('\u0000')
            }
            for (i in 0 until entries) {
                val name = readStr(netRefs[i])
                val remark = readStr(remarkRefs[i])
                out += SmbShare(name, types[i], remark)
            }
        }
    }
    u32() // TotalEntries
    val resumeRef = u32()
    if (resumeRef != 0) u32() // ResumeHandle value
    val error = u32()
    if (error != 0) throw SmbSharesException("NetShareEnum failed (status 0x%08x)".format(error))
    return out
}
