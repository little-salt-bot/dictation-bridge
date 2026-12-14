package com.nacly.handset.bridge

import kotlin.math.min

/**
 * Framing for the manager service, in one place so the wire format has a single
 * home. Pure Kotlin: no Android, no Bluetooth, so it is covered by a JVM test
 * against the same corpus the firmware codec is tested with.
 *
 * Mirrors PROTOCOL.md section 0x09 STREAM.
 */
object BridgeCodec {

    /** One decoded manager frame. */
    data class Decoded(val seq: Int, val status: Byte, val data: ByteArray)

    /**
     * Split [text] into chunks of at most [max] UTF-8 bytes, never cutting a
     * character in half. A chunk ends after a complete character because a
     * continuation byte never starts a new one.
     */
    fun chunks(text: String, max: Int = Protocol.CHUNK_MAX): List<ByteArray> {
        require(max > 0) { "chunk size must be positive" }
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) return emptyList()

        val out = ArrayList<ByteArray>()
        var start = 0
        while (start < bytes.size) {
            var end = min(start + max, bytes.size)
            if (end < bytes.size) {
                // Walk back over continuation bytes (10xxxxxx).
                while (end > start && (bytes[end].toInt() and 0xC0) == 0x80) end--
            }
            out.add(bytes.copyOfRange(start, end))
            start = end
        }
        return out
    }

    /** `09 [seq] [len] [data]` */
    fun streamFrame(seq: Int, chunk: ByteArray): ByteArray =
        byteArrayOf(Protocol.OP_STREAM, seq.toByte(), chunk.size.toByte()) + chunk

    /** `[op] [seq] [status]` */
    fun statusFrame(op: Byte, seq: Byte, status: Byte): ByteArray =
        byteArrayOf(op, seq, status)

    /**
     * Decode a write the way the firmware does. Same rules as
     * `bridge_decode_stream()` in zmk/src/protocol.c.
     */
    fun decodeStream(frame: ByteArray): Decoded {
        if (frame.size < 3) return Decoded(0, Protocol.STATUS_BAD_LEN, ByteArray(0))
        val seq = frame[1].toInt() and 0xFF
        if (frame[0] != Protocol.OP_STREAM) {
            return Decoded(seq, Protocol.STATUS_UNKNOWN, ByteArray(0))
        }
        val declared = frame[2].toInt() and 0xFF
        if (declared > Protocol.CHUNK_MAX || frame.size != declared + 3) {
            return Decoded(seq, Protocol.STATUS_BAD_LEN, ByteArray(0))
        }
        return Decoded(seq, Protocol.STATUS_OK, frame.copyOfRange(3, frame.size))
    }

    /** True when [reply] is the ACK for [seq] and it reports success. */
    fun isAckOk(reply: ByteArray?, seq: Int): Boolean =
        reply != null &&
            reply.size >= 3 &&
            reply[0] == Protocol.OP_STREAM &&
            reply[1] == seq.toByte() &&
            reply[2] == Protocol.STATUS_OK
}
