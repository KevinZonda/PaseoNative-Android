package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.preference.ChatDisplay
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.chat.StreamProjection
import com.kevinzonda.paseo.feature.chat.streamRows
import com.kevinzonda.paseo.feature.subagent.*
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SubagentsTest {
    private val state = Subagents().apply { bind("host", "parent") }

    private fun child(id: String = "worker", status: String = "running", second: Int = 0) =
        json(
            "id" to id,
            "provider" to "codex",
            "parentAgentId" to "parent",
            "status" to status,
            "title" to "离线记录",
            "toolCallId" to "call-$id",
            "createdAt" to "2026-11-25T00:00:00Z",
            "updatedAt" to "2026-11-25T00:01:${second.toString().padStart(2,'0')}Z",
        )

    private fun upsert(row: Json) = state.accept(json("kind" to "upsert", "subagent" to row))

    private fun marker() =
        Entry(
            "tool",
            json(
                "type" to "tool_call",
                "callId" to "call-worker",
                "status" to "completed",
                "detail" to
                    json(
                        "type" to "sub_agent",
                        "childSessionId" to "remote-id",
                        "description" to "测试离线缓存",
                    ),
            ),
            "",
            1,
        )

    private fun item(seq: Int) = json("type" to "user_message", "text" to "message-$seq")

    private fun frame(seq: Int, content: Json = item(seq)) =
        json(
            "kind" to "timeline",
            "parentAgentId" to "parent",
            "subagentId" to "worker",
            "seq" to seq,
            "epoch" to "e",
            "item" to content,
        )

    private fun page(first: Int, last: Int) =
        json(
            "epoch" to "e",
            "startCursor" to json("epoch" to "e", "seq" to first),
            "endCursor" to json("epoch" to "e", "seq" to last),
            "hasOlder" to (first > 1),
            "rows" to
                JSONArray(
                    (first..last).map { json("seqStart" to it, "seqEnd" to it, "item" to item(it)) }
                ),
        )

    @Test fun batchStaysWithParentAcrossChildDetailAndDismissal() = runBlocking {
        state.showList()
        val operation = state.operation
        val release = CompletableDeferred<Unit>()
        val batch = launch(start = CoroutineStart.UNDISPATCHED) {
            operation.execute {
                operation.progress(1, 2)
                release.await()
                "done"
            }
        }
        state.showChild("worker")
        assertTrue(state.operation.busy)
        state.dismiss()
        state.showList()
        assertTrue(state.operation.message.contains("1 / 2"))
        state.operation.execute { fail("Duplicate submission"); "" }
        release.complete(Unit)
        batch.join()
        assertFalse(state.operation.busy)
        assertEquals("done", state.operation.message)
        state.bind("other", "parent")
        assertNotSame(operation, state.operation)
        assertEquals("", state.operation.message)
    }

    @Test
    fun acceptsOnlyTheActiveParentsProviderAndClearsOnHostSwitch() {
        upsert(child().put("parentAgentId", "other"))
        assertTrue(state.all.isEmpty())
        upsert(child())
        state.showChild("worker")
        state.bind("another", "parent")
        assertFalse(state.visible)
        assertTrue(state.all.isEmpty())
        state.clear()
        upsert(child())
        assertTrue(state.all.isEmpty())
    }

    @Test
    fun launcherCompletionDoesNotFinishWorkerAndDescriptorReplacesProvisionalId() {
        val marker = marker()
        state.observeLaunches(listOf(marker))
        assertNull(state.launchStatus(marker))
        assertEquals("unknown", state.all.single().str("status"))
        state.openLaunch(marker)
        assertEquals("remote-id", state.selected)
        upsert(child())
        assertEquals("worker", state.selected)
        assertTrue(state.all.single().runningChild)
        assertEquals("running", state.launchStatus(marker))
        state.openLaunch(marker)
        assertEquals("worker", state.selected)
    }

    @Test
    fun launchStatusMatchesSessionUntilCallIsResolvedAndIgnoresOldEvents() {
        val row = marker()
        upsert(child("remote-id", "canceled").put("toolCallId", ""))
        assertEquals("canceled", state.launchStatus(row))
        upsert(child(status = "failed", second = 2))
        upsert(child(status = "running", second = 1))
        assertEquals("failed", state.launchStatus(row))
        state.bind("host", "another-parent")
        assertNull(state.launchStatus(row))
    }

    @Test
    fun removeDoesNotResurrectFromOldLaunchOnNextParentDelta() {
        val marker = marker()
        state.observeLaunches(listOf(marker))
        upsert(child())
        state.openLaunch(marker)
        state.accept(
            json("kind" to "remove", "subagentId" to "worker", "parentAgentId" to "parent")
        )
        state.observeLaunches(listOf(marker))
        assertEquals("", state.selected)
        assertNull(state.launchStatus(marker))
        assertTrue(state.all.isEmpty())
        state.openLaunch(marker)
        assertTrue(state.all.isEmpty())
        upsert(child(second = 3))
        assertTrue(state.all.single().runningChild)
    }

    @Test
    fun childStatusSurvivesParentCompletionAndIgnoresStaleUpserts() {
        upsert(child())
        state.accept(
            frame(
                1,
                json(
                    "type" to "tool_call",
                    "status" to "running",
                    "detail" to json("type" to "read", "filePath" to "folder/Cache.kt"),
                ),
            )
        )
        assertEquals("读取 Cache.kt", state.nowDoing("worker"))
        upsert(child(status = "completed", second = 16))
        upsert(child(second = 1))
        assertEquals("", state.nowDoing("worker"))
        assertFalse(state.all.single().runningChild)
        assertEquals("1 分 16 秒", childElapsed(state.all.single(), 0L))
        assertEquals(
            "4 秒",
            childElapsed(child(), Instant.parse("2026-11-25T00:00:04Z").toEpochMilli()),
        )
    }

    @Test
    fun nestedParentReturnsToTheCallingWorkerThenToTheChat() {
        upsert(child())
        upsert(child("inner", "failed").put("parentSubagentId", "worker"))
        state.showChild("inner")
        state.openParent()
        assertEquals("worker", state.selected)
        state.openParent()
        assertFalse(state.visible)
        assertEquals(2, state.all.size)
    }

    @Test
    fun childTailReplaysLiveUpdatesAndDeduplicatesEchoes() {
        val log = SubagentLog()
        log.begin(false)
        log.live(frame(2))
        log.live(frame(3))
        assertTrue(log.install(page(1, 2), false))
        log.finish()
        log.live(frame(3))
        log.live(frame(4))
        assertEquals(listOf(1L, 2L, 3L, 4L), log.rows.map { it.seq })
        assertEquals("message-4", log.rows.last().text)
    }

    @Test
    fun childProjectionReusesHistoryAcrossTextDeltasAndRegroupsAfterPaging() {
        val worker = child()
        for (display in ChatDisplay.entries) {
            val log = SubagentLog()
            assertTrue(log.install(page(4, 5), false))
            val projection = StreamProjection(display, emptySet(), true, emptySet())
            fun checkRows() = log.project(projection, worker).also {
                assertEquals(streamRows(log.rows, display, running = true, hasOlder = true).asReversed(), it)
            }
            log.live(frame(6, json("type" to "assistant_message", "text" to "A")))
            val before = checkRows()
            log.live(frame(7, json("type" to "assistant_message", "text" to "B")))
            val after = checkRows()
            assertEquals("A", before.first().entries.single().text)
            assertEquals("AB", after.first().entries.single().text)
            assertSame(before.last(), after.last())
            assertTrue(log.install(page(2, 3), true))
            assertEquals(2L, checkRows().last().entries.single().seq)
        }
    }

    @Test
    fun childProjectionSettlesToolsAndKeepsExpandedOrInspectedCallsVisible() {
        val log = SubagentLog()
        assertTrue(log.install(page(1, 1), false))
        val tool = json("type" to "tool_call", "callId" to "x", "status" to "running")
        log.live(frame(2, tool))
        log.live(frame(3, json("type" to "assistant_message", "text" to "done")))
        fun projector(expanded: Set<String> = emptySet(), inspected: Set<String> = emptySet()) =
            StreamProjection(ChatDisplay.Turns, expanded, false, inspected)
        val projection = projector()
        val active = log.project(projection, child())
        assertTrue(active.first().footer!!.hasRunning)
        val finished = child(status = "completed")
        val collapsed = log.project(projection, finished)
        val summary = collapsed.single { it.turnSummary != null }.turnSummary!!
        assertEquals("unknown", summary.tools.single().item.str("status"))
        assertEquals("turn_completed", collapsed.first().footer!!.status)
        assertEquals("running", log.rows[1].item.str("status"))
        val expanded = log.project(projector(expanded = setOf(summary.key)), finished)
        assertEquals(summary.key, expanded.single { it.id == "tool:x" }.parentTurn)
        val inspected = log.project(projector(inspected = setOf("tool:x")), finished)
        assertTrue(inspected.any { it.id == "tool:x" })
        assertTrue(inspected.none { it.turnSummary != null })

        log.live(frame(4, json("type" to "tool_call", "callId" to "x", "status" to "completed")))
        val updated = log.project(projection, finished).single { it.turnSummary != null }.turnSummary!!
        assertEquals("completed", updated.tools.single().item.str("status"))
        assertEquals("unknown", summary.tools.single().item.str("status"))
    }

    @Test
    fun childHistoryCanPrependWithoutDroppingLiveEvents() {
        val log = SubagentLog()
        assertTrue(log.install(page(3, 4), false))
        assertEquals(3, log.cursor?.getInt("seq"))
        log.begin(true)
        log.live(frame(5))
        assertTrue(log.install(page(1, 3), true))
        log.finish()
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), log.rows.map { it.seq })
        assertNull(log.cursor)
    }

    @Test
    fun offlineReopenKeepsOnlyTheSameChildFromTheSameParent() {
        upsert(child())
        state.showChild("worker")
        assertTrue(state.history.install(page(1, 5), false))
        state.setOnline(false)
        state.showList()
        state.dismiss()
        state.showChild("worker")
        assertEquals(5, state.history.rows.size)
        state.bind("another", "parent")
        state.showChild("worker")
        assertTrue(state.history.rows.isEmpty())
        assertTrue(state.history.install(page(1, 2), false))
        state.showChild("other")
        assertTrue(state.history.rows.isEmpty())
    }

    @Test
    fun offlineTimersFreezeAcrossDirectoryChangesUntilReconnected() {
        val start = Instant.parse("2026-11-25T00:00:00Z").toEpochMilli()
        state.setOnline(false, start + 4000)
        state.setOnline(false, start + 9000)
        assertEquals("4 秒", state.elapsed(child(), start + 20000))
        assertEquals("1 分 16 秒", state.elapsed(child(status = "completed", second = 16), start + 20000))
        state.setOnline(true)
        assertEquals("20 秒", state.elapsed(child(), start + 20000))
    }

    @Test
    fun reconnectKeepsPagedRowsOnlyWhenTheNewTailOverlaps() {
        val log = SubagentLog()
        assertTrue(log.install(page(4, 6), false))
        assertTrue(log.install(page(2, 3), true))
        log.begin(false)
        log.live(frame(8))
        assertTrue(log.install(page(5, 7), false))
        log.finish()
        assertEquals((2L..8L).toList(), log.rows.map { it.seq })
        assertEquals(2, log.cursor?.getInt("seq"))
        assertTrue(log.install(page(7, 9).put("epoch", "new"), false))
        assertEquals((7L..9L).toList(), log.rows.map { it.seq })
        assertTrue(log.install(page(12, 14).put("epoch", "new"), false))
        assertEquals((12L..14L).toList(), log.rows.map { it.seq })
    }

    @Test
    fun sequenceGapsAndEpochChangesNeedANewTail() {
        val log = SubagentLog()
        assertTrue(log.install(page(3, 4), false))
        assertFalse(log.install(page(1, 2).put("staleCursor", true), true))
        log.live(frame(6))
        assertTrue(log.needsRefresh)
        log.begin(false)
        assertTrue(log.install(page(1, 6), false))
        log.finish()
        assertFalse(log.needsRefresh)
        log.live(frame(7).put("epoch", "another"))
        assertTrue(log.needsRefresh)
        assertEquals(6, log.rows.size)
    }

    @Test
    fun listCannotOverwriteNewerUpsertsOrReviveRemovals() =
        kotlinx.coroutines.runBlocking {
            state.loadList("parent") {
                upsert(child(status = "completed", second = 16))
                state.accept(
                    json("kind" to "remove", "subagentId" to "deleted", "parentAgentId" to "parent")
                )
                json(
                    "parentAgentId" to "parent",
                    "subagents" to JSONArray(listOf(child(), child("deleted"))),
                )
            }
            assertEquals("completed", state.all.single().str("status"))
            assertFalse(state.loading)
        }

    @Test
    fun responseFromPreviousHostIsIgnoredEvenOnMatchingParentId() =
        kotlinx.coroutines.runBlocking {
            state.loadList("parent") {
                state.bind("second-host", "parent")
                json("parentAgentId" to "parent", "subagents" to JSONArray(listOf(child())))
            }
            assertTrue(state.all.isEmpty())
            assertFalse(state.loading)
        }

    @Test
    fun failedRefreshRetainsCurrentSnapshotAndCanRecover() =
        kotlinx.coroutines.runBlocking {
            upsert(child())
            state.loadList("parent") { error("offline") }
            assertTrue(state.failure)
            assertTrue(state.all.single().runningChild)
            state.loadList("parent") {
                json(
                    "parentAgentId" to "parent",
                    "subagents" to JSONArray(listOf(child(status = "canceled"))),
                )
            }
            assertEquals("canceled", state.all.single().str("status"))
            assertFalse(state.failure)
        }

    @Test
    fun settledChildToolsDoNotSpinForeverOrInventASuccess() {
        val pending =
            Entry(
                "tool",
                json("type" to "tool_call", "callId" to "x", "status" to "running"),
                "",
                1,
            )
        val rows = listOf(pending)
        assertSame(rows, settledChildRows(rows, child()))
        val settled = settledChildRows(rows, child(status = "failed"))
        assertEquals("unknown", settled.single().item.str("status"))
        assertEquals("running", pending.item.str("status"))
    }
}
