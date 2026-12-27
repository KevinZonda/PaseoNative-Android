package com.kevinzonda.paseo

import org.junit.Assert.assertEquals
import org.junit.Test

class ToolSummaryTest {
    @Test fun shellFailureKeepsOutputWithoutAnEmptyOrDuplicateErrorSection() {
        val detail = json("type" to "shell", "output" to "Missing file", "exitCode" to 1)
        val item = json("status" to "failed", "detail" to detail)
        assertEquals(listOf("Missing file", "1"), toolDetails(item).map { it.text })
        item.put("error", "Missing file")
        assertEquals(listOf("Missing file", "1"), toolDetails(item).map { it.text })
        item.put("error", "Different reason")
        assertEquals("Different reason", toolDetails(item).last().text)
    }

    private fun tool(
        seq: Int,
        kind: String,
        file: String? = null,
        name: String = kind,
        status: String = "completed",
    ) = Entry(
        "tool:$seq",
        json(
            "type" to "tool_call",
            "name" to name,
            "status" to status,
            "detail" to json("type" to kind, "filePath" to file),
        ),
        "turn",
        seq.toLong(),
    )

    @Test
    fun fullPathsDeduplicateReadsAndChangesIndependently() {
        val alternatePath = tool(2, "read")
        alternatePath.item.obj("detail").put("path", "src/Main.kt")
        val rows = listOf(
            tool(1, "read", "src\\Main.kt"),
            alternatePath,
            tool(3, "read", "tests/Main.kt"),
            tool(4, "edit", "src/Main.kt"),
            tool(5, "write", "src/Main.kt"),
        )
        assertEquals("读取 2 个文件 · 修改 1 个文件", toolSummary(rows))
    }

    @Test
    fun missingPathsRemainSeparateActionsAndDoNotDisableDeduplication() {
        val rows = listOf(
            tool(1, "read", "README"),
            tool(2, "read", "README"),
            tool(3, "read", " "),
            tool(4, "read"),
            tool(5, "edit", ""),
            tool(6, "write"),
        )
        assertEquals("3 次读取 · 2 次修改", toolSummary(rows))
    }

    @Test
    fun commandAttemptsCountOnceEachRegardlessOfOutcome() {
        val rows = listOf(
            tool(1, "shell", status = "failed"),
            tool(2, "shell", status = "canceled"),
            tool(3, "shell"),
            tool(4, "shell", status = "running"),
        )
        assertEquals("4 条命令", toolSummary(rows))
        assertEquals("failed", rows.first().toolStatus)
        assertEquals("1,000 条命令", toolSummary(List(1000) { tool(it, "shell") }))
    }

    @Test
    fun directSearchNamesRequireAWholeSuffixAndRespectStructuredCalls() {
        val rows = listOf(
            tool(1, "unknown", name = "mcp__exa__web_search"),
            tool(2, "unknown", name = " Provider.LLM_CONTEXT "),
            tool(3, "search"),
            tool(4, "fetch"),
            tool(5, "unknown", name = "notweb_search"),
            tool(6, "unknown", name = "web_search_history"),
            tool(7, "shell", name = "web_search"),
        )
        assertEquals("1 条命令 · 4 次检索 · 2 次其他操作", toolSummary(rows))
    }

    @Test
    fun reasoningAndMessagesNeverInflateOtherActions() {
        val thought = Entry("thought", json("type" to "reasoning"), "turn", 1)
        val message = Entry("reply", json("type" to "assistant_message"), "turn", 2)
        assertEquals("思考过程", toolSummary(listOf(thought)))
        assertEquals("1 条命令", toolSummary(listOf(thought, message, tool(3, "shell"))))
        assertEquals("", toolSummary(listOf(message)))
        assertEquals("", toolSummary(emptyList()))
    }
}
