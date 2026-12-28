package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.storage.History
import com.kevinzonda.paseo.design.Text
import com.kevinzonda.paseo.feature.chat.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class StreamRowsTest {
    private fun tool(seq: Int, kind: String = "shell", turn: String = "a", name: String = kind) =
        Entry(
            "tool:$seq",
            json(
                "type" to "tool_call",
                "callId" to seq.toString(),
                "name" to name,
                "status" to "completed",
                "detail" to json("type" to kind),
            ),
            turn,
            seq.toLong(),
        )

    private fun row(seq: Int, type: String, at: String, turn: String = "a") =
        json(
            "seqStart" to seq,
            "seqEnd" to seq,
            "turnId" to turn,
            "timestamp" to at,
            "item" to json("type" to type, "text" to "Text $seq", "messageId" to "m$seq"),
        )

    private fun page(vararg rows: Json) =
        json(
            "epoch" to "e",
            "endCursor" to json("seq" to rows.last().getInt("seqEnd")),
            "entries" to JSONArray(rows.toList()),
        )

    private val start = "2026-01-23T23:58:01Z"
    private val finish = "2026-01-24T00:00:03Z"

    @Test
    fun newPromptsAlwaysSplitButTaggedHeartbeatStaysInTurn() {
        val t = Timeline()
        t.replace(
            page(
                row(1, "user_message", start),
                row(2, "assistant_message", start),
                row(3, "tool_call", finish).put("item", tool(3, name = "heartbeat").item),
                row(4, "assistant_message", finish),
                row(5, "user_message", finish),
                row(6, "assistant_message", finish),
            )
        )
        val rows = streamRows(t.snapshot())
        assertEquals(listOf("seq:4", "seq:6"), rows.mapNotNull { it.footer?.entry?.id })
        assertEquals(122000L, rows[3].footer!!.elapsedMillis)
    }

    @Test
    fun veryLongOutputsAreBoundedAndShowTruncation() {
        val item = tool(1).item
        item.obj("detail").put("output", "line\n".repeat(12000))
        val section = toolDetails(item).single()
        assertTrue(section.text.length < 24000)
        assertTrue(section.text.endsWith("仅显示前 700 行"))
    }

    @Test
    fun groupsStayWithinTurnsAndCanBeFoundByOriginalId() {
        val entries =
            listOf(
                tool(1),
                tool(2, "read"),
                tool(3, "edit"),
                tool(4, "sub_agent"),
                tool(5),
                tool(6, turn = "b"),
                tool(7, turn = "b"),
            )
        val rows = streamRows(entries)
        assertEquals(listOf(3, 1, 1, 2), rows.map { it.entries.size })
        assertEquals(0, rows.indexOfFirst { it.containsId("tool:3") })
        assertEquals(3, rows.indexOfFirst { it.containsId("tool:7") })
        assertEquals(entries, rows.flatMap { it.entries })
        assertTrue(rows[1].entries.single().isLaunch)
        assertEquals("运行了 1 条命令，读取了 1 次，修改了 1 次", toolSummary(rows.first().entries))
        assertEquals(listOf(false, false, true, true), rows.map { it.footer != null })
    }

    @Test
    fun triggerAndTextBreakRunsWithoutTurnIds() {
        val text = Entry("msg", json("type" to "assistant_message"), "", 2)
        val rows =
            streamRows(
                listOf(
                    tool(1, turn = ""),
                    text,
                    tool(3, turn = ""),
                    tool(4, turn = "", name = "heartbeat"),
                    tool(5, turn = ""),
                    tool(6, turn = ""),
                )
            )
        assertEquals(listOf(1, 1, 1, 1, 2), rows.map { it.entries.size })
        assertEquals(text, rows[2].footer!!.entry)
        assertNull(rows[3].footer)
    }

    @Test
    fun pagedToolGroupKeepsEachIdAndDoesNotCountOverlapTwice() {
        fun packet(seq: Int) = row(seq, "tool_call", start).put("item", tool(seq).item)
        val t = Timeline()
        assertTrue(t.replace(page(packet(3), packet(4))))
        assertTrue(t.prepend(page(packet(1), packet(2), packet(3))))
        val group = streamRows(t.snapshot()).single()
        assertEquals(4, group.entries.size)
        assertTrue(group.containsId("tool:3"))
        assertEquals("运行了 4 条命令", toolSummary(group.entries))
    }

    @Test
    fun offlineRestoreRetainsTimeMetricsAndCursor() {
        val t = Timeline()
        val end =
            row(2, "assistant_message", finish)
                .put("seqEnd", 6)
                .put("turnMetrics", JSONArray().put(json("label" to "Input", "value" to 154)))
        assertTrue(t.replace(page(row(1, "user_message", start), end)))
        val rows = streamRows(History.decode(t.history()!!.encode()).entries)
        val footer = rows.last().footer!!
        assertEquals(122000L, footer.elapsedMillis)
        assertEquals("2 分 2 秒", streamDuration(footer.elapsedMillis!!))
        assertTrue(streamTime(rows.first().entries.first()).isNotBlank())
        assertEquals(listOf("Input" to "154"), streamStats(null, footer.metrics))
        val args = footer.forkArgs(json("agentForkContextCursor" to true))!!
        assertEquals("e", args.obj("boundaryCursor").str("epoch"))
        assertEquals(6, args.obj("boundaryCursor").getInt("seq"))
        assertEquals("m2", args.str("boundaryMessageId"))
        assertFalse(footer.forkArgs(json("agentForkContext" to true))!!.has("boundaryCursor"))
        assertNull(footer.forkArgs(json("agentForkContext" to false)))
        assertFalse(end.obj("item").has("_paseoStream"))
    }

    @Test
    fun missingTimeOrPartialHistoryNeverInventsDuration() {
        val t = Timeline()
        for (time in listOf("", "invalid", "2027-01-01T00:00:00Z")) {
            assertTrue(
                t.replace(page(row(1, "user_message", time), row(2, "assistant_message", finish)))
            )
            assertNull(streamRows(t.snapshot()).last().footer!!.elapsedMillis)
        }
        assertTrue(t.replace(page(row(2, "assistant_message", finish))))
        assertNull(streamRows(t.snapshot()).single().footer!!.elapsedMillis)
        assertNull(
            streamRows(listOf(tool(1)))
                .single()
                .footer!!
                .forkArgs(json("agentForkContextCursor" to true))
        )
        assertTrue(streamStats(null, emptyList()).isEmpty())
    }

    @Test
    fun lateCompletionUpdatesOnlyItsTurnAndPreservesPublishedEntries() {
        val t = Timeline()
        t.replace(
            page(
                row(1, "user_message", start),
                row(2, "assistant_message", start),
                row(3, "user_message", finish, "b"),
                row(4, "assistant_message", finish, "b"),
            )
        )
        val old = t.snapshot()
        fun complete(turn: String) =
            json(
                "timestamp" to finish,
                "event" to
                    json(
                        "type" to "turn_completed",
                        "turnId" to turn,
                        "usage" to json("outputTokens" to 26),
                    ),
            )
        t.delta(complete("unknown"))
        assertEquals(old, t.snapshot())
        t.delta(complete("a"))
        val rows = streamRows(t.snapshot())
        val footer = rows[1].footer!!
        assertEquals(122000L, footer.elapsedMillis)
        assertEquals(listOf("输出 Token" to "26"), streamStats(footer.usage, footer.metrics))
        assertNull(rows.last().footer!!.usage)
        assertNull(streamRows(old)[1].footer!!.usage)
        assertFalse(footer.latest)
    }

    @Test
    fun liveChunksPreserveMessageIdAndUseNewestBoundary() {
        val t = Timeline()
        t.replace(page(row(1, "user_message", start), row(2, "assistant_message", start)))
        val chunk = json("type" to "assistant_message", "text" to " + chunk")
        assertTrue(
            t.delta(
                json(
                    "timestamp" to finish,
                    "seq" to 3,
                    "event" to json("type" to "timeline", "turnId" to "a", "item" to chunk),
                )
            )
        )
        val response = streamRows(History.decode(t.history()!!.encode()).entries).last().footer!!
        assertEquals("Text 2 + chunk", response.entry.text)
        assertEquals(122000L, response.elapsedMillis)
        val args = response.forkArgs(json("agentForkContextCursor" to true))!!
        assertEquals("m2", args.str("boundaryMessageId"))
        assertEquals(3, args.obj("boundaryCursor").getInt("seq"))
    }

    @Test
    fun lateToolResultCannotForkAcrossAnotherPrompt() {
        val t = Timeline()
        val call = tool(2).item
        t.replace(
            page(
                row(1, "user_message", start),
                row(2, "tool_call", start).put("item", call.put("status", "running")),
                row(3, "user_message", finish, "b"),
            )
        )
        assertTrue(streamRows(t.snapshot())[1].footer!!.hasRunning)
        t.delta(
            json(
                "seq" to 4,
                "timestamp" to finish,
                "event" to json("type" to "timeline", "turnId" to "a", "item" to tool(2).item),
            )
        )
        val rows = streamRows(t.snapshot())
        assertEquals(3, rows.size)
        assertFalse(rows[1].footer!!.hasRunning)
        assertNull(rows[1].footer!!.forkArgs(json("agentForkContextCursor" to true)))
    }

    @Test
    fun editsUseUnifiedDiffOrReplacementTextAndKeepPath() {
        val edit = tool(1, "edit").item
        edit
            .obj("detail")
            .put("filePath", "src/foo.kt")
            .put("oldString", "a\nb")
            .put("newString", "x")
        val details = toolDetails(edit)
        assertEquals("src/foo.kt", details.first().text)
        assertEquals("- a\n- b\n+ x", details.single { it.diff }.text)
        edit.obj("detail").put("unifiedDiff", "@@ hunk @@\n-a\n+x")
        assertEquals("@@ hunk @@\n-a\n+x", toolDetails(edit).single { it.diff }.text)
    }

    @Test
    fun failedCommandsShowExitCodeAndExplanationWithoutDumpingObjects() {
        val shell =
            tool(1)
                .item
                .put("status", "failed")
                .put("error", json("message" to "unavailable", "metadata" to "ignored"))
        shell.obj("detail").put("cwd", "/tmp").put("command", "ls").put("exitCode", 1)
        val parts = toolDetails(shell)
        assertEquals(listOf("/tmp", "ls", "1", "unavailable"), parts.map { it.text })
        assertTrue(parts.last().error)
        val other = tool(2, "unknown").item
        other
            .obj("detail")
            .put("input", json("arbitrary" to "ignored"))
            .put("output", json("text" to "summary"))
        assertEquals(listOf("unknown", "summary"), toolDetails(other).map { it.text })
    }
}
