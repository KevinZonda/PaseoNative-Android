package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class AgentApiTest {
    @Test fun withdrawingAQueuedMessageNeverRequestsAnInterrupt() {
        val withdraw = QueueAction.Withdraw
        val fields = withdraw.fields("chat", "msg")
        assertEquals("agent.queue.withdraw.request", withdraw.request)
        assertEquals("chat", fields.str("agentId"))
        assertEquals("msg", fields.str("messageId"))
        assertFalse(fields.has("activeTurnBehavior"))
        val reply = json("withdrawn" to true)
        assertTrue(withdraw.confirmed(reply))
        assertFalse(QueueAction.Promote.confirmed(reply))
        assertEquals("interrupt", QueueAction.Promote.fields("chat", "msg").str("activeTurnBehavior"))
    }

    @Test fun subagentTimelineStartsAtTailAndPaginatesOnlyWithACursor() {
        val tail = subagentPageFields("parent", "child", null)
        assertEquals("parent", tail.str("parentAgentId"))
        assertEquals("child", tail.str("subagentId"))
        assertEquals("tail", tail.str("direction"))
        assertEquals(80, tail.getInt("limit"))
        assertFalse(tail.has("cursor"))
        val cursor = json("seq" to 11, "epoch" to "e")
        val page = subagentPageFields("parent", "child", cursor)
        assertEquals("before", page.str("direction"))
        assertEquals(60, page.getInt("limit"))
        assertSame(cursor, page.obj("cursor"))
    }

    @Test fun heartbeatActionsRejectReassignmentAndStaleSelections() {
        fun task(agent: String = "a", stamp: String = "v1", status: String = "paused") = json(
            "id" to "job", "updatedAt" to stamp, "status" to status,
            "target" to json("type" to "agent", "agentId" to agent),
        )
        val selected = task()
        verifyHeartbeat(task(), selected, "a")
        for (invalid in listOf(task("b"), task(stamp = "v2"), task(status = "deleted"), task().put("id", "other"))) {
            assertThrows(IllegalStateException::class.java) { verifyHeartbeat(invalid, selected, "a") }
        }
    }

    @Test fun archivedSessionCursorCannotRepeatAndForeignRowsAreIgnored() {
        fun entry(id: String, workspace: String) =
            json("agent" to json("id" to id, "workspaceId" to workspace, "archivedAt" to "then"))
        val reply = json(
            "entries" to JSONArray().put(entry("a", "here")).put(entry("b", "there")),
            "pageInfo" to json("hasMore" to true, "nextCursor" to "next"),
        )
        val first = sessionArchivePage(reply, "here", null)
        assertEquals(listOf("a"), first.rows.map { it.id })
        assertTrue(first.more)
        assertFalse(sessionArchivePage(reply, "here", first.cursor).more)
        assertThrows(IllegalStateException::class.java) { sessionArchivePage(Json(), "here", null) }
    }

    @Test fun workspaceArchivePageRequiresAnIdentityAndArchiveTimestamp() {
        val valid = json("workspaceId" to "w", "archivedAt" to "then")
        val rows = JSONArray().put(json("workspaceId" to "pending")).put(valid).put(json("archivedAt" to "then"))
        val page = workspaceArchivePage(json("workspaces" to rows, "hasMore" to true))
        assertEquals(listOf(valid), page.rows)
        assertTrue(page.more)
        assertThrows(IllegalStateException::class.java) { workspaceArchivePage(Json()) }
    }
}
