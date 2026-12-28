package com.kevinzonda.paseo.feature.tools

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.opening
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

// Reserve the largest host-route envelope and plugin input header.
private const val maxPluginBytes = 100 * 1024 * 1024 - 259 - (2 + 255 + 2 + 65535)

internal fun pluginInputFrame(requestId: String, fields: Json): ByteArray {
    val id = requestId.toByteArray()
    val header = json("pluginId" to fields.getString("pluginId"), "method" to fields.getString("method"))
        .toString().toByteArray()
    val value = fields.get("input") as ByteArray
    require(id.size in 1..255 && header.size <= 65535 && value.size <= maxPluginBytes)
    return ByteBuffer.allocate(4 + id.size + header.size + value.size)
        .put(0x22.toByte()).put(id.size.toByte()).put(id)
        .putShort(header.size.toShort()).put(header).put(value).array()
}

/** A socket owns its requests and subscriptions, including replies received after cancellation. */
internal class PluginStreams(
    private val send: (String, Json) -> Unit,
    private val release: (String) -> Unit,
) {
    private class Stream {
        val ready = CompletableDeferred<Unit>()
        val events = Channel<Any>(32)
        val queuedBytes = AtomicLong()
        var id = ""
    }

    private val opening = mutableMapOf<String, Stream>()
    private val active = mutableMapOf<String, Stream>()
    private var closed: Throwable? = null

    suspend fun watch(
        pluginId: String, method: String, input: Any,
        onOpen: () -> Unit = {}, onEvent: (Any) -> Unit,
    ) {
        val request = "plugin-sub-" + uuid()
        val stream = Stream()
        synchronized(this) {
            closed?.let { throw it }
            opening[request] = stream
        }
        try {
            send("plugin.rpc.subscribe.request", json(
                "requestId" to request, "pluginId" to pluginId, "method" to method, "input" to input,
            ))
            withTimeoutOrNull(30000) { stream.ready.await() }
                ?: throw IOException(ui("请求超时 {0}", method))
            onOpen()
            for (event in stream.events) {
                if (event is ByteArray) stream.queuedBytes.addAndGet(-event.size.toLong())
                onEvent(event)
            }
        } finally {
            val owned = synchronized(this) {
                opening.remove(request)
                active.remove(stream.id, stream)
            }
            stream.events.cancel()
            if (owned) release(stream.id)
        }
    }

    fun message(type: String, payload: Json): Boolean {
        val request = payload.str("requestId")
        val id = payload.str("subscriptionId")
        when (type) {
            "plugin.rpc.subscribe.response" -> {
                if (!request.startsWith("plugin-sub-")) return false
                // Install synchronously. The server may immediately flush buffered events.
                val orphan = synchronized(this) {
                    val stream = opening.remove(request)
                    when {
                        id.isBlank() || active.containsKey(id) ->
                            stream?.ready?.completeExceptionally(IOException(ui("无效的插件订阅")))
                        stream == null -> return@synchronized closed == null
                        else -> {
                            stream.id = id
                            active[id] = stream
                            stream.ready.complete(Unit)
                        }
                    }
                    false
                }
                if (orphan) release(id)
            }
            "rpc_error" -> {
                if (!request.startsWith("plugin-sub-")) return false
                synchronized(this) { opening.remove(request) }?.ready
                    ?.completeExceptionally(IOException(payload.problem() ?: ui("插件订阅失败")))
            }
            "plugin.rpc.event" -> event(id) { payload.opt("event") ?: Json.NULL }
            "plugin.rpc.closed" -> synchronized(this) { active.remove(id) }
                ?.events?.close(payload.problem()?.let { IOException(it) })
            else -> return false
        }
        return true
    }

    private inline fun event(id: String, size: Int = 0, value: () -> Any) {
        val stream = synchronized(this) { active[id] } ?: return
        // Limit bursts without dropping a delta and continuing with inconsistent state.
        val queued = stream.queuedBytes.getAndAdd(size.toLong())
        if ((queued > 0 && queued + size > 8 * 1024 * 1024) || stream.events.trySend(value()).isFailure) {
            stream.events.close(IOException(ui("插件事件过多，请重新订阅")))
        }
    }

    fun frame(bytes: ByteArray, reply: (String, Json) -> Unit) {
        if (bytes.size < 3) return
        val offset = 2 + (bytes[1].toInt() and 255)
        if (offset == 2 || offset > bytes.size || bytes.size - offset > maxPluginBytes) return
        val id = runCatching { bytes.decodeToString(2, offset, throwOnInvalidSequence = true) }.getOrNull() ?: return
        when (bytes[0].toInt()) {
            0x20 -> event(id, bytes.size - offset) { bytes.copyOfRange(offset, bytes.size) }
            0x21 -> if (id.startsWith("plugin-rpc-")) reply(id, json("output" to bytes.copyOfRange(offset, bytes.size)))
        }
    }

    @Synchronized
    fun close(error: Throwable) {
        closed = error
        val pending = opening.values.toList()
        val streams = active.values.toList()
        opening.clear()
        active.clear()
        pending.forEach { it.ready.completeExceptionally(error) }
        streams.forEach { it.events.close(error) }
    }
}
