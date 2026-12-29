package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.FrameTransport
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.bytes64
import com.kevinzonda.paseo.core.network.json
import kotlin.random.Random
import kotlinx.coroutines.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class FrameTransportTest {
    private fun features(chunks: Boolean = true, codec: String = "deflate-raw") =
        json("binaryChunkingV1" to chunks, "frameCodecs" to JSONArray().put("other").put(codec))

    private suspend fun FrameTransport.encode(binary: Boolean, data: ByteArray): List<Pair<Boolean, ByteArray>> {
        val sent = mutableListOf<Pair<Boolean, ByteArray>>()
        send(binary, data) { b, payload -> sent.add(b to payload) }
        return sent
    }

    @Test
    fun legacyAndUnknownCodecStayRaw() = runBlocking {
        val transport = FrameTransport(frameBytes = 16)
        val data = ByteArray(4096)
        val raw = transport.encode(false, data).single()
        assertFalse(raw.first)
        assertSame(data, raw.second)
        transport.negotiate(features(false, "gzip"))
        assertSame(data, transport.encode(true, data).single().second)
        transport.negotiate(features(chunks = false))
        val compressed = transport.encode(true, data).single()
        assertTrue(compressed.first)
        assertArrayEquals(byteArrayOf(0x31, 1, 1, 7), compressed.second.take(4).toByteArray())
        assertArrayEquals(data, transport.receive(compressed)!!.second)
        transport.negotiate(Json())
        assertThrows(IllegalArgumentException::class.java) { transport.receive(compressed) }
        Unit
    }

    @Test
    fun utf8SplitsOnlyAtTheByteLevel() = runBlocking {
        val transport = FrameTransport(frameBytes = 8)
        transport.negotiate(features(codec = "unknown"))
        val data = "你好世界".toByteArray()
        val frames = transport.encode(false, data)
        assertEquals(listOf(1, 0, 2), frames.map { it.second[3].toInt() })
        assertTrue(frames.all { it.first && it.second.size == 8 && it.second[2].toInt() == 0 })
        val (binary, decoded) = frames.mapNotNull(transport::receive).single()
        assertFalse(binary)
        assertArrayEquals(data, decoded)
        assertFalse(transport.encode(false, ByteArray(8)).single().first)
    }

    @Test
    fun readsNodeRawDeflateAndEmitsChunkedEncodedBinary() = runBlocking {
        val transport = FrameTransport(frameBytes = 12)
        transport.negotiate(features())
        // Node zlib.deflateRawSync(Buffer.from("你好！".repeat(180))).
        val raw = "你好！".repeat(180).toByteArray()
        val node = byteArrayOf(0x31, 1, 0, 7) + "e7J3wdOle9/vaXwyyhhljDJGGaOMUQZlDAA=".bytes64()
        val text = transport.receive(true to node)!!
        assertFalse(text.first)
        assertArrayEquals(raw, text.second)
        val frames = transport.encode(true, raw)
        assertTrue(frames.size >= 3)
        assertEquals(5, frames.first().second[3].toInt())
        assertEquals(4, frames[1].second[3].toInt())
        assertEquals(6, frames.last().second[3].toInt())
        val decoded = frames.mapNotNull(transport::receive).single()
        assertTrue(decoded.first)
        assertArrayEquals(raw, decoded.second)
    }

    @Test
    fun onlyCompressIfLargeEnoughAndSmallerWithHeader() = runBlocking {
        val transport = FrameTransport()
        transport.negotiate(features())
        val random = Random(7).nextBytes(1024)
        assertSame(random, transport.encode(true, random).single().second)
        assertFalse(transport.encode(false, ByteArray(1023)).single().first)
        assertTrue(transport.encode(false, ByteArray(1024)).single().first)
    }

    @Test
    fun rejectMalformedFramesInterleavingAndInflationBeyondLimit() {
        fun chunk(flags: Int, kind: Int = 0) = true to byteArrayOf(0x31, 1, kind.toByte(), flags.toByte(), 0)
        fun rejects(vararg frames: Pair<Boolean, ByteArray>, caps: Json = features()) {
            val transport = FrameTransport(maxBytes = 64)
            transport.negotiate(caps)
            assertThrows(Exception::class.java) { frames.forEach { transport.receive(it) } }
        }
        rejects(chunk(1), caps = Json())
        rejects(chunk(5), caps = features(chunks = false))
        rejects(chunk(7), caps = features(codec = "unknown"))
        rejects(chunk(7)) // Truncated raw DEFLATE
        rejects(true to byteArrayOf(0x31, 1, 0, 3))
        rejects(true to byteArrayOf(0x31, 2, 0, 3, 1))
        rejects(chunk(11))
        rejects(chunk(3, 2))
        rejects(chunk(2))
        rejects(chunk(1), chunk(1))
        rejects(chunk(1), chunk(2, 1))
        rejects(chunk(1), chunk(6))
        rejects(chunk(1), false to "{}".toByteArray())
        rejects(chunk(1), true to byteArrayOf(1, 1))
        rejects(chunk(1), true to (byteArrayOf(0x31, 1, 0, 2) + ByteArray(64)))
        rejects(true to (byteArrayOf(0x31, 1, 0, 7) + "e7J3wdOle9/vaXwyyhhljDJGGaOMUQZlDAA=".bytes64()))
        val transport = FrameTransport()
        transport.negotiate(features())
        transport.receive(chunk(1))
        assertThrows(IllegalArgumentException::class.java) { transport.receiveText("{}") }
    }

    @Test
    fun observeOnlyACompleteLogicalWriteAndIsolateObserverErrors() = runBlocking {
        val transport = FrameTransport(frameBytes = 8)
        transport.negotiate(features())
        var frames = 0
        val writtenAt = mutableListOf<Int>()
        transport.enqueue(false, ByteArray(12)) { writtenAt.add(frames); error("observer") }
        transport.enqueue(false, ByteArray(4)) { writtenAt.add(frames) }
        transport.enqueue(false, ByteArray(4)) { writtenAt.add(frames) }
        assertTrue(writtenAt.isEmpty())
        val failure = runCatching {
            transport.pump { _, _ -> if (++frames == 5) error("broken socket") }
        }.exceptionOrNull()
        assertEquals("broken socket", failure?.message)
        assertEquals(listOf(3, 4), writtenAt)
        assertEquals(0L, transport.queuedBytes)
        transport.close()
    }

    @Test
    fun boundedQueuePreservesLogicalOrderAcrossSuspendingWrites() = runBlocking {
        val transport = FrameTransport(frameBytes = 8, maxBytes = 32)
        transport.negotiate(features())
        transport.enqueue(false, ByteArray(20))
        transport.enqueue(true, ByteArray(12))
        assertThrows(IllegalStateException::class.java) { transport.enqueue(true, ByteArray(1)) }
        assertEquals(32L, transport.queuedBytes)
        val received = mutableListOf<Boolean>()
        val writer = launch {
            transport.pump { binary, data ->
                yield()
                transport.receive(binary to data)?.let { received.add(it.first) }
            }
        }
        withTimeout(2000) { while (transport.queuedBytes > 0) yield() }
        assertEquals(listOf(false, true), received)
        transport.close()
        writer.join()
    }
}
