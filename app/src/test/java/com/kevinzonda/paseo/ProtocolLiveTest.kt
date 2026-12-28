package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.core.protocol.searchTimeline
import com.kevinzonda.paseo.feature.chat.ArchiveHead
import com.kevinzonda.paseo.feature.chat.TimelineMatches
import com.kevinzonda.paseo.feature.host.DaemonAdmin
import com.kevinzonda.paseo.feature.host.supportsAuthentication
import com.kevinzonda.paseo.feature.tools.supportsTunnels
import com.kevinzonda.paseo.feature.workspace.canObserveSetup
import com.kevinzonda.paseo.navigation.applyDirectoryScope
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

    @Test fun linkedChannelReadsProjectedHistory() = fixture { c, info, _ ->
        assertTrue(info.canBrowseRoute(null))
        c.hostChannels.use(info, null, { type, fields -> c.rpc(type, fields) }) { channel ->
            val agents = channel.agents("检查深色模式")
            val agent = agents.first { it.title == "检查深色模式" }
            assertTrue(channel.messages(agent.id).isNotEmpty())
        }
    }

    @Test fun directoryAndArchiveSnapshots() = fixture { c, _, workspace ->
        val detail = c.rpc("fetch_workspace_request", json("workspaceId" to workspace.id))
        assertEquals(workspace.id, detail.obj("workspace").id)
        for (id in listOf(null, workspace.id)) {
            val args = if (id == null) Json() else json("workspaceId" to id)
            val type = if (id == null) "workspace.archive.sync.request" else "agent.archive.sync.request"
            val reply = c.rpc(type, json("args" to args, "subscribe" to Json()))
            ArchiveHead(id, reply)
            c.release(reply.getString("subscriptionId"))
        }
    }

    @Test fun readLocalHostSettings() = fixture { c, info, _ ->
        if (info.supportsAuthentication()) {
            val sources = c.rpc("authentication.list_sources.request", json("subscribe" to true))
            sources.getJSONArray("sources")
            c.release(sources.getString("subscriptionId"))
        }
        if (DaemonAdmin(info).diagnostics)
            assertTrue(c.rpc("diagnostics.request").str("diagnostic").isNotBlank())
        // The demo host intentionally has no speech library. Distinguish that response
        // from a protocol mismatch, transport error or denied permission.
        val catalog = SpeechModelCatalog({ info }) { type, fields -> c.rpc(type, fields) }
        try {
            catalog.list()
        } catch (unavailable: SpeechModelsUnavailable) {
            assertTrue(unavailable.message.orEmpty().isNotEmpty())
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
