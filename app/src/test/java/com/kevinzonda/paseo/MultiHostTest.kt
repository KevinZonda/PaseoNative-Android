package com.kevinzonda.paseo

import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okio.ByteString
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class MultiHostTest {
    private fun host(id: String) = Host(id, "Computer $id", Endpoint("ws://localhost:1"), "", "")
    private fun session(id: String) = HostSession(host(id)).apply {
        spaces = listOf(json("id" to "w", "projectId" to "p", "name" to "shared"))
        upsert(json("id" to "a", "workspaceId" to "w", "title" to "same"))
    }

    @Test fun sameProjectAndChatIdsDoNotCollide() {
        val a = session("first")
        val b = session("second")
        a.upsert(json("id" to "a", "workspaceId" to "w", "title" to "updated"))
        assertEquals(1, a.agents.size)
        assertEquals("same", b.findAgent("w", "a")?.title)
        assertNull(a.findAgent("other", "a"))
        a.removeWorkspace("w")
        assertTrue(a.agents.isEmpty())
        assertEquals("a", b.findAgent("w", "a")?.id)
        assertEquals("w", b.spaces.single().id)
    }

    @Test fun removingOneSocketLeavesOtherJobsAndPendingEventsIntact() {
        val a = session("first")
        val b = session("second")
        val first = Job()
        val second = Job()
        a.loop = first
        b.loop = second
        b.directoryEvents.add("workspace_update" to json("id" to "w"))
        a.stop()
        assertTrue(first.isCancelled)
        assertTrue(second.isActive)
        assertEquals(1, b.directoryEvents.size)
        b.stop()
        assertTrue(second.isCancelled)
    }

    @Test fun resumedConnectionsAreUniqueAndPreserveSelection() {
        val a = host("a")
        val b = host("b")
        val c = host("c")
        val hosts = listOf(a, b, c, b)
        assertEquals(listOf(b), startupHosts(hosts, "b", null))
        assertEquals(listOf(b, a), startupHosts(hosts, "b", setOf("a", "b", "deleted")))
        assertTrue(startupHosts(hosts, null, emptySet()).isEmpty())
    }

    @Test fun notificationSuppressionRequiresHostWorkspaceAndTargetKind() {
        val alert = AlertRoute("first", "w", "a", false)
        val focus = AttentionFocus(agent = "a")
        assertTrue(alert.isFocused("first", "w", focus))
        assertFalse(alert.isFocused("second", "w", focus))
        assertFalse(alert.isFocused("first", "other", focus))
        assertFalse(alert.isFocused("first", "w", AttentionFocus(terminal = "a")))
        assertNotEquals(alert.tag, alert.copy(host = "second").tag)
    }

    @Test fun directoryFiltersIncludeMatchingHostAndRespectItsOwnCache() {
        val a = session("first")
        val b = session("second")
        b.cachedIds = setOf("a")
        assertEquals(1, a.projects("first", NavigationFilter.All).single().count)
        assertTrue(b.projects("first", NavigationFilter.All).isEmpty())
        assertTrue(a.projects("", NavigationFilter.Cached).isEmpty())
        assertEquals(1, b.projects("", NavigationFilter.Cached).single().count)
    }

    @Test fun scheduleAccessCheckedOnTheOwningHost() {
        assertTrue(allowsSchedules(Json()))
        assertTrue(allowsSchedules(json("permissions" to JSONArray().put("automation.manage"))))
        assertFalse(allowsSchedules(json("permissions" to JSONArray().put("workspace.read"))))
        assertFalse(allowsSchedules(json("permissions" to JSONArray())))
    }

    // Drive the real socket listener without connecting to any devices or requiring credentials.
    private class Socket(private val owner: HostSession) : WebSocket {
        val sent = mutableListOf<Json>()
        val ids = mutableListOf<String>()
        val client = Daemon(owner.host, { _, payload -> ids.add(payload.str("agentId")) })
        init {
            owner.wire = client
            client.onOpen(this, Response.Builder().request(request()).protocol(Protocol.HTTP_1_1)
                .code(101).message("Switching Protocols").build())
            receive("status", json("status" to "server_info", "serverId" to owner.host.uid))
            owner.daemon = client
        }

        fun receive(type: String, data: Json) {
            client.onMessage(this, json("type" to "session",
                "message" to json("type" to type, "payload" to data)).toString())
        }

        override fun request() = Request.Builder().url(owner.host.endpoint.url).build()
        override fun queueSize() = 0L
        override fun send(text: String): Boolean {
            val frame = Json(text)
            if (frame.str("type") == "hello") return frame.str("clientId") == owner.host.uid
            val msg = frame.obj("message")
            sent.add(msg)
            if (msg.str("type") == "session.events.set_subscription.request") {
                receive("session.events.set_subscription.response", json(
                    "requestId" to msg.str("requestId"), "subscriptionId" to "sub-${owner.host.uid}",
                ))
            }
            return true
        }
        override fun send(bytes: ByteString) = false
        override fun close(code: Int, reason: String?) = true
        override fun cancel() {}
    }

    @Test fun independentSocketsAndSubscriptionLifetimes() = runBlocking {
        val a = session("first")
        val b = session("second")
        val first = Socket(a)
        val second = Socket(b)
        try {
            for (socket in listOf(first, second)) {
                socket.client.subscribeSession()
                socket.client.subscribeAttention(true)
                socket.client.subscribeAttention(true)
                assertEquals(listOf(false, true), socket.sent.map { it.getBoolean("notifications") })
            }
            first.client.release("foreground")
            assertEquals("foreground", first.sent.last().str("subscriptionId"))
            assertEquals(2, second.sent.size)
            a.stop()
            assertTrue(first.client.closed.isCompleted)
            assertFalse(second.client.closed.isCompleted)
            first.receive("agent_attention_required", json("agentId" to "a"))
            second.receive("agent_attention_required", json("agentId" to "a"))
            assertTrue(first.ids.isEmpty())
            assertEquals(listOf("a"), second.ids)
            second.client.release("sub-second")
            assertEquals("sub-second", second.sent.last().str("subscriptionId"))
            val restored = Socket(a)
            restored.client.subscribeSession()
            restored.client.subscribeAttention(true)
            assertEquals(2, restored.sent.size)
            assertFalse(second.client.closed.isCompleted)
        } finally {
            a.stop()
            b.stop()
        }
    }
}
