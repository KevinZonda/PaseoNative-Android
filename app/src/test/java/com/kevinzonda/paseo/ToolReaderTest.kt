package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.chat.toolDetails
import org.junit.Assert.*
import org.junit.Test

class ToolReaderTest {
    @Test fun commandsAndResultsUseTheReaderButShortMetadataStaysInline() {
        val command = json(
            "type" to "shell",
            "cwd" to "/repo",
            "command" to "ls",
            "output" to "README.md",
            "exitCode" to 1,
        )
        val chunks = toolDetails(
            json("detail" to command, "status" to "failed", "error" to json("message" to "failed"))
        )
        assertEquals(listOf(false, true, true, false, true), chunks.map { it.reader })
        assertTrue(chunks.last().error)
        assertEquals("README.md", chunks[2].text)
    }

    @Test fun longDiffAndReplacementUseTheSameReader() {
        val change = "+" + "x".repeat(2300)
        val detail = json("type" to "edit", "unifiedDiff" to change)
        val item = json("detail" to detail)
        val diff = toolDetails(item).single()
        assertTrue(diff.reader && diff.diff)
        assertEquals(change, diff.text)
        detail.remove("unifiedDiff")
        detail.put("oldString", "before").put("newString", "after")
        val replacement = toolDetails(item).single()
        assertTrue(replacement.reader && replacement.diff)
        assertEquals("- before\n+ after", replacement.text)
    }

    @Test fun outputStillHasABoundWithoutLeavingHalfAnEmoji() {
        val prefix = "x".repeat(23999)
        val item = json("detail" to json("type" to "shell", "output" to prefix + "🚀more"))
        val output = toolDetails(item).single()
        assertTrue(output.reader)
        assertEquals(prefix + ui("\n… 已截断"), output.text)
    }
}
