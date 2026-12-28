package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.notifications.*
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class AttentionTest {
    private val a = json("id" to "a", "workspaceId" to "w", "title" to "Test")
    private val w = json("id" to "w", "workspaceDirectory" to "dir")
    private fun notice(reason: String = "finished") = json(
        "agentId" to "a", "reason" to reason, "shouldNotify" to true,
        "timestamp" to "2026-12-27T00:00:00Z",
        "notification" to json("body" to "Done", "data" to json("workspaceId" to "w", "serverId" to "s"))
    )

    private fun parse(p: Json = notice()) = Attention.parse("agent_attention_required", p,
        "h", "s", listOf(a), listOf(w))

    @Test fun heartbeatReportsOnlyRealInput() {
        var now = 50_000L
        val p = MobilePresence { now }
        assertTrue(p.visibility(true))
        assertTrue(p.input())
        now += 2000
        assertFalse(p.input())
        p.focus(AttentionFocus(agent = "a"))
        now += 60_000
        assertEquals("a", p.heartbeat().str("focusedAgentId"))
        assertTrue(p.heartbeat().isNull("focusedTerminalId"))
        p.focus(AttentionFocus(terminal = "t"))
        p.visibility(false)
        now += 200_000
        assertFalse(p.input())
        val j = p.heartbeat()
        assertTrue(j.has("focusedAgentId") && j.isNull("focusedAgentId"))
        assertEquals("t", j.str("focusedTerminalId"))
        assertFalse(j.getBoolean("appVisible"))
        assertEquals(52_000L, Instant.parse(j.str("lastActivityAt")).toEpochMilli())
        assertEquals(112_000L, Instant.parse(j.str("appVisibilityChangedAt")).toEpochMilli())
        p.visibility(true)
        assertEquals(now, Instant.parse(p.heartbeat().str("lastActivityAt")).toEpochMilli())
    }

    @Test fun noFallbackWhenDaemonHasNotAssignedDelivery() {
        assertNull(parse(notice().put("shouldNotify", false)))
        assertNull(parse(notice().apply { remove("shouldNotify") }))
        assertNull(parse(notice().put("shouldNotify", "true")))
        assertNull(parse(notice("malformed")))
        assertNull(parse(notice().apply { obj("notification").obj("data").put("serverId", "other") }))
        assertNull(parse(notice().apply { obj("notification").obj("data").put("workspaceId", "other") }))
        assertNull(parse(notice().apply { obj("notification").obj("data").put("agentId", "other") }))
    }

    @Test fun approvalsAreBoundToOriginalSessionAndPendingId() {
        val alert = parse(notice("permission"))!!
        assertTrue(alert.review)
        val route = alert.route.copy(request = "req1")
        assertEquals(route, AlertRoute.read(route.encode()))
        assertFalse(route.matchesAgent(a))
        a.put("pendingPermissions", JSONArray().put(json("id" to "req2")))
        assertFalse(route.matchesAgent(a))
        a.getJSONArray("pendingPermissions").put(json("id" to "req1"))
        assertTrue(route.matchesAgent(a))
        assertFalse(route.copy(space = "other").matchesAgent(a))
        assertFalse(route.copy(target = "other").matchesAgent(a))
        assertFalse(route.copy(terminal = true).matchesAgent(a))
        assertFalse(route.matchesAgent(a.put("archivedAt", "now")))
    }

    @Test fun separateByHostSpaceAndType() {
        val r = parse()!!.route
        assertNotEquals(r.tag, r.copy(host = "other").tag)
        assertNotEquals(r.tag, r.copy(space = "other").tag)
        assertNotEquals(r.tag, r.copy(terminal = true).tag)
        assertNotEquals(r.group, r.copy(space = "other").group)
        assertEquals(r.group, r.copy(terminal = true).group)
    }

    @Test fun duplicateSuppressesOnlySameMessage() {
        val recent = AttentionDebounce()
        val a = parse()!!
        assertTrue(recent.accept(a, 100))
        assertFalse(recent.accept(a, 15000))
        assertTrue(recent.accept(a.copy(timestamp = "new"), 15001))
        assertTrue(recent.accept(parse(notice("error"))!!, 15002))
    }

    @Test fun terminalRequiresUnambiguousWorkspace() {
        val msg = json("terminalId" to "t", "serverId" to "s", "cwd" to "dir",
            "shouldNotify" to true, "reason" to "needs_input")
        fun parse(vararg spaces: Json) = Attention.parse("terminal_attention_required",
            msg, "h", "s", emptyList(), spaces.toList())
        assertNull(parse())
        assertNull(parse(w, w))
        val event = parse(w)!!
        assertTrue(event.urgent)
        assertEquals("终端等待输入", event.title)
        msg.put("reason", "finished").put("title", "Terminal finished")
        val finished = parse(w)!!
        assertFalse(finished.urgent)
        assertEquals("终端任务已完成", finished.title)
        assertEquals("w", event.route.space)
        assertTrue(event.route.matchesTerminal(json("id" to "t", "workspaceId" to "w")))
        assertFalse(event.route.matchesTerminal(json("id" to "t", "workspaceId" to "other")))
        val d = AttentionDebounce()
        assertTrue(d.accept(event, 0))
        assertFalse(d.accept(event, 300))
        assertTrue(d.accept(event, 2600))
    }

    @Test fun actualDaemonHonorsFocusAndAlertsSubscription() {
        assumeTrue(System.getenv("PN_FIXTURE") == "1")
        runBlocking {
            val url = "127.0.0.1:" + (System.getenv("PN_PORT") ?: "7864")
            val events = Channel<Json>(Channel.UNLIMITED)
            val c = Daemon(Host.create("demo", parseEndpoint(url)), { type, p ->
                if (type == "agent_attention_required") events.trySend(p)
            })
            try {
                c.connect()
                c.subscribeSession()
                val w = c.rpc("fetch_workspaces_request", json("subscribe" to Json())).rows("entries")
                    .first { it.str("workspaceDirectory").contains("paseo-native-test-") }
                check(w.cwd.contains("paseo-native-test-"))
                c.rpc("fetch_agents_request", json("scope" to "active", "subscribe" to Json()))
                val p = MobilePresence()
                p.visibility(true)
                c.subscribeAttention(true)
                c.send("client_heartbeat", p.heartbeat())
                val a = c.rpc("agent.create.request", json(
                    "config" to json("cwd" to w.cwd, "provider" to "codex", "title" to "Notification test"),
                    "idempotencyKey" to uuid(), "clientMessageId" to uuid(), "initialPrompt" to "Hello",
                    "labels" to Json(),
                    "workspaceId" to w.id
                )).obj("agent")
                check(a.id.isNotBlank())
                try {
                    withTimeout(10000) { events.receiveAsFlow().first { it.str("agentId") == a.id } }
                    c.send("clear_agent_attention", json("agentId" to a.id, "requestId" to uuid()))
                    suspend fun post(focus: Boolean): Boolean {
                        p.focus(if (focus) AttentionFocus(agent = a.id) else AttentionFocus())
                        p.input()
                        c.send("client_heartbeat", p.heartbeat())
                        c.rpc("send_agent_message_request", json("text" to "notify smoke",
                            "agentId" to a.id, "messageId" to "msg_" + uuid().replace("-", "")))
                        return withTimeout(15000) {
                            events.receiveAsFlow().first { it.str("agentId") == a.id }.getBoolean("shouldNotify")
                        }
                    }
                    assertFalse(post(true))
                    assertTrue(post(false))
                    c.subscribeAttention(false)
                    c.subscribeAttention(false)
                } finally {
                    c.rpc("archive_agent_request", json("agentId" to a.id))
                }
            } finally {
                c.close()
            }
        }
    }
}
