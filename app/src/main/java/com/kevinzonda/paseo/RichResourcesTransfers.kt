package com.kevinzonda.paseo

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

internal const val RICH_MAX_BYTES = 16 * 1024 * 1024

internal fun tooLarge(limit: Int): IOException =
    IOException(ui("文件超过预览上限 ") + sizeLabel(limit.toLong()))

/**
 * One demultiplexer per authenticated socket. FileBegin, FileChunk and FileEnd are ordered
 * WebSocket frames. File reads have no byte offset/Range parameter.
 */
internal class RichTransfers(private val send: (String, Json) -> Unit) {
    private val pending = ConcurrentHashMap<String, Read>()

    suspend fun read(cwd: String, path: String, limit: Int): RichData {
        require(limit in 1..RICH_MAX_BYTES)
        val id = "rich-" + uuid()
        val read = Read(path.substringAfterLast('/'), limit)
        pending[id] = read
        try {
            send(
                "file_explorer_request",
                json(
                    "requestId" to id,
                    "cwd" to cwd,
                    "path" to path,
                    "mode" to "file",
                    "acceptBinary" to true,
                    "maxBytes" to limit,
                ),
            )
            return withTimeoutOrNull(45000L) { read.reply.await() } ?: throw IOException(ui("读取文件超时"))
        } finally {
            pending.remove(id)
        }
    }

    fun close() {
        pending.values.forEach { it.reply.completeExceptionally(IOException(ui("主机连接已断开"))) }
    }

    fun frame(bytes: ByteArray) {
        if (bytes.size < 2) return
        val offset = 2 + (bytes[1].toInt() and 255)
        if (offset > bytes.size) return
        val read = pending[bytes.decodeToString(2, offset)] ?: return
        read.receive { frame(bytes, offset) }
    }

    /**
     * Older servers without a binary channel reply with text/base64 JSON. Also consume late
     * responses after cancellation so they cannot reach chat events.
     */
    fun response(id: String, payload: Json): Boolean {
        if (!id.startsWith("rich-")) return false
        pending[id]?.receive { jsonResponse(payload) }
        return true
    }

    private class Read(val name: String, val limit: Int) {
        var buffer: ByteArray? = null
        var written = 0
        var mime = ""
        val reply = CompletableDeferred<RichData>()

        inline fun receive(block: Read.() -> Unit) {
            if (reply.isCompleted) return
            try {
                block()
            } catch (e: Exception) {
                reply.completeExceptionally(if (e is IOException) e else IOException(ui("主机文件响应无效")))
            }
        }

        fun frame(frame: ByteArray, offset: Int) {
            when (frame[0].toInt()) {
                0x10 -> {
                    check(buffer == null && frame.size >= offset + 2)
                    val len =
                        ((frame[offset].toInt() and 255) shl 8) or
                            (frame[offset + 1].toInt() and 255)
                    check(offset + 2 + len == frame.size)
                    val meta = Json(frame.decodeToString(offset + 2))
                    mime = meta.getString("mime")
                    check(
                        mime.length in 1..255 && meta.str("encoding") in listOf("binary", "utf-8")
                    )
                    buffer = ByteArray(checkedSize(meta))
                }
                0x11 -> {
                    val bytes = checkNotNull(buffer)
                    val count = frame.size - offset
                    check(count <= bytes.size - written)
                    frame.copyInto(bytes, written, offset)
                    written += count
                }
                0x12 -> {
                    val bytes = checkNotNull(buffer)
                    check(written == bytes.size && frame.size == offset)
                    reply.complete(RichData(bytes, mime, name))
                }
                else -> error("invalid frame")
            }
        }

        fun checkedSize(value: Json): Int {
            val size = value.get("size").toString().toLong()
            check(size >= 0)
            if (size > limit) throw tooLarge(limit)
            return size.toInt()
        }

        fun jsonResponse(payload: Json) {
            payload.problem()?.let { problem ->
                if (problem.contains("too large", true)) throw tooLarge(limit)
                throw IOException(ui("主机无法读取此文件，请检查路径和访问权限"))
            }
            check(buffer == null)
            val file = payload.getJSONObject("file")
            val size = checkedSize(file)
            if (file.optBoolean("truncated")) throw IOException(ui("主机仅返回了部分文件"))
            val mime = file.str("mimeType", "application/octet-stream")
            check(mime.length <= 255)
            val bytes =
                when (file.str("encoding")) {
                    "base64" -> limitedBase64(file.getString("content"), limit)
                    "utf-8" -> {
                        val text = file.getString("content")
                        if (text.length > limit) throw tooLarge(limit)
                        text.toByteArray()
                    }
                    else -> throw IOException(ui("该主机不支持二进制文件预览"))
                }
            check(size == bytes.size)
            reply.complete(RichData(bytes, mime, name))
        }
    }
}

internal fun limitedBase64(encoded: String, limit: Int): ByteArray {
    if (encoded.length > ((limit + 2) / 3) * 4) throw tooLarge(limit)
    val bytes =
        try {
            encoded.bytes64()
        } catch (_: IllegalArgumentException) {
            throw IOException(ui("无效的图片数据"))
        }
    if (bytes.size > limit) throw tooLarge(limit)
    return bytes
}
