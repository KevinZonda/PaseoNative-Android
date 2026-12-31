package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.chat.HistorySaveBatch
import com.kevinzonda.paseo.feature.chat.TimelinePublishBatch
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test

class HistorySaveBatchTest {
    private class Fixture(scope: CoroutineScope) {
        var now = 0L
        var revision = 0
        val writes = mutableListOf<Int>()
        val sleeps = mutableListOf<Long>()
        val wake = Channel<Unit>()
        val batch = HistorySaveBatch(
            scope = { scope },
            save = { writes.add(revision) },
            now = { now },
            wait = {
                sleeps.add(it)
                wake.receive()
            },
        )
        val renders = mutableListOf<Int>()
        val frameWaits = mutableListOf<Long>()
        val frame = Channel<Unit>()
        val updates = TimelinePublishBatch(
            launch = { block -> scope.launch { block() } },
            render = { renders.add(revision) },
            writes = batch,
            wait = {
                frameWaits.add(it)
                frame.receive()
            },
        )

        fun update(at: Long) {
            now = at
            revision++
            batch.request()
        }

        suspend fun tick(at: Long) {
            now = at
            wake.send(Unit)
            yield()
        }
    }

    @Test(timeout = 3000)
    fun stoppedTextStreamCheckpointsWithoutRenderingThenResumesAtLatestRevision() = runBlocking {
        val f = Fixture(this)
        f.updates.backgroundChanged(true)
        for (time in 0L..14_000L step 1_000L) {
            f.now = time
            f.revision++
            f.updates.request("assistant_message", tracking = true)
            if (time == 0L) yield() else if (time % 3_000L == 0L) f.tick(time)
        }
        assertTrue(f.writes.isEmpty())
        f.tick(15_000)
        assertEquals(listOf(15), f.writes)
        assertEquals(listOf(3_000L, 3_000L, 3_000L, 3_000L, 3_000L), f.sleeps)
        assertTrue(f.frameWaits.isEmpty())
        assertTrue(f.renders.isEmpty())
        f.updates.backgroundChanged(false)
        assertEquals(listOf(15), f.renders)
        f.revision++
        f.updates.request()
        yield()
        assertEquals(listOf(40L), f.frameWaits)
        f.frame.send(Unit)
        yield()
        f.updates.backgroundChanged(true)
        assertEquals(listOf(15, 16), f.renders)
        assertEquals(f.renders, f.writes)
    }

    @Test(timeout = 3000)
    fun trackingToolsAreBatchedAndSendEchoFlushesWithoutWaitingForAnotherFrame() = runBlocking {
        val f = Fixture(this)
        f.updates.backgroundChanged(true)
        f.updates.request("tool_call", tracking = false)
        yield()
        assertTrue(f.frameWaits.isEmpty())
        repeat(20) {
            f.revision++
            f.updates.request("tool_call", tracking = true)
        }
        yield()
        assertEquals(listOf(1_000L), f.frameWaits)
        f.frame.send(Unit)
        yield()
        assertEquals(listOf(20), f.renders)
        f.revision++
        f.updates.request("tool_call", tracking = true)
        yield()
        f.revision++
        f.updates.request("user_message")
        assertEquals(listOf(20, 22), f.renders)
        assertEquals(listOf(22), f.writes)
        f.updates.backgroundChanged(false)
        assertEquals(listOf(20, 22), f.renders)
        assertEquals(listOf(22), f.writes)
    }

    @Test(timeout = 3000)
    fun disconnectAndSwitchCanFlushOrDiscardPendingSnapshotsWithoutReplayingThem() = runBlocking {
        val f = Fixture(this)
        f.updates.request()
        f.updates.backgroundChanged(true)
        f.revision++
        f.updates.request("assistant_message")
        f.updates.flush()
        f.batch.flush()
        f.revision++
        f.updates.request("assistant_message")
        f.batch.flush()
        f.updates.cancel()
        f.updates.backgroundChanged(false)
        assertEquals(listOf(0, 1), f.renders)
        assertEquals(listOf(0, 1, 2), f.writes)
    }

    @Test(timeout = 3000)
    fun quietPeriodWritesOnlyLatestRevision() = runBlocking {
        val f = Fixture(this)
        f.update(0)
        yield()
        f.update(400)
        f.update(610)
        f.tick(700)
        assertTrue(f.writes.isEmpty())
        assertEquals(listOf(700L, 610L), f.sleeps)
        f.tick(1310)
        f.batch.flush()
        assertEquals(listOf(3), f.writes)
    }

    @Test(timeout = 3000)
    fun continuousStreamCheckpointsAndRestartsItsWindow() = runBlocking {
        val f = Fixture(this)
        f.update(0)
        yield()
        for (time in 700L..4900L step 700L) {
            f.update(time - 50)
            f.tick(time)
        }
        assertTrue(f.writes.isEmpty())
        assertEquals(100L, f.sleeps.last())
        f.update(4999)
        f.tick(5000)
        assertEquals(listOf(9), f.writes)
        f.update(5100)
        yield()
        f.tick(5800)
        assertEquals(listOf(9, 10), f.writes)
    }

    @Test(timeout = 3000)
    fun completionAndPurgeRetireTheOldTimerAndNeverReplayIt() = runBlocking {
        val f = Fixture(this)
        f.update(0)
        yield()
        f.batch.saveNow()
        f.batch.flush()
        f.update(50)
        yield()
        f.batch.cancel()
        f.batch.flush()
        assertEquals(listOf(1), f.writes)
        f.update(100)
        yield()
        f.tick(800)
        assertEquals(listOf(1, 3), f.writes)
    }

    @Test(timeout = 3000)
    fun switchingSessionCanFlushBeforeFirstRenderEvenAfterScopeCancellation() = runBlocking {
        val session = Job(coroutineContext[Job])
        val f = Fixture(this + session)
        f.update(0)
        session.cancel()
        f.batch.flush()
        f.batch.flush()
        assertEquals(listOf(1), f.writes)
    }
}
