package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.opening
import com.kevinzonda.paseo.feature.chat.Timeline
import com.kevinzonda.paseo.feature.chat.streamRows
import com.kevinzonda.paseo.feature.tools.PluginStreams
import com.kevinzonda.paseo.feature.tools.pluginInputFrame
import com.kevinzonda.paseo.feature.tools.pluginPreview
import com.kevinzonda.paseo.feature.tools.pluginTimelineTitle
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PluginStreamsTest {
    private val requests = mutableListOf<Json>()
    private val released = mutableListOf<String>()
    private val streams = PluginStreams({ type, fields ->
        assertEquals("plugin.rpc.subscribe.request", type)
        requests.add(fields)
    }, { released.add(it) })

    private fun ack(index: Int, id: String) {
        val request = requests[index].getString("requestId")
        assertTrue(streams.message("plugin.rpc.subscribe.response", json("requestId" to request, "subscriptionId" to id)))
    }

    private fun frame(op: Int, id: String, payload: ByteArray) =
        byteArrayOf(op.toByte(), id.toByteArray().size.toByte()) + id.toByteArray() + payload

    @Test fun routesBufferedEventsAndCloseBeforeWatcherResumes() = runBlocking {
        val seen = mutableListOf<Any>()
        val job = launch(start = UNDISPATCHED) {
            streams.watch("demo", "changes", Json.NULL, { seen.add("open") }) { seen.add(it) }
        }
        assertTrue(requests.single().has("input"))
        assertEquals("changes", requests.single().getString("method"))
        ack(0, "订阅")
        streams.message("plugin.rpc.event", json("subscriptionId" to "other", "event" to "noise"))
        streams.message("plugin.rpc.event", json("subscriptionId" to "订阅", "event" to false))
        val bytes = byteArrayOf(0, -1, 6)
        streams.frame(frame(0x20, "订阅", bytes)) { _, _ -> fail() }
        streams.message("plugin.rpc.closed", json("subscriptionId" to "订阅"))
        job.join()
        assertEquals(3, seen.size)
        assertEquals("open", seen[0])
        assertEquals(false, seen[1])
        assertArrayEquals(bytes, seen[2] as ByteArray)
        assertTrue(released.isEmpty())
    }

    @Test fun cancelBeforeAndAfterAckReleasesOnOriginalSocket() = runBlocking {
        val first = launch(start = UNDISPATCHED) { streams.watch("demo", "changes", Json()) { fail() } }
        val second = launch(start = UNDISPATCHED) { streams.watch("demo", "changes", Json()) { fail() } }
        first.cancelAndJoin()
        ack(0, "late")
        ack(1, "active")
        second.cancelAndJoin()
        assertEquals(listOf("late", "active"), released)
    }

    @Test fun rejectedRequestsAndDisconnectTerminateWaiters() = runBlocking {
        fun start() = async(start = UNDISPATCHED) {
            runCatching { streams.watch("demo", "changes", Json()) { fail() } }.exceptionOrNull()
        }
        val denied = start()
        assertFalse(streams.message("rpc_error", json("requestId" to "unrelated")))
        assertTrue(streams.message("rpc_error", json("requestId" to requests.single().getString("requestId"), "error" to "denied")))
        assertEquals("denied", denied.await()?.message)
        val stopped = start()
        ack(1, "closed")
        streams.message("plugin.rpc.closed", json("subscriptionId" to "closed", "error" to "removed"))
        assertEquals("removed", stopped.await()?.message)
        val opening = start()
        val open = start()
        ack(3, "open")
        streams.close(IOException("offline"))
        assertEquals("offline", opening.await()?.message)
        assertEquals("offline", open.await()?.message)
        assertEquals("offline", start().await()?.message)
        assertEquals(4, requests.size)
        assertTrue(released.isEmpty())
    }

    @Test fun binaryCallsUseUtf8ByteLengthsAndBigEndianHeader() {
        val bytes = byteArrayOf(-2, 0, 5)
        val fields = json("pluginId" to "demo", "method" to "导出".repeat(50), "input" to bytes)
        val buffer = ByteBuffer.wrap(pluginInputFrame("测试", fields))
        assertEquals(0x22, buffer.get().toInt())
        val id = ByteArray(buffer.get().toInt() and 255)
        buffer.get(id)
        assertEquals("测试", id.decodeToString())
        val header = ByteArray(buffer.short.toInt() and 65535)
        buffer.get(header)
        val decoded = Json(header.decodeToString())
        assertEquals("demo", decoded.getString("pluginId"))
        assertEquals(fields.getString("method"), decoded.getString("method"))
        assertFalse(decoded.has("input"))
        assertEquals(bytes.size, buffer.remaining())
        assertArrayEquals(bytes, ByteArray(bytes.size).also { buffer.get(it) })
        assertTrue(runCatching { pluginInputFrame("x".repeat(256), fields) }.isFailure)
        assertTrue(runCatching { pluginInputFrame("id", fields.put("method", "x".repeat(65535))) }.isFailure)
    }

    @Test fun onlyValidPluginOutputCanResolveRpc() {
        val replies = mutableMapOf<String, Json>()
        fun receive(bytes: ByteArray) = streams.frame(bytes) { id, reply -> replies[id] = reply }
        receive(byteArrayOf(0x21, 0, 2))
        receive(byteArrayOf(0x21, 3, 2))
        receive(frame(0x21, "file-upload", byteArrayOf(1)))
        receive(frame(0x22, "plugin-rpc-input", byteArrayOf(1)))
        receive(frame(0x21, "plugin-rpc-abc", byteArrayOf()))
        assertEquals(setOf("plugin-rpc-abc"), replies.keys)
        assertArrayEquals(byteArrayOf(), replies.getValue("plugin-rpc-abc").get("output") as ByteArray)
    }

    @Test fun timelineSupportsStructuredAndStringDataAndBoundsPreviews() {
        val item = json("pluginId" to "demo", "data" to json("title" to "Activity", "message" to "More"))
        assertEquals("Activity", pluginTimelineTitle(item))
        assertEquals("hello", pluginTimelineTitle(item.put("data", "hello")))
        assertTrue(pluginPreview("x".repeat(5000)).length < 2100)
        assertTrue(pluginPreview(ByteArray(5000)).endsWith("…"))
    }

    @Test fun timelineReplacesSamePluginItemWithoutMergingOtherPlugins() {
        fun item(plugin: String, value: String) = json(
            "type" to "plugin", "id" to "row", "pluginId" to plugin,
            "kind" to "report", "version" to 1, "data" to value,
        )
        val timeline = Timeline()
        val rows = org.json.JSONArray().put(json("item" to item("one", "early"), "seqStart" to 1))
        assertTrue(timeline.replace(json("epoch" to "e", "endCursor" to json("seq" to 1), "entries" to rows)))
        val stable = timeline.snapshot().single().id
        fun update(seq: Int, plugin: String, value: String) {
            val event = json("type" to "timeline", "item" to item(plugin, value))
            assertTrue(timeline.delta(json("epoch" to "e", "seq" to seq, "event" to event)))
        }
        update(2, "two", "other")
        update(3, "one", "late")
        val entries = timeline.snapshot()
        assertEquals(listOf("late", "other"), entries.map { it.item.getString("data") })
        assertEquals(stable, entries.first().id)
        assertEquals(listOf("plugin", "plugin"), streamRows(entries).map { it.type })
    }
}
