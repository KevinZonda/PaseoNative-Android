package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.ScheduleAction
import org.junit.Assert.*
import org.junit.Test

class ScheduleApiTest {
    @Test fun deleteAndUpdateAcknowledgementsAreNotInterchangeable() {
        val deleted = json("scheduleId" to "a")
        val updated = json("schedule" to json("id" to "a"))
        ScheduleAction.Delete.verify("a", deleted)
        assertThrows(IllegalStateException::class.java) { ScheduleAction.Delete.verify("a", updated) }
        assertThrows(IllegalStateException::class.java) { ScheduleAction.Delete.verify("b", deleted) }
        for (action in listOf(ScheduleAction.Pause, ScheduleAction.Resume, ScheduleAction.RunOnce)) {
            action.verify("a", updated)
            assertThrows(IllegalStateException::class.java) { action.verify("a", deleted) }
            assertThrows(IllegalStateException::class.java) { action.verify("b", updated) }
        }
    }

    @Test fun onlyManualRunsUseTheLongExecutionTimeout() {
        assertEquals("schedule/run-once", ScheduleAction.RunOnce.method)
        for (action in ScheduleAction.entries) {
            assertEquals(if (action == ScheduleAction.RunOnce) 3_600_000L else 30_000L, action.timeoutMs)
        }
    }
}
