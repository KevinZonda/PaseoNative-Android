package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okio.ByteString
import org.junit.Assert.*
import org.junit.Test

class ForegroundProbeTest {
    private class Socket(ready: Boolean = true) : WebSocket {
        val sent = Channel<Json>(Channel.UNLIMITED)
        val events = mutableListOf<String>()
        val client = Daemon(Host("host", "PC", Endpoint("ws://localhost:1"), "", ""), { type, _ -> events += type })

        init {
            client.onOpen(this, Response.Builder().request(request()).protocol(Protocol.HTTP_1_1)
                .code(101).message("Switching Protocols").build())
            if (ready) receive("status", json("status" to "server_info", "serverId" to "host"))
        }

        fun receive(type: String, payload: Json) {
            client.onMessage(this, json("type" to "session",
                "message" to json("type" to type, "payload" to payload)).toString())
        }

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

    @Test fun onlyAnUnansweredHandshakeCanExpire() {
        val pending = Socket(ready = false)
        val refused = Socket(ready = false)
        val accepted = Socket()
        try {
            assertTrue(pending.client.expirePendingHandshake())
            assertFalse(pending.client.expirePendingHandshake())
            refused.client.onMessage(refused, json("type" to "hello.rejected", "message" to "denied").toString())
            assertFalse(refused.client.expirePendingHandshake())
            assertFalse(accepted.client.expirePendingHandshake())
            assertFalse(accepted.client.closed.isCompleted)
        } finally {
            pending.client.close()
            refused.client.close()
            accepted.client.close()
        }
    }

    @Test fun aLatePongOrStreamTrafficKeepsTheSocketAlive() = runBlocking {
        val socket = Socket()
        try {
            withTimeout(5_000) {
                val check = async { socket.client.verifyForeground(windowMs = 500) }
                val first = socket.sent.receive()
                assertEquals("ping", first.str("type"))
                assertTrue(first.getLong("clientSentAt") > 0)
                assertNotEquals(first.getString("requestId"), socket.sent.receive().getString("requestId"))
                socket.receive("pong", json("requestId" to first.str("requestId")))
                assertTrue(check.await())

                val next = async { socket.client.verifyForeground() }
                socket.sent.receive()
                socket.receive("agent_stream", json("agentId" to "a"))
                assertTrue(next.await())
                assertEquals(listOf("agent_stream"), socket.events)
            }
        } finally {
            socket.client.close()
        }
    }

    @Test fun cancellationAndOldTrafficDoNotDecideTheNextCheck() = runBlocking {
        val socket = Socket()
        try {
            withTimeout(5_000) {
                val abandoned = async { socket.client.verifyForeground() }
                socket.sent.receive()
                abandoned.cancelAndJoin()
                assertTrue(abandoned.isCancelled)
                socket.receive("agent_update", json("agentId" to "a"))
                assertFalse(socket.client.verifyForeground(windowMs = 30))
                repeat(2) { assertEquals("ping", socket.sent.receive().str("type")) }
                assertFalse(socket.client.closed.isCompleted)

                val current = async { socket.client.verifyForeground() }
                socket.sent.receive()
                socket.client.close()
                assertFalse(current.await())
            }
        } finally {
            socket.client.close()
        }
    }
}
