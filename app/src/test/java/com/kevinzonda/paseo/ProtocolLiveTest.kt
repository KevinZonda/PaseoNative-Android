package com.kevinzonda.paseo

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Only the disposable demonstration host. Avoid provider calls or changes to user repositories. */
class ProtocolLiveTest {
    private fun fixture(check: suspend (Daemon, Json, Json) -> Unit) {
        assumeTrue(System.getenv("PN_FIXTURE") == "1" && System.getenv("PN_DEMO") == "1")
        runBlocking {
            val endpoint = parseEndpoint("127.0.0.1:" + (System.getenv("PN_PORT") ?: "7864"))
            val c = Daemon(Host.create("test", endpoint), { _, _ -> })
            try {
                val info = c.connect()
                c.subscribeSession()
                val spaces = c.rpc("fetch_workspaces_request", Json().apply { applyDirectoryScope(true, info) })
                val workspace = spaces.rows("entries").first { it.cwd.contains("paseo-native-test-") }
                check(c, info, workspace)
            } finally {
                c.close()
            }
        }
    }

    @Test fun searchAndOutlineShareAnEpoch() = fixture { c, info, workspace ->
        val agents = c.rpc("fetch_agents_request", Json().apply { applyDirectoryScope(false, info) })
        val agent = agents.rows("entries").map { it.obj("agent") }.first {
            it.str("workspaceId") == workspace.id && it.str("title") == "检查深色模式"
        }
        val outline = c.searchTimeline(agent.id, "", null)
        val epoch = outline.getString("epoch")
        assertTrue(TimelineMatches().append(outline, agent.id, epoch, "").hits.isNotEmpty())
        val query = "单元测试"
        val page = c.searchTimeline(agent.id, query, null)
        assertTrue(TimelineMatches().append(page, agent.id, epoch, query).hits.isNotEmpty())
    }

    @Test fun hostToolsUseReadOnlyRequests() = fixture { c, info, _ ->
        assertTrue(info.canReadHostDirectory())
        c.rpc(HubRequest.DIRECTORY).getJSONObject("directory")
        c.rpc(HubRequest.STATUS).getJSONObject("status")
        if (info.supportsTunnels()) {
            c.rpc("tunnel.providers.list.request").getJSONArray("providers")
            val exposures = c.rpc("tunnel.exposures.list.request", json("observe" to true))
            exposures.getJSONArray("exposures")
            c.release(exposures.str("subscriptionId"))
        }
        if (McpAccess(info).status) {
            val result = c.rpc("mcp_server.get_status.request", json("observe" to true))
            result.getJSONObject("status").mcpConfig()
            c.release(result.str("subscriptionId"))
        }
    }

    @Test fun providerReferencesAndWorkspaceSetup() = fixture { c, info, workspace ->
        val first = c.rpc("get_providers_snapshot_request", json("cwd" to workspace.cwd))
        val hash = first.getString("snapshotHash")
        val args = json("cwd" to workspace.cwd)
        val next = c.rpc("get_providers_snapshot_request", args)
        assertEquals(hash, args.getString("ifNoneMatch"))
        assertTrue(importProviders(first).isNotEmpty())
        assertEquals(importProviders(first), importProviders(next))
        assertTrue(info.canObserveSetup())
        val setup = c.rpc("workspace.setup.subscribe.request", json("workspaceId" to workspace.id))
        assertTrue(setup.has("snapshot"))
        c.release(setup.getString("subscriptionId"))
        c.listGitStashes(workspace.cwd)
    }
}
