package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.CreationProgress
import com.kevinzonda.paseo.core.protocol.archiveFailures
import com.kevinzonda.paseo.core.protocol.archiveRequest
import com.kevinzonda.paseo.core.protocol.checkedResume
import com.kevinzonda.paseo.core.protocol.resumableHandle
import com.kevinzonda.paseo.feature.chat.checkedArchiveIds
import com.kevinzonda.paseo.feature.host.WorkerAction
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SessionOperationsTest {
    @Test fun receiptMustMatchKindKeyRevisionAndAgent() {
        val progress = CreationProgress("agent", "key")
        val receipt = json(
            "kind" to "agent", "idempotencyKey" to "key", "revision" to 3,
            "phase" to "completed", "agentId" to "a", "agent" to json("id" to "a"),
        )
        assertNull(progress.completed(receipt.put("kind", "workspace")))
        assertNull(progress.completed(receipt.put("kind", "agent").put("idempotencyKey", "other")))
        assertEquals("a", progress.completed(receipt.put("idempotencyKey", "key"))?.id)
        assertNull(progress.completed(receipt.put("revision", 2)))
        assertNull(progress.completed(receipt.put("revision", 4).put("outcomeUnknown", true)))
        assertNull(progress.completed(receipt.put("revision", 5).put("outcomeUnknown", false).put("agentId", "b")))
    }

    @Test fun batchArchiveRechecksWaitingAndWorkspaceAndIgnoresTerminals() {
        val agent = json("id" to "a", "workspaceId" to "w", "status" to "idle")
        val rows = listOf(agent)
        val ids = setOf("a")
        assertEquals(0, archiveRequest(checkedArchiveIds("w", ids, rows)).getJSONArray("terminalIds").length())
        assertThrows(IllegalStateException::class.java) { checkedArchiveIds("different", ids, rows) }
        agent.put("waitingOn", 1)
        assertThrows(IllegalStateException::class.java) { checkedArchiveIds("w", ids, rows) }
        agent.put("waitingOn", 0).put("background", true)
        assertThrows(IllegalStateException::class.java) { checkedArchiveIds("w", ids, rows) }
        assertEquals(ids, Json().archiveFailures(ids))
        assertTrue(json("agents" to JSONArray().put(json("agentId" to "a", "archivedAt" to "now")))
            .archiveFailures(ids).isEmpty())
    }

    @Test fun providerProcessRequiresTheReviewedHandleAndDirectory() {
        val handle = json("sessionId" to "s", "provider" to "codex")
        val agent = json("id" to "a", "workspaceId" to "w", "cwd" to "/test", "archivedAt" to "now",
            "status" to "closed", "provider" to "codex", "persistence" to handle)
        val fresh = Json(agent.toString())
        assertEquals("s", agent.checkedResume(fresh).obj("handle").str("sessionId"))
        assertThrows(IllegalStateException::class.java) { agent.checkedResume(fresh.put("cwd", "/other")) }
        fresh.put("cwd", "/test").obj("persistence").put("sessionId", "other")
        assertThrows(IllegalStateException::class.java) { agent.checkedResume(fresh) }
        assertNull(agent.put("archivedAt", "").resumableHandle())
    }

    @Test fun stoppingRequiresAnUnmanagedHostAndTerminalPreservation() {
        val features = json("daemonStatusRpc" to true)
        val info = json("features" to features)
        assertFalse(WorkerAction.Stop.supported(info))
        features.put("terminalsSurviveRestart", true)
        assertTrue(WorkerAction.Stop.supported(info))
        assertFalse(WorkerAction.Stop.supported(info.put("desktopManaged", true)))
        info.put("desktopManaged", false).put("permissions", JSONArray().put("daemon.read"))
        assertFalse(WorkerAction.Stop.supported(info))
    }
}
