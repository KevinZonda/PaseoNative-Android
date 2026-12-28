package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.chat.ApprovalAnswer
import com.kevinzonda.paseo.feature.chat.approvalExcerpt
import com.kevinzonda.paseo.feature.chat.approvalPreview
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ApprovalPreviewTest {
    @Test fun repeatedCommandsCollapseWithoutChangingTheRequest() {
        val command = "printf '%s' 'hello world'\n" + "x".repeat(800) + " && echo done"
        val request = json(
            "title" to "Run command: $command",
            "description" to command,
            "input" to json("command" to command, "cwd" to "/work"),
            "detail" to json("type" to "shell", "command" to command, "cwd" to "/work"),
        )
        val original = request.toString()
        val preview = approvalPreview(request)
        assertEquals("Run command", preview.title)
        assertEquals("", preview.description)
        assertEquals(listOf(command), preview.commands)
        assertEquals(listOf("/work"), preview.fields.map { it.second })
        assertEquals(original, request.toString())
        assertTrue(preview.commands.single().approvalExcerpt().endsWith("…"))
    }

    @Test fun conflictingCommandsAndJsonArraysStayDistinct() {
        val argv = JSONArray().put("echo").put("a b")
        val request = json(
            "input" to json("command" to argv),
            "detail" to json("command" to "echo a b", "input" to json("cmd" to "echo  a b")),
        )
        assertEquals(listOf(argv.toString(), "echo a b", "echo  a b"), approvalPreview(request).commands)
    }

    @Test fun genericInputsHaveALimitedSummaryAndQuestionsDoNotDuplicateOptions() {
        val input = json("providerFlag" to false, "max" to 3, "body" to "a".repeat(10000), "extra" to 9)
        val preview = approvalPreview(json("input" to input))
        assertEquals(3, preview.fields.size)
        assertTrue(preview.fields.all { it.second.length <= 401 })
        input.put("questions", JSONArray().put(json("header" to "Name")))
        assertTrue(approvalPreview(json("input" to input)).fields.isEmpty())
        assertEquals("a…", "a😀b".approvalExcerpt(2))
    }

    @Test fun singleChoiceNeverChecksSeveralRowsAndMultipleChoicesKeepTapOrder() {
        val single = ApprovalAnswer("").choose("a, b", false)
        assertTrue(single.selected("a, b", false))
        assertFalse(single.selected("a", false))
        assertEquals("x", single.choose("x", false).text)
        val several = ApprovalAnswer("").choose("a, b", true).choose("x", true)
        assertTrue(several.selected("a, b", true))
        assertFalse(several.selected("a", true))
        assertEquals("a, b, x", several.text)
        assertEquals("x", several.choose("a, b", true).text)
    }

    @Test fun freeTextRemainsEditableAfterSelection() {
        val options = listOf(json("label" to "Blue"))
        val typed = ApprovalAnswer.typed("Other, Blue", options)
        assertTrue(typed.selected("Blue", true))
        assertEquals("Other", typed.choose("Blue", true).text)
        assertEquals("Blue", typed.choose("Blue", false).text)
    }
}
