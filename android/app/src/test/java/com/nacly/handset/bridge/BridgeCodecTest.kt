package com.nacly.handset.bridge

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the wire format against the same corpus the firmware codec is tested
 * with: tests/vectors.txt at the repo root. Gradle runs unit tests with the
 * module directory as the working directory, so the path is stable.
 */
class BridgeCodecTest {

    private fun vectors(): List<Triple<ByteArray, ByteArray, String>> {
        val path = File("../../tests/vectors.txt")
        assertTrue("corpus missing at ${path.absolutePath}", path.isFile)
        return path.readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { line ->
                val (frameHex, ackHex, text) = line.split("|")
                Triple(frameHex.hexToBytes(), ackHex.hexToBytes(), text)
            }
    }

    @Test
    fun `every corpus frame decodes the way the firmware decodes it`() {
        for ((frame, wantAck, wantText) in vectors()) {
            val decoded = BridgeCodec.decodeStream(frame)
            val ack = BridgeCodec.statusFrame(frame[0], frame[1], decoded.status)
            assertEquals(
                "ack for ${frame.hex()}",
                wantAck.hex(),
                ack.hex()
            )
            if (decoded.status == Protocol.STATUS_OK) {
                assertEquals("text for ${frame.hex()}", wantText, decoded.data.toString(Charsets.UTF_8))
            }
        }
    }

    @Test
    fun `a stream frame matches the documented layout`() {
        val frame = BridgeCodec.streamFrame(0, "hi".toByteArray())
        assertEquals("0900026869", frame.hex())
    }

    @Test
    fun `chunks never split a multi byte character`() {
        val text = "\u2603\u2603\u2603" // three 3-byte snowmen
        val chunks = BridgeCodec.chunks(text, max = 4)
        assertEquals(listOf(3, 3, 3), chunks.map { it.size })
        assertEquals(text, chunks.joinToString("") { it.toString(Charsets.UTF_8) })
    }

    @Test
    fun `default chunking keeps every frame inside one ATT write`() {
        // 59 data bytes + 3 header bytes = 62, the ATT payload the firmware accepts.
        val text = "The quick brown fox jumps over the lazy dog, twice over. ".repeat(10)
        val chunks = BridgeCodec.chunks(text)
        assertTrue("expected several chunks", chunks.size > 1)
        for (chunk in chunks) {
            assertTrue("chunk of ${chunk.size} bytes", chunk.size <= Protocol.CHUNK_MAX)
        }
        assertEquals(text, chunks.joinToString("") { it.toString(Charsets.UTF_8) })
    }

    @Test
    fun `one frame of the largest size fits a single write`() {
        val frame = BridgeCodec.streamFrame(0, ByteArray(Protocol.CHUNK_MAX))
        assertEquals(62, frame.size)
        assertEquals(Protocol.STATUS_OK, BridgeCodec.decodeStream(frame).status)
    }

    @Test
    fun `empty text produces no chunks`() {
        assertTrue(BridgeCodec.chunks("").isEmpty())
    }

    @Test
    fun `ack check rejects a wrong sequence and a busy status`() {
        assertTrue(BridgeCodec.isAckOk(byteArrayOf(0x09, 2, 0x00), 2))
        assertFalse(BridgeCodec.isAckOk(byteArrayOf(0x09, 3, 0x00), 2))
        assertFalse(BridgeCodec.isAckOk(byteArrayOf(0x09, 2, 0x04), 2))
        assertFalse(BridgeCodec.isAckOk(null, 2))
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private fun String.hexToBytes(): ByteArray =
        chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
