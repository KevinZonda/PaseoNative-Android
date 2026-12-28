package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class DemoSessionTest {
    @Test
    fun subagentTimelineAndUsageScope() {
        assumeTrue(System.getenv("PN_FIXTURE") == "1" && System.getenv("PN_DEMO") == "1")
        runBlocking {
            val update = CompletableDeferred<Json>()
            val global = CopyOnWriteArrayList<String>()
            val host =
                Host.create(
                    "demo",
                    parseEndpoint("127.0.0.1:" + (System.getenv("PN_PORT") ?: "7864")),
                )
            val daemon =
                Daemon(
                    host,
                    { type, p ->
                        if (
                            type == "agent.provider_subagents.update" &&
                                p.str("kind") == "timeline" &&
                                p.str("subagentId") == "event_probe"
                        )
                            update.complete(p)
                        if (type == "usage.list_reports.update") global.add(p.obj("report").id)
                    },
                )
            try {
                daemon.connect()
                daemon.subscribeSession()
                val workspaces =
                    daemon
                        .rpc("fetch_workspaces_request", json("subscribe" to Json()))
                        .rows("entries")
                assertTrue(
                    workspaces.size >= 2 &&
                        workspaces.all {
                            it.str("workspaceDirectory").contains("paseo-native-test-")
                        }
                )
                val agents =
                    daemon
                        .rpc(
                            "fetch_agents_request",
                            json("scope" to "active", "subscribe" to Json()),
                        )
                        .rows("entries")
                        .map { it.obj("agent") }
                val primary = agents.first { it.str("title") == "离线会话与重连" }
                val probe = agents.first { it.str("title") == "子代理事件测试" }
                val subs =
                    daemon
                        .rpc(
                            "agent.provider_subagents.list.request",
                            json("parentAgentId" to primary.id),
                        )
                        .rows("subagents")
                val child = subs.single { it.id == "offline_sessions" }
                assertEquals("running", child.str("status"))
                val history =
                    daemon.rpc(
                        "agent.provider_subagents.timeline.get.request",
                        json(
                            "parentAgentId" to primary.id,
                            "subagentId" to child.id,
                            "direction" to "tail",
                            "limit" to 30,
                        ),
                    )
                assertTrue(history.rows("rows").any { it.obj("item").str("text").contains("消息去重") })
                val account = async {
                    daemon
                        .rpc("usage.list_reports.request", json("agentId" to primary.id))
                        .rows("reports")
                        .single()
                }
                val empty = async {
                    daemon
                        .rpc("usage.list_reports.request", json("agentId" to probe.id))
                        .rows("reports")
                }
                daemon.rpc("usage.list_reports.request")
                assertEquals(setOf("codex-Work", "claude-Personal"), global.toSet())
                assertTrue(empty.await().isEmpty())
                assertEquals("codex-Demo", account.await().id)
                assertEquals(
                    37,
                    account.await().obj("report").rows("windows").first().getInt("usedPct"),
                )
                val fresh =
                    daemon
                        .rpc(
                            "usage.list_reports.request",
                            json("agentId" to primary.id, "forceRefresh" to true),
                        )
                        .rows("reports")
                        .single()
                assertEquals(38, fresh.obj("report").rows("windows").first().getInt("usedPct"))
                assertEquals(2, global.size)
                assertEquals(160000, primary.obj("lastUsage").optInt("contextWindowUsedTokens"))
                daemon.rpc(
                    "send_agent_message_request",
                    json(
                        "text" to "pn-demo-update",
                        "agentId" to probe.id,
                        "messageId" to "msg_" + uuid().replace("-", ""),
                        "activeTurnBehavior" to "interrupt",
                    ),
                )
                val live = withTimeout(8000) { update.await() }
                assertEquals(probe.id, live.str("parentAgentId"))
                assertEquals("Live update", live.obj("item").str("text"))
            } finally {
                daemon.close()
            }
        }
    }
}
