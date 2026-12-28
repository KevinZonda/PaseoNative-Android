package com.kevinzonda.paseo

import androidx.lifecycle.Lifecycle
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.composer.LiveQueue
import com.kevinzonda.paseo.feature.composer.LiveQueueEvents
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okio.ByteString
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class LiveQueueTest {
    private fun message(id: String, order: Int, state: String = "queued") = json(
        "seq" to 42,
        "value" to json("id" to id, "seq" to order, "state" to state, "text" to "send $id"),
    )

    private fun snapshot() = json(
        "subscriptionId" to "one",
        "sync" to json("mode" to "snapshot", "headSeq" to 42, "epoch" to "a"),
        "snapshot" to json(
            "items" to JSONArray().put(message("later", 4)).put(message("first", 1)),
            "meta" to json("held" to false),
        ),
    )

    private fun update(seq: Int, previous: Int = seq - 1) = json(
        "subscriptionId" to "one", "epoch" to "a", "seq" to seq, "prevSeq" to previous,
        "event" to json("upserts" to JSONArray(), "removals" to JSONArray()),
    )

    @Test fun disconnectedQueueRetainsContentWithoutReusingSubscriptions() {
        val live = LiveQueue(null, "agent")
        live.install(snapshot())
        val disconnected = LiveQueue(null, "agent", live)
        assertTrue(live.items.isNotEmpty())
        assertEquals(live.items, disconnected.items)
        assertEquals(live.held, disconnected.held)
        assertFalse(disconnected.loading)
        disconnected.install(json("snapshot" to json("items" to JSONArray())))
        assertTrue(disconnected.items.isEmpty())
        assertTrue(live.items.isNotEmpty())
    }

    @Test fun queueOrderIsIndependentOfMutationOrderAndRemovalsPreserveHeldState() {
        val queue = LiveQueue(null, "agent")
        queue.install(snapshot())
        assertEquals(listOf("first", "later"), queue.items.map { it.id })
        val pending = update(47, 42)
        pending.obj("event").put("meta", json("held" to true))
        pending.obj("event").getJSONArray("upserts")
            .put(message("first", 1, "dispatching")).put(message("middle", 2))
        queue.accept(pending)
        assertEquals(listOf("first", "middle", "later"), queue.items.map { it.id })
        assertEquals("dispatching", queue.items.first().str("state"))
        val removal = update(48)
        removal.obj("event").getJSONArray("removals").put(json("seq" to 48, "id" to "first"))
        queue.accept(removal)
        queue.accept(pending)
        assertTrue(queue.held)
        assertEquals(listOf("middle", "later"), queue.items.map { it.id })
        queue.accept(update(49).apply { obj("event").put("meta", json("held" to false)) })
        assertFalse(queue.held)
    }

    @Test fun ignoresOtherSubscriptionsAndNeverAppliesAnIncompleteDelta() {
        val queue = LiveQueue(null, "agent")
        queue.install(snapshot())
        val change = update(43).apply { obj("event").put("meta", json("held" to true)) }
        queue.accept(change.put("subscriptionId", "other"))
        queue.accept(change.put("subscriptionId", "one").put("epoch", "b"))
        queue.accept(change.put("epoch", "a").put("prevSeq", 55).put("seq", 56))
        assertFalse(queue.held)
        assertEquals(2, queue.items.size)
    }

    // Run the real RPC against an in-memory socket. All responses are controlled by the test.
    private class Socket : WebSocket {
        val client = Daemon(Host("host", "PC", Endpoint("ws://localhost:1"), "", ""), { _, _ -> })
        private val sent = Channel<Json>(Channel.UNLIMITED)

        init {
            client.onOpen(this, Response.Builder().request(request()).protocol(Protocol.HTTP_1_1)
                .code(101).message("Switching Protocols").build())
            receive("status", json("status" to "server_info", "serverId" to "host"))
        }

        private fun receive(type: String, data: Json) {
            client.onMessage(this, json("type" to "session",
                "message" to json("type" to type, "payload" to data)).toString())
        }

        suspend fun next(type: String) = sent.receive().also { assertEquals(type, it.str("type")) }
        fun reply(request: Json, data: Json) = receive(
            "agent.queue.sync.response", data.put("requestId", request.str("requestId")),
        )
        override fun request() = Request.Builder().url(client.host.endpoint.url).build()
        override fun queueSize() = 0L
        override fun send(text: String): Boolean {
            val frame = Json(text)
            return frame.str("type") == "hello" || sent.trySend(frame.obj("message")).isSuccess
        }
        override fun send(bytes: ByteString) = false
        override fun close(code: Int, reason: String?) = true
        override fun cancel() {}
    }

    @Test fun buffersEarlyUpdatesResyncsAfterGapAndReleasesEvenAfterCancellation() = runBlocking {
        val events = LiveQueueEvents()
        val socket = Socket()
        val other = Socket()
        val queue = LiveQueue(socket.client, "agent")
        val watch = launch { events.watch(queue) }
        try {
            withTimeout(5_000) {
                val request = socket.next("agent.queue.sync.request")
                assertTrue(request.has("subscribe"))
                assertEquals("agent", request.obj("args").str("agentId"))
                events.accept(socket.client, update(43).apply {
                    obj("event").put("meta", json("held" to true))
                })
                events.accept(other.client, update(44).apply {
                    obj("event").put("meta", json("held" to false))
                })
                socket.reply(request, snapshot())
                while (queue.loading) yield()
                assertTrue(queue.held)
                events.accept(socket.client, update(45))
                assertEquals("one", socket.next("subscription.release.request").str("subscriptionId"))
                val second = socket.next("agent.queue.sync.request")
                watch.cancel()
                socket.reply(second, snapshot().put("subscriptionId", "two"))
                watch.join()
                assertEquals("two", socket.next("subscription.release.request").str("subscriptionId"))
            }
        } finally {
            socket.client.close()
            other.client.close()
            watch.cancelAndJoin()
        }
    }

    @Test fun snapshotPollingResumesImmediatelyAndAcceptsExplicitRefreshWhileHidden() = runBlocking {
        val lifecycle = MutableStateFlow(Lifecycle.State.RESUMED)
        val events = LiveQueueEvents()
        val socket = Socket()
        val queue = LiveQueue(socket.client, "agent")
        val watch = launch { events.watch(queue, lifecycle) }
        suspend fun reply() {
            val request = socket.next("agent.queue.sync.request")
            socket.reply(request, json("snapshot" to snapshot().obj("snapshot")))
            while (queue.loading) yield()
            yield() // Let the fallback timer start observing the current lifecycle.
        }
        try {
            withTimeout(3_000) {
                reply()
                // A dialog opening over a still-visible activity must not cause a poll.
                lifecycle.value = Lifecycle.State.STARTED
                yield()
                lifecycle.value = Lifecycle.State.CREATED
                yield()
                assertNull(withTimeoutOrNull(100) { socket.next("agent.queue.sync.request") })
                events.refresh(socket.client, "agent")
                reply()
                lifecycle.value = Lifecycle.State.STARTED
                // A normal poll takes five seconds, longer than the whole test.
                reply()
                assertEquals(2, queue.items.size)
            }
        } finally {
            socket.client.close()
            watch.cancelAndJoin()
        }
    }

    @Test fun snapshotOnlyHostCanRefreshAfterASend() = runBlocking {
        val events = LiveQueueEvents()
        val socket = Socket()
        val queue = LiveQueue(socket.client, "agent")
        val watch = launch { events.watch(queue) }
        try {
            withTimeout(5_000) {
                val request = socket.next("agent.queue.sync.request")
                socket.reply(request, json("error" to "Unsupported subscribe"))
                val fallback = socket.next("agent.queue.sync.request")
                assertFalse(fallback.has("subscribe"))
                socket.reply(fallback, json("snapshot" to json("items" to JSONArray())))
                while (queue.loading) yield()
                assertEquals("", queue.error)
                events.refresh(socket.client, "agent")
                val refresh = socket.next("agent.queue.sync.request")
                socket.reply(refresh, json("snapshot" to snapshot().obj("snapshot")))
                while (queue.loading) yield()
                assertEquals(2, queue.items.size)
            }
        } finally {
            socket.client.close()
            watch.cancelAndJoin()
        }
    }
}
