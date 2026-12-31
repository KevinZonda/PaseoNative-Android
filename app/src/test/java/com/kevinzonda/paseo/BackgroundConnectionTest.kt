package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Endpoint
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.RichTransfers
import com.kevinzonda.paseo.feature.host.HostSession
import com.kevinzonda.paseo.feature.host.retryDelayMs
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class BackgroundConnectionTest {
    private val host = Host("a", "Desktop", Endpoint("ws://localhost:1"), "", "")

    @Test fun extendedBackoffKeepsInitialRecoveryQuick() {
        val first = listOf(2_000L, 4_000L, 8_000L, 16_000L, 32_000L)
        assertEquals(first, (0..4).map { retryDelayMs(it, false) })
        assertEquals(first, (0..4).map { retryDelayMs(it, true) })
        assertEquals(32_000L, retryDelayMs(1000, false))
        assertEquals(120_000L, retryDelayMs(1000, true))
    }

    @Test fun networkAvailabilityOnlyWakesAnExistingRetry() = runBlocking {
        val owner = HostSession(host)
        assertFalse(owner.wakeRetry())
        val retry = async(start = CoroutineStart.UNDISPATCHED) { owner.awaitRetry(120_000) }
        assertTrue(owner.wakeRetry())
        assertTrue(withTimeout(1000) { retry.await() })
        assertFalse(owner.wakeRetry())
        assertFalse(owner.awaitRetry(5))
    }

    @Test fun idleTeardownPreservesDirectoryAndNeverInterruptsManualOrUnpublishedConnections() {
        val owner = HostSession(host)
        val task = json("id" to "task", "workspaceId" to "w")
        owner.agents = listOf(task)
        assertFalse(owner.canPark)
        owner.loop = Job()
        assertTrue(owner.canPark)
        owner.manualRetry = true
        assertFalse(owner.canPark)
        owner.manualRetry = false
        val socket = Daemon(host, { _, _ -> })
        owner.wire = socket
        assertFalse(owner.canPark)
        owner.automaticDialStarted = 1
        assertTrue(owner.canPark)
        owner.automaticDialStarted = null
        owner.daemon = socket
        owner.refreshing = true
        assertFalse(owner.canPark)
        owner.refreshing = false
        val trial = owner.testRoute(host)
        assertFalse(owner.canPark)
        owner.releaseCandidate(trial)
        assertTrue(owner.canPark)
        owner.stop()
        assertTrue(socket.closed.isCompleted)
        assertFalse(owner.canPark)
        assertSame(task, owner.findAgent("w", "task"))
    }

    @Test fun binaryReadCountsAsOutstandingUntilCancellation() = runBlocking {
        val files = RichTransfers { _, _ -> }
        val request = launch(start = CoroutineStart.UNDISPATCHED) { files.read("/project", "image.png", 1024) }
        assertTrue(files.busy)
        request.cancelAndJoin()
        assertFalse(files.busy)
    }
}
