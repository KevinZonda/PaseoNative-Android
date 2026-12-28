package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.TrackAccess
import com.kevinzonda.paseo.core.protocol.importProviders
import com.kevinzonda.paseo.core.protocol.recentSessionFields
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class SessionToolsLiveTest {
    @Test fun loadSessionMenusFromDemoHost() {
        assumeTrue(System.getenv("PN_FIXTURE") == "1" && System.getenv("PN_DEMO") == "1")
        runBlocking {
            val endpoint = parseEndpoint("127.0.0.1:" + (System.getenv("PN_PORT") ?: "7864"))
            val client = Daemon(Host.create("test", endpoint), { _, _ -> })
            try {
                val info = client.connect()
                client.subscribeSession()
                val workspace = client.rpc("fetch_workspaces_request", json("subscribe" to Json()))
                    .rows("entries").first { it.cwd.contains("paseo-native-test-") }
                val agent = client.rpc("fetch_agents_request", json("scope" to "active", "subscribe" to Json()))
                    .rows("entries").map { it.obj("agent") }.first { it.str("workspaceId") == workspace.id }
                val providers = importProviders(client.rpc("get_providers_snapshot_request", json("cwd" to workspace.cwd)))
                assertTrue("codex" in providers)
                val history = client.rpc("fetch_recent_provider_sessions_request",
                    recentSessionFields("codex", workspace.cwd, "", 15))
                assertTrue(history.has("entries"))
                val id = json("agentId" to agent.id)
                val queue = client.rpc("agent.queue.sync.request", json("args" to id))
                assertTrue(queue.obj("snapshot").has("items"))
                val access = TrackAccess(info)
                if (access.canListBackgroundWork(agent)) {
                    val work = client.rpc("agent.background_work.list.request", json("agentId" to agent.id))
                    assertEquals(agent.id, work.str("agentId"))
                    assertTrue(work.has("items"))
                } else if (access.background) {
                    assertTrue(agent.isNull("backgroundWork"))
                    // The scripted provider can also gain an inventory on a later update.
                    assertTrue(access.canListBackgroundWork(json("backgroundWork" to json("count" to 1))))
                }
            } finally {
                client.close()
            }
        }
    }
}
