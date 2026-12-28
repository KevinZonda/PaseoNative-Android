package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.chat.TimelineMatches
import org.junit.Assert.*
import org.junit.Test

class ToolTimelineMatchTest {
    private fun tool(id: Long, detail: Json) = Entry(
        "tool:$id", json("type" to "tool_call", "name" to "example", "detail" to detail), "turn", id,
    )

    @Test fun commandAndPathResultsIdentifyTheCallAndShowTheMatch() {
        val calls = listOf(
            tool(1, json("type" to "shell", "command" to "echo " + "X".repeat(200) + "\ngit  status",
                "cwd" to "/source/mobile")),
            tool(2, json("type" to "edit", "filePath" to "C:\\source\\ui\\Button.kt")),
            tool(3, json("type" to "search", "query" to "themeName")),
        )
        fun find(query: String) = TimelineMatches().visible(calls, query).single()
        assertEquals("tool:1", find("GIT status").rowId)
        assertTrue(find("git status").text.contains("git  status"))
        assertEquals("/source/mobile", find("source/mobile").text)
        assertEquals("tool:2", find("ui/button").rowId)
        assertEquals("tool:2", find("source\\ui").rowId)
        assertEquals("themeName", find("themename").text)
        assertTrue(TimelineMatches().visible(calls, "").isEmpty())
    }

    @Test fun privatePayloadsAndUnrelatedOutputAreNotIndexed() {
        val calls = listOf(
            tool(1, json("type" to "mcp", "input" to json("token" to "private"))),
            tool(2, json("type" to "shell", "output" to "private")),
        )
        assertTrue(TimelineMatches().visible(calls, "private").isEmpty())
    }
}
