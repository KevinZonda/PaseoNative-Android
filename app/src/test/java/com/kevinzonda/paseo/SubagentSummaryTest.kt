package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.subagent.subagentSummary
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test

class SubagentSummaryTest {
    private val running = json("status" to "running")
    private val failed = json("status" to "failed")

    @Test fun failuresFromBothSourcesOutrankRunningChildren() {
        val summary = subagentSummary(listOf(running, failed), listOf(json("status" to "error"), running))
        assertEquals("error", summary.signal)
        assertEquals(2, summary.failed)
        assertEquals(2, summary.running)
    }

    @Test fun pendingChildrenTakePriorityAndAreNotCountedAsRunning() {
        val blocked = json("status" to "running", "pendingPermissions" to JSONArray().put(json("id" to "a")))
        val summary = subagentSummary(listOf(running, failed), listOf(blocked, json("attentionReason" to "permission")))
        assertEquals("approval", summary.signal)
        assertEquals(2, summary.approvals)
        assertEquals(1, summary.failed)
        assertEquals(1, summary.running)
    }

    @Test fun ordinaryActivityKeepsRunningAndIdleStates() {
        assertEquals("running", subagentSummary(emptyList(), listOf(running)).signal)
        assertEquals("idle", subagentSummary(listOf(json("status" to "completed")), emptyList()).signal)
    }
}
