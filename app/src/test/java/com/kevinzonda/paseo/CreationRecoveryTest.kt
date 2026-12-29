package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.CreationProgress
import com.kevinzonda.paseo.core.protocol.InterruptedCreation
import com.kevinzonda.paseo.core.protocol.query
import com.kevinzonda.paseo.core.protocol.recovered
import com.kevinzonda.paseo.core.protocol.recoveryProgress
import com.kevinzonda.paseo.feature.workspace.TabBook
import com.kevinzonda.paseo.feature.workspace.TabKind
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import com.kevinzonda.paseo.feature.workspace.workspaceCreationRequest
import java.io.IOException
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class CreationRecoveryTest {
    @Test fun parallelDraftsKeepTheirOwnProgressAndIgnoreStaleCleanup() {
        val client = Daemon(Host.create("test", Endpoint("ws://localhost:1")), { _, _ -> })
        try {
            val first = CreationProgress("agent", "first")
            val second = CreationProgress("agent", "second")
            val retry = CreationProgress(first.kind, first.key)
            assertTrue(client.trackCreation(first))
            assertTrue(client.trackCreation(second))
            assertFalse(client.trackCreation(retry))
            client.forgetCreation(first)
            assertTrue(client.trackCreation(retry))
            client.forgetCreation(first)
            assertSame(retry, client.creating.value["agent" to "first"])
            assertSame(second, client.creating.value["agent" to "second"])
            client.forgetCreation(retry)
            client.forgetCreation(second)
            assertTrue(client.creating.value.isEmpty())
        } finally {
            client.close()
        }
    }

    private val info = json("serverId" to "server", "features" to json("creationLifecycle" to true))
    private fun marker(kind: String = "agent", key: String = "tab"): Json {
        val progress = CreationProgress(kind, key)
        progress.update(json(
            "kind" to kind, "idempotencyKey" to key, "revision" to 3, "phase" to "accepted",
        ))
        return InterruptedCreation(progress, "server", if (kind == "agent") "w" else "", IOException())
            .marker("host", "tab")
    }

    private fun agentReceipt() = json(
        "kind" to "agent", "idempotencyKey" to "tab", "revision" to 5,
        "phase" to "completed", "workspaceId" to "w", "agentId" to "a",
        "agent" to json("id" to "a", "workspaceId" to "w"),
    )

    @Test fun checksHostServerAndDraftBeforeAnyLookup() {
        val receipt = marker()
        assertNull(receipt.recoveryProgress("other", info, "tab", "w"))
        assertNull(receipt.recoveryProgress("host", info, "other", "w"))
        assertNull(receipt.recoveryProgress("host", info, "tab", "other"))
        assertNull(marker(key = "other").recoveryProgress("host", info, "tab", "w"))
        assertNull(receipt.recoveryProgress("host", info.put("serverId", "other"), "tab", "w"))
        info.put("serverId", "server").put("permissions", JSONArray().put("workspace.write"))
        assertNull(receipt.recoveryProgress("host", info, "tab", "w"))
        info.put("permissions", JSONArray().put("workspace.read"))
        info.obj("features").put("creationLifecycle", false)
        assertNull(receipt.recoveryProgress("host", info, "tab", "w"))
    }

    @Test fun draftRoundTripKeepsOriginalLookupKeyAndNoPromptInSubscription() {
        val fields = json("prompt" to "private", "creationRecovery" to marker())
        val tab = WorkspaceTab(TabKind.Draft, "tab", draft = fields.toString())
        val saved = TabBook().enter("w", tab).encode()
        val restored = TabBook.decode(saved)["w"].current!!.fields()
        assertEquals("private", restored.str("prompt"))
        val progress = restored.obj("creationRecovery").recoveryProgress("host", info, "tab", "w")!!
        val query = progress.query(true)
        assertEquals(3, query.length())
        assertTrue(query.getBoolean("subscribe"))
        assertEquals("tab", query.getString("idempotencyKey"))
        assertEquals("agent", query.getString("kind"))
        assertFalse(progress.query(false).getBoolean("subscribe"))
    }

    @Test fun onlyDefinitiveMatchingAgentInOriginalWorkspaceOpens() {
        val saved = marker()
        val progress = saved.recoveryProgress("host", info, "tab", "w")!!
        assertNull(progress.recovered(agentReceipt().put("revision", 2), saved))
        assertNull(progress.recovered(agentReceipt().put("phase", "agent_ready"), saved))
        assertNull(progress.recovered(agentReceipt().put("outcomeUnknown", true), saved))
        assertNull(progress.recovered(agentReceipt().put("error", "failed"), saved))
        assertNull(progress.recovered(agentReceipt().put("workspaceId", "wrong"), saved))
        assertNull(progress.recovered(agentReceipt().apply { obj("agent").put("workspaceId", "wrong") }, saved))
        assertNull(progress.recovered(agentReceipt().apply { obj("agent").put("archivedAt", "today") }, saved))
        assertEquals("a", progress.recovered(agentReceipt(), saved)?.id)
    }

    @Test fun earlyEventWinsOverOlderSubscribeResponse() {
        val saved = marker()
        val progress = saved.recoveryProgress("host", info, "tab", "w")!!
        progress.update(agentReceipt())
        assertFalse(progress.update(agentReceipt().put("revision", 4).put("phase", "accepted")))
        assertEquals("a", progress.recovered(progress.latest.value!!, saved)?.id)
    }

    @Test fun workspaceNeedsItsOwnReceiptAndDirectory() {
        val key = workspaceCreationRequest("tab", "", json("kind" to "managed_directory")).str("idempotencyKey")
        val saved = marker("workspace", key)
        val progress = saved.recoveryProgress("host", info, "tab", "")!!
        assertEquals(key, progress.query(true).str("idempotencyKey"))
        assertNull(progress.recovered(agentReceipt(), saved))
        val workspace = json("id" to "new")
        val snapshot = json("kind" to "workspace", "idempotencyKey" to key, "revision" to 4,
            "phase" to "completed", "workspaceId" to "new", "workspace" to workspace)
        assertNull(progress.recovered(snapshot, saved))
        workspace.put("cwd", "/project")
        assertEquals("new", progress.recovered(snapshot, saved)?.id)
    }
}
