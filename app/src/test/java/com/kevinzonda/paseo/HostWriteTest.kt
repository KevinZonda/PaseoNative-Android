package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.problem
import com.kevinzonda.paseo.feature.composer.RequestTimeout
import com.kevinzonda.paseo.feature.host.HostWrite
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HostWriteTest {
    @Test fun cloneRetainsResultForReopenedSheet() = runBlocking {
        val clone = HostWrite<Json>("/projects/repo")
        val response = CompletableDeferred<Json>()
        val task = launch(start = CoroutineStart.UNDISPATCHED) {
            clone.submit("unknown", "failed", { false }) { response.await() }
        }
        assertTrue(clone.pending)
        assertNull(clone.value)
        val project = json("projectId" to "repo")
        response.complete(project)
        task.join()
        assertFalse(clone.pending)
        assertSame(project, clone.value)
        assertTrue(clone.problem.isEmpty())
    }

    @Test fun timeoutAndDisconnectRequireCheckingTheTunnelList() = runBlocking {
        for (disconnected in listOf(false, true)) {
            val change = HostWrite<Unit>("localhost:3000")
            change.submit("unknown", "failed", { disconnected }) {
                if (disconnected) throw IOException("offline")
                throw RequestTimeout("tunnel.exposure.open.request")
            }
            assertFalse(change.pending)
            assertNull(change.value)
            assertEquals("unknown", change.status)
        }
    }

    @Test fun cancellationCannotKeepTheHostBusyOrReportSuccess() = runBlocking {
        val change = HostWrite<Unit>("localhost:3000")
        val task = launch(start = CoroutineStart.UNDISPATCHED) {
            change.submit("unknown", "failed", { false }) { CompletableDeferred<Unit>().await() }
        }
        task.cancelAndJoin()
        assertTrue(task.isCancelled)
        assertFalse(change.pending)
        assertEquals("unknown", change.problem)
    }
}
