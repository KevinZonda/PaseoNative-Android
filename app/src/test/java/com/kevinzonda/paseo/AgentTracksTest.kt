package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class AgentTracksTest {
    private val features = json(
        "agentBackgroundWork" to true, "agentBackgroundWorkStop" to true, "agentDetach" to true,
        "providerSubagents" to true, "providerSubagentArchive" to true, "liveHeartbeats" to true,
    )
    private val full = TrackAccess(json("features" to features))
    private val read = TrackAccess(json("features" to features,
        "permissions" to JSONArray(listOf("workspace.read"))))

    @Test fun capabilitiesAndTokenAreBothRequired() {
        val item = json("kind" to "shell", "id" to "worker", "canStop" to true)
        assertFalse(item.stoppable(full))
        item.put("stopToken", "test")
        assertTrue(item.stoppable(full))
        assertTrue(read.background)
        assertFalse(item.stoppable(read))
        assertFalse(read.detach || read.archiveManaged || read.archiveProvider || read.schedules)
        assertTrue(full.live && full.detach && full.archiveProvider)
        val legacy = TrackAccess(Json())
        assertFalse(legacy.background || legacy.detach || legacy.archiveProvider)
        assertTrue(legacy.schedules)
        assertFalse(item.put("kind", "heartbeat").stoppable(full))
    }

    @Test fun workEventsDoNotCrossChats() {
        val state = AgentTracks()
        state.watched = "A"
        val payload = json("agentId" to "A", "items" to JSONArray(listOf(
            json("id" to "one", "kind" to "heartbeat"), json("id" to "two", "kind" to "future"),
        )))
        state.accept("agent.background_work.update", payload)
        state.accept("agent.background_work.update", json("agentId" to "B"))
        assertEquals(listOf("two"), backgroundItems(state.work!!, "A").map { it.id })
        assertTrue(runCatching { backgroundItems(payload, "B") }.isFailure)
        state.clearWork()
        state.accept("agent.background_work.update", payload)
        assertNull(state.work)
    }

    @Test fun schedulesAreScopedAndPausedComesLast() {
        fun beat(id: String, who: String, status: String, time: String) = json(
            "id" to id, "target" to json("type" to "agent", "agentId" to who),
            "status" to status, "nextRunAt" to time,
        )
        val result = agentHeartbeats(listOf(
            beat("p", "a", "paused", ""),
            beat("d", "a", "completed", ""),
            beat("x", "b", "active", ""),
            beat("sun", "a", "active", "2026-09-27T18:00:00Z"),
            beat("mon", "a", "active", "2026-09-28T01:00:00+08:00"),
        ), "a")
        assertEquals(listOf("mon", "sun", "p"), result.map { it.id })
    }

    private fun child(id: String) = json("id" to id, "status" to "idle",
        "labels" to json("paseo.parent-agent-id" to "parent"))

    @Test fun eligibilityExcludesWaitingActiveAndForeignAgents() {
        val a = child("a")
        assertTrue(a.managedChild("host", "parent"))
        assertFalse(a.managedChild("host", "other"))
        a.obj("labels").put("paseo.parent-server-id", "foreign")
        assertFalse(a.managedChild("host", "parent"))
        assertTrue(child("closed").put("status", "closed").finishedManaged)
        assertFalse(child("running").put("status", "running").finishedManaged)
        assertFalse(child("turn").put("activeTurn", Json()).finishedManaged)
        assertFalse(child("waiting").put("waitingOn", 1).finishedManaged)
        assertFalse(child("bg").put("backgroundWork", json("count" to 1)).finishedManaged)
        assertFalse(child("failed").put("status", "failed").put("marker", true).finishedProvider)
    }

    @Test fun bulkRechecksEachManagedTargetAndUsesOnlyConfirmedProviderIds() = runBlocking {
        val managed = listOf(child("idle"), child("resumed"), child("detached"))
        val provider = listOf("one", "two").map { json("id" to it, "status" to "completed") }
        val done = finishedChildren(managed, provider, full)
        val removed = mutableListOf<String>()
        val result = archiveChildren("parent", "host", done, { done }, { type, args ->
            val id = args.str("agentId")
            when (type) {
                "agent.provider_subagents.archive.request" -> {
                    assertEquals(listOf("one", "two"), args.values("subagentIds"))
                    json("parentAgentId" to "parent", "archived" to JSONArray(listOf(
                        json("subagentId" to "one", "archivedAt" to "stamp"),
                        json("subagentId" to "other", "archivedAt" to "stamp"),
                    )), "skippedIds" to JSONArray(listOf("two")))
                }
                "fetch_agent_request" -> json("agent" to when (id) {
                    "resumed" -> child(id).put("status", "running")
                    "detached" -> child(id).put("labels", Json())
                    else -> child(id)
                })
                "archive_agent_request" -> {
                    assertEquals("idle", id)
                    json("agentId" to id, "archivedAt" to "stamp")
                }
                else -> error(type)
            }
        }) { id, _ -> removed.add(id) }
        assertEquals(listOf("one", "idle"), removed)
        assertTrue(result.contains("3 个未归档"))
    }
}