package com.kevinzonda.paseo.feature.media

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.files.FILE_PREVIEW_LIMIT
import com.kevinzonda.paseo.feature.files.PreviewTooLarge
import com.kevinzonda.paseo.feature.files.sizeLabel
import com.kevinzonda.paseo.ui
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

internal const val RICH_MAX_BYTES = 16 * 1024 * 1024

internal class HostFileMissing : IOException(ui("主机上暂未找到文件"))
internal class ResourceTooLarge(limit: Int) : IOException(ui("文件超过预览上限 ") + sizeLabel(limit.toLong()))

internal val Throwable.exceedsPreviewLimit: Boolean
    get() = this is PreviewTooLarge || this is ResourceTooLarge

internal fun tooLarge(limit: Int): IOException =
    if (limit == FILE_PREVIEW_LIMIT) PreviewTooLarge()
    else ResourceTooLarge(limit)

/**
 * One demultiplexer per authenticated socket. FileBegin, FileChunk and FileEnd are ordered
 * WebSocket frames. File reads have no byte offset/Range parameter.
 */
internal class RichTransfers(private val send: (String, Json) -> Unit) {
    private val pending = ConcurrentHashMap<String, Read>()

    suspend fun read(cwd: String, path: String, limit: Int): RichData {
        require(limit in 1..RICH_MAX_BYTES)
        return transfer(cwd, path, Read(path.substringAfterLast('/'), limit))
    }

    // Stream original bytes on the same authenticated connection, including relay hosts.
    suspend fun download(cwd: String, path: String, output: OutputStream, progress: (Long, Long) -> Unit) {
        transfer(cwd, path, Read(path.substringAfterLast('/'), null, output, progress))
    }

    private suspend fun transfer(cwd: String, path: String, read: Read): RichData {
        val id = "rich-" + uuid()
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
                ).apply { read.limit?.let { put("maxBytes", it) } },
            )
            // A slow but active download may legitimately take longer than a preview.
            do {
                val previous = read.written
                withTimeoutOrNull(45000L) { read.reply.await() }?.let { return it }
            } while (read.output != null && read.written != previous)
            throw IOException(ui("读取文件超时"))
        } finally {
            pending.remove(id)
            // Wait for an in-flight write before the caller closes or discards the destination.
            synchronized(read) { read.reply.cancel() }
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

    private class Read(
        val name: String,
        val limit: Int?,
        val output: OutputStream? = null,
        val progress: (Long, Long) -> Unit = { _, _ -> },
    ) {
        var buffer: ByteArray? = null
        var expected = -1L
        @Volatile var written = 0L
        var mime = ""
        val reply = CompletableDeferred<RichData>()

        inline fun receive(block: Read.() -> Unit): Unit = synchronized(this) {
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
                    check(expected < 0 && frame.size >= offset + 2)
                    val len =
                        ((frame[offset].toInt() and 255) shl 8) or
                            (frame[offset + 1].toInt() and 255)
                    check(offset + 2 + len == frame.size)
                    val meta = Json(frame.decodeToString(offset + 2))
                    mime = meta.getString("mime")
                    check(
                        mime.length in 1..255 && meta.str("encoding") in listOf("binary", "utf-8")
                    )
                    expected = checkedSize(meta)
                    if (output == null) buffer = ByteArray(expected.toInt())
                    progress(0, expected)
                }
                0x11 -> {
                    val count = frame.size - offset
                    check(count <= expected - written)
                    if (output != null) output.write(frame, offset, count)
                    else frame.copyInto(checkNotNull(buffer), written.toInt(), offset)
                    written += count
                    progress(written, expected)
                }
                0x12 -> {
                    check(written == expected && frame.size == offset)
                    reply.complete(RichData(buffer ?: ByteArray(0), mime, name))
                }
                else -> error("invalid frame")
            }
        }

        fun checkedSize(value: Json): Long {
            val size = value.get("size").toString().toLong()
            check(size >= 0)
            if (limit != null && size > limit) throw tooLarge(limit)
            return size
        }

        fun jsonResponse(payload: Json) {
            payload.problem()?.let { problem ->
                // The daemon sends Node's error message, including a private absolute path.
                // Match the error code, never a substring in the supplied filename.
                val code = payload.obj("error").str("code", problem.substringBefore(':')).trim()
                if (code == "ENOENT" || problem.equals("File not found", ignoreCase = true))
                    throw HostFileMissing()
                if (limit != null && problem.contains("too large", true)) throw tooLarge(limit)
                throw IOException(ui("主机无法读取此文件，请检查路径和访问权限"))
            }
            check(expected < 0)
            val file = payload.getJSONObject("file")
            // Legacy JSON responses must still be bounded before decoding in memory.
            val size = checkedSize(file)
            val limit = limit ?: RICH_MAX_BYTES
            if (size > limit) throw IOException(ui("主机不支持大文件下载"))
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
                    else -> throw IOException(
                        if (output == null) ui("该主机不支持二进制文件预览")
                        else ui("该主机不支持二进制文件下载")
                    )
                }
            check(size == bytes.size.toLong())
            output?.write(bytes)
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
