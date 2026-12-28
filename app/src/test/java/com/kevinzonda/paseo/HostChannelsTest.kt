package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.opening
import com.kevinzonda.paseo.feature.host.messages
import kotlinx.coroutines.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class HostChannelsTest {
    private fun info(server: String = "origin") = json(
        "status" to "server_info", "serverId" to server,
        "features" to json("connectedHosts" to true, "hostMultiplexing" to true, "binaryChunkingV1" to true),
        "permissions" to JSONArray().put("daemon.read").put("workspace.read"),
    )

    private fun target() = json("serverId" to "target", "status" to "online", "enabled" to true)

    private fun envelope(type: String, payload: Json) =
        json("type" to "session", "message" to json("type" to type, "payload" to payload)).toString()

    private fun HostChannels.text(data: String, id: String = "通道") {
        assertTrue(message("hosts.route.frame", json("subscriptionId" to id, "binary" to false, "data" to data)))
    }

    @Test
    fun routesRequireOnlineDestinationAndBothPermissions() {
        assertTrue(info().canBrowseRoute(target()))
        assertTrue(info().canBrowseRoute(null))
        assertFalse(info().put("permissions", JSONArray().put("daemon.read")).canBrowseRoute(null))
        assertFalse(info().put("features", json("connectedHosts" to true)).canBrowseRoute(null))
        assertFalse(info().canBrowseRoute(target().put("permissions", JSONArray())))
        assertFalse(info().canBrowseRoute(target().put("status", "offline")))
        assertFalse(info().canBrowseRoute(target().put("enabled", false)))
        assertFalse(info().canBrowseRoute(target().put("serverId", "origin")))
    }

    @Test
    fun binaryEnvelopeUsesBigEndianUtf8AndBounds() {
        val enclosed = byteArrayOf(0x31, 1, 0, 7, 3, 0)
        val frame = hostRouteFrame("界".repeat(85) + "a", enclosed)
        assertArrayEquals(byteArrayOf(0x30, 1, 0), frame.copyOfRange(0, 3))
        assertArrayEquals(enclosed, frame.copyOfRange(259, frame.size))
        assertTrue(routedDeflate(frame))
        assertFalse(routedDeflate(frame.copyOf(257)))
        assertThrows(IllegalArgumentException::class.java) { hostRouteFrame("", enclosed) }
        assertThrows(IllegalArgumentException::class.java) { hostRouteFrame("界".repeat(86), enclosed) }
    }

    @Test
    fun actualHelloAndChunkedReplyForRouteLinkAndLegacyLink() = runBlocking {
        for (mode in listOf("route", "link", "legacy")) {
            val routed = mode == "route"
            val server = if (routed) "target" else "origin"
            lateinit var channels: HostChannels
            var scope = ""
            var closed = ""
            val sequences = mutableListOf<Int>()
            channels = HostChannels({ type, p ->
                assertEquals("通道", p.str("routeId"))
                when (type) {
                    "hosts.route.frame.request" -> {
                        assertEquals(false, p.opt("binary"))
                        val inner = Json(p.getString("data"))
                        if (inner.str("type") == "hello") {
                            assertEquals(scope, inner.str("clientId"))
                            for (key in listOf("auth", "device", "invite", "producer", "routed", "sessionPermissions"))
                                assertFalse(inner.has(key))
                            channels.text("ignored", "another channel")
                            channels.binary(byteArrayOf(0x30, 0, 1, -1))
                            channels.text(envelope("status", info(server)))
                        } else {
                            val request = inner.obj("message")
                            assertEquals("fetch_agents_request", request.str("type"))
                            assertEquals("docs", request.obj("filter").str("query"))
                            val entry = json("agent" to json("id" to "abc", "title" to "文档"))
                            val payload = json("requestId" to request.str("requestId"), "entries" to JSONArray().put(entry))
                            val bytes = envelope("fetch_agents_response", payload).toByteArray()
                            val split = bytes.indexOf("文".toByteArray().first()) + 1
                            channels.binary(hostRouteFrame("通道", byteArrayOf(0x31, 1, 0, 1) + bytes.copyOf(split)))
                            channels.binary(hostRouteFrame("通道", byteArrayOf(0x31, 1, 0, 2) + bytes.copyOfRange(split, bytes.size)))
                        }
                    }
                    "hosts.link.ack.request" -> sequences.add(p.getInt("sequence"))
                    "hosts.route.close.request" -> closed = p.str("routeId")
                    else -> fail(type)
                }
            }, { fail("Unexpected binary write") })
            val agents = channels.use(info(), if (routed) target() else null, { type, fields ->
                if (routed) {
                    assertEquals("hosts.route.open.request", type)
                    assertEquals(server, fields.str("serverId"))
                    scope = fields.str("scopeId")
                } else {
                    assertEquals("hosts.link.open.request", type)
                    assertTrue(fields.getBoolean("flowControl"))
                    scope = fields.str("channelId")
                }
                assertTrue(scope.isNotBlank())
                json("routeId" to "通道", "flowControl" to true.takeUnless { mode == "legacy" })
            }) { it.agents("docs") }
            assertEquals("文档", agents.single().title)
            assertEquals(if (mode == "link") listOf(1, 2, 3) else emptyList<Int>(), sequences)
            assertEquals("通道", closed)
        }
    }

    @Test
    fun projectedTimelineKeepsTextOnlyAndDoesNotPublishToolPayloads() = runBlocking {
        lateinit var channels: HostChannels
        channels = HostChannels({ type, p ->
            if (type == "hosts.route.frame.request") {
                val inner = Json(p.getString("data"))
                if (inner.str("type") == "hello") channels.text(envelope("status", info("target")))
                else {
                    val request = inner.obj("message")
                    assertEquals("projected", request.str("projection"))
                    assertEquals("tail", request.str("direction"))
                    val entries = JSONArray()
                    listOf("user_message", "tool_call", "assistant_message").forEachIndexed { i, kind ->
                        entries.put(json("seqStart" to i + 1, "turnId" to "turn",
                            "item" to json("type" to kind, "text" to kind)))
                    }
                    channels.text(envelope("fetch_agent_timeline_response", json(
                        "requestId" to request.str("requestId"), "agentId" to "chat",
                        "epoch" to "epoch", "entries" to entries, "endCursor" to json("seq" to 3),
                    )))
                }
            }
        }, {})
        val messages = channels.use(info(), target(), { _, _ -> json("routeId" to "通道") }) {
            val wrongAgent = runCatching { it.projectedTimeline("other") }.exceptionOrNull()
            assertTrue(wrongAgent is IllegalStateException)
            it.messages("chat")
        }
        assertEquals(listOf("user_message", "assistant_message"), messages.map { it.text })
    }

    @Test
    fun wrongServerOrRevokedPermissionsCannotReadSessions() = runBlocking {
        for (invalid in listOf(info("other"), info("target").put("permissions", JSONArray()))) {
            lateinit var channels: HostChannels
            var closed = false
            channels = HostChannels({ type, _ ->
                if (type == "hosts.route.frame.request") channels.text(envelope("status", invalid))
                if (type == "hosts.route.close.request") closed = true
            }, {})
            val failure = runCatching {
                channels.use(info(), target(), { _, _ -> json("routeId" to "通道") }) { fail("admitted") }
            }.exceptionOrNull()
            assertTrue(failure is java.io.IOException)
            assertTrue(closed)
        }
    }

    @Test
    fun cancellationClosesOpeningScope() = runBlocking {
        val opening = CompletableDeferred<String>()
        var released = ""
        val channels = HostChannels({ type, fields ->
            assertEquals("hosts.route.close.request", type)
            released = fields.str("scopeId")
        }, {})
        val job = launch {
            channels.use(info(), target(), { _, fields ->
                opening.complete(fields.str("scopeId"))
                awaitCancellation()
            }) { fail("unexpected admission") }
        }
        val scope = withTimeout(3000) { opening.await() }
        job.cancelAndJoin()
        assertEquals(scope, released)
    }
}
