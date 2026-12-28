package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.notifications.*
import org.junit.Assert.*
import org.junit.Test

class NotificationRoutingTest {
    private val a = HostTasks("a", "A", listOf("running A"))
    private val b = HostTasks("b", "B", emptyList())
    private val offline = a.copy(tasks = emptyList(), offlineAt = 100)

    @Test fun idleHostCannotEndProgressForReconnectingHost() {
        val tracked = TrackedTasks()
        assertNull(tracked.update(listOf(offline, b), 0))
        assertEquals(listOf("running A"), tracked.update(listOf(a, b), 50)!!.tasks)
        val reconnect = tracked.update(listOf(offline, b), 100)!!
        assertTrue(reconnect.reconnecting)
        assertEquals(listOf("A"), reconnect.waitingHosts)
        assertEquals(60_100L, tracked.nextExpiry)
        assertFalse(tracked.update(listOf(a, b), 101)!!.reconnecting)
        assertNull(tracked.update(listOf(b), 102))
        assertNull(tracked.update(listOf(offline, b), 103))
    }

    @Test fun oneOfflineHostExpiresWithoutStoppingRemainingLiveTasks() {
        val tracked = TrackedTasks()
        val live = b.copy(tasks = listOf("running B"))
        tracked.update(listOf(a, live), 0)
        val mixed = tracked.update(listOf(offline, live), 60_099)!!
        assertFalse(mixed.reconnecting)
        assertEquals(listOf("running B"), mixed.tasks)
        assertEquals(listOf("A"), mixed.waitingHosts)
        assertEquals(TaskProgress(live.tasks, false), tracked.update(listOf(offline, live), 60_100))
        assertNull(tracked.nextExpiry)
    }

    @Test fun crossHostNotificationWaitsForIdleAndValidatesOnlyAfterConnection() {
        val route = AlertRoute("b", "workspace", "agent", false, "permission")
        assertEquals(AlertStep.Wait, route.nextStep(true, true, "a", true))
        assertEquals(AlertStep.Wait, route.nextStep(false, false, "a", true))
        assertEquals(AlertStep.Connect, route.nextStep(true, false, "a", false))
        assertEquals(AlertStep.Wait, route.nextStep(true, false, "b", false))
        assertEquals(AlertStep.Open, route.nextStep(true, false, "b", true))
    }
}
