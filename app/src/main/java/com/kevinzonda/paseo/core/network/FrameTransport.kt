package com.kevinzonda.paseo.core.network

import com.kevinzonda.paseo.ui
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlinx.coroutines.channels.Channel
import okio.Buffer
import okio.utf8Size

/** Connection-scoped Paseo framing, between the application protocol and relay encryption. */
internal class FrameTransport(
    // Leave room for sealing/base64 in OkHttp's 16 MiB queue, even on a slow connection.
    private val frameBytes: Int = 1024 * 1024,
    private val maxBytes: Int = MAX_BYTES,
) {
    private companion object {
        const val OPCODE: Byte = 0x31
        const val HEADER = 4
        const val START = 1
        const val END = 2
        const val ENCODED = 4
        const val MAX_BYTES = 100 * 1024 * 1024
    }

    private data class Features(val chunks: Boolean, val deflate: Boolean)

    init {
        require(frameBytes > HEADER && maxBytes > 0)
    }

    @Volatile private var features = Features(false, false)

    fun negotiate(server: Json) {
        features = Features(
            server.opt("binaryChunkingV1") == true,
            "deflate-raw" in server.values("frameCodecs"),
        )
    }

    private val queued = AtomicLong()
    private class Outbound(val binary: Boolean, val data: ByteArray, val onWritten: (() -> Unit)?)
    private val outbound = Channel<Outbound>(
        capacity = 1024,
        onUndeliveredElement = { queued.addAndGet(-it.data.size.toLong()) },
    )
    val queuedBytes get() = queued.get()

    fun enqueue(binary: Boolean, data: ByteArray, onWritten: (() -> Unit)? = null) {
        val size = data.size.toLong()
        if (queued.addAndGet(size) > maxBytes || outbound.trySend(Outbound(binary, data, onWritten)).isFailure) {
            queued.addAndGet(-size)
            error(if (size > maxBytes) ui("消息超过大小限制") else ui("上传队列已满"))
        }
    }

    // A single writer drains logical messages. Never interleave two sequences of chunks.
    suspend fun pump(write: suspend (Boolean, ByteArray) -> Unit) {
        for (message in outbound) {
            try {
                send(message.binary, message.data, write)
                // The last chunk has entered the WebSocket queue. Observers must never break delivery.
                message.onWritten?.let { runCatching(it) }
            } finally {
                queued.addAndGet(-message.data.size.toLong())
            }
        }
    }

    suspend fun send(binary: Boolean, data: ByteArray, write: suspend (Boolean, ByteArray) -> Unit) {
        require(data.size <= maxBytes) { ui("消息超过大小限制") }
        val negotiated = features
        val encoded = if (negotiated.deflate && data.size >= 1024 && !(binary && routedDeflate(data)))
            compress(data) else null
        if (encoded == null && (!negotiated.chunks || data.size <= frameBytes)) {
            write(binary, data)
            return
        }
        val bytes = encoded ?: data
        val capacity = if (negotiated.chunks) frameBytes - HEADER else bytes.size
        for (offset in bytes.indices step capacity) {
            val length = minOf(capacity, bytes.size - offset)
            val frame = ByteArray(HEADER + length)
            frame[0] = OPCODE
            frame[1] = 1
            frame[2] = if (binary) 1 else 0
            var flags = if (encoded != null) ENCODED else 0
            if (offset == 0) flags = flags or START
            if (offset + length == bytes.size) flags = flags or END
            frame[3] = flags.toByte()
            bytes.copyInto(frame, HEADER, offset, offset + length)
            write(true, frame)
        }
    }

    private class Assembly(val binary: Boolean, val encoded: Boolean, val buffer: Buffer = Buffer())
    @Volatile private var assembly: Assembly? = null

    fun close() {
        outbound.cancel()
        assembly = null
    }

    // OkHttp delivers direct text already decoded. Keep the common case free of byte copies.
    fun receiveText(text: String): String {
        require(assembly == null && text.utf8Size() <= maxBytes) { ui("主机消息格式无效") }
        return text
    }

    // Called in socket reader order. Protocol errors abort the entire socket generation.
    fun receive(frame: Pair<Boolean, ByteArray>): Pair<Boolean, ByteArray>? {
        val (binary, bytes) = frame
        val pending = assembly
        if (!binary || bytes.firstOrNull() != OPCODE) {
            require(pending == null && bytes.size <= maxBytes) { ui("主机消息格式无效") }
            return frame
        }
        require(bytes.size > HEADER && bytes[1].toInt() == 1 &&
            bytes[2].toInt() in 0..1 && bytes[3].toInt() in 0..7) { ui("主机消息格式无效") }
        val kind = bytes[2].toInt() == 1
        val flags = bytes[3].toInt()
        val start = flags and START != 0
        val end = flags and END != 0
        val encoded = flags and ENCODED != 0
        val negotiated = features
        require((!encoded || negotiated.deflate) && (negotiated.chunks || (encoded && start && end)) &&
            start == (pending == null)) { ui("主机消息格式无效") }
        val length = bytes.size - HEADER
        if (start && end && encoded) {
            require(length <= maxBytes) { ui("消息超过大小限制") }
            return kind to decompress(bytes, HEADER)
        }
        val message = pending ?: Assembly(kind, encoded)
        require(kind == message.binary && encoded == message.encoded) { ui("主机消息格式无效") }
        require(message.buffer.size + length <= maxBytes) { ui("消息超过大小限制") }
        message.buffer.write(bytes, HEADER, length)
        if (!end) {
            assembly = message
            return null
        }
        assembly = null
        val payload = message.buffer.readByteArray()
        return kind to if (encoded) decompress(payload) else payload
    }

    // Raw DEFLATE, with a fresh stream for every message. Retain raw when framing erases the savings.
    private fun compress(bytes: ByteArray): ByteArray? {
        val codec = Deflater(4, true)
        try {
            codec.setInput(bytes)
            codec.finish()
            val output = Buffer()
            val scratch = ByteArray(8192)
            while (!codec.finished()) {
                val n = codec.deflate(scratch)
                if (n == 0 || output.size + n + HEADER >= bytes.size) return null
                output.write(scratch, 0, n)
            }
            return output.readByteArray()
        } finally {
            codec.end()
        }
    }

    private fun decompress(bytes: ByteArray, offset: Int = 0): ByteArray {
        val codec = Inflater(true)
        try {
            codec.setInput(bytes, offset, bytes.size - offset)
            val output = Buffer()
            val scratch = ByteArray(8192)
            while (!codec.finished()) {
                val n = codec.inflate(scratch)
                require(n > 0 || codec.finished()) { ui("主机消息格式无效") }
                require(output.size + n <= maxBytes) { ui("消息超过大小限制") }
                output.write(scratch, 0, n)
            }
            require(codec.remaining == 0) { ui("主机消息格式无效") }
            return output.readByteArray()
        } finally {
            codec.end()
        }
    }
}
