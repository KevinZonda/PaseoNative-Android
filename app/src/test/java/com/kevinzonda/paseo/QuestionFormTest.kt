package com.kevinzonda.paseo

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class QuestionFormTest {
    private fun question(prompt: String) = json("question" to prompt, "header" to "Topic",
        "isOther" to true, "options" to JSONArray().put(json("label" to "a, b")).put(json("label" to "x")))
    private val first = question("First?")
    private val second = question("Second?").put("multiSelect", true)
    private val request = json("input" to json("questions" to JSONArray(listOf(first, second))))

    @Test fun repeatedHeadersRetainEachIndividualAnswerAndOriginalOptions() {
        val draft = QuestionDraft(request.formQuestions())
        draft[0] = draft[0].pick("x", false)
        assertNull(draft.response(request, null))
        draft[1] = draft[1].pick("a, b", true).toggleOther(true).copy(other = " details ")
        val response = draft.response(request, json("id" to "once", "behavior" to "allow"))!!
        assertEquals("once", response.str("selectedActionId"))
        val answers = response.obj("updatedInput").obj("answers")
        assertEquals("x", answers.str("First?"))
        assertEquals("a, b, details", answers.str("Second?"))
        assertEquals("a, b, details", answers.str("Topic"))
        assertFalse(request.obj("input").has("answers"))
        assertEquals(2, response.obj("updatedInput").rows("questions").size)
    }

    @Test fun singleChoiceDoesNotSendHiddenText() {
        val reply = QuestionReply().pick("x", false).toggleOther(false)
        assertNull(reply.value(first))
        val written = reply.copy(other = "custom")
        assertEquals("custom", written.value(first))
        assertEquals("a, b", written.pick("a, b", false).value(first))
        val multi = QuestionReply().pick("x", true).toggleOther(true).copy(other = "more")
        assertEquals("x, more", multi.value(second))
        assertEquals("x", multi.toggleOther(true).value(second))
    }

    @Test fun optionalTextAndRefusalRespectProtocol() {
        val q = json("header" to "Note", "allowEmpty" to true)
        val draft = QuestionDraft(listOf(q))
        assertEquals("", draft.response(request, null)!!.obj("updatedInput").obj("answers").getString("Note"))
        val denied = draft.response(request, json("behavior" to "deny", "id" to "no"))!!
        assertTrue(denied.isNull("updatedInput"))
        assertEquals("deny", denied.str("behavior"))
        assertEquals("no", denied.str("selectedActionId"))
    }

    @Test fun commandAndCustomGrantRequestsKeepTheirOriginalControls() {
        assertTrue(request.put("kind", "tool").formQuestions().isEmpty())
        request.put("kind", "question").put("actions", JSONArray().put(json("behavior" to "allow")))
        assertTrue(request.formQuestions().isEmpty())
        request.remove("actions")
        request.obj("input").put("command", "test")
        assertTrue(request.formQuestions().isEmpty())
    }

    @Test fun completedQuestionIsSeparateFromCommandsAndSecretIsRedacted() {
        val meta = json("questions" to JSONArray().put(first.put("id", "a").put("isSecret", true)),
            "answers" to json("a" to JSONArray().put("private")))
        val tool = json("type" to "tool_call", "name" to "request_user_input", "status" to "completed",
            "metadata" to meta, "detail" to json("text" to "First?\nprivate"))
        val entry = Entry("q", tool, "turn", 2)
        val cmd = Entry("cmd", json("type" to "tool_call", "name" to "command"), "turn", 1)
        assertEquals(3, streamRows(listOf(cmd, entry, cmd.copy(id = "other", seq = 3))).size)
        assertTrue(entry.questionRecord().answered)
        assertFalse(entry.questionRecord().body.contains("private"))
        assertFalse(entry.questionRecord().summary.contains("private"))
        first.put("isSecret", false)
        meta.obj("answers").put("a", JSONArray().put("x"))
        assertTrue(entry.questionRecord().body.contains("✓  x"))
        assertTrue(entry.questionRecord().body.contains("·  a, b"))
        tool.remove("metadata")
        tool.put("name", "request_user_input_async")
        assertFalse(entry.questionRecord().answered)
        val message = Entry("reply", json("type" to "user_message"), "turn", 3,
            "Answers to your questions:\n\nFirst?\nprivate")
        assertFalse(streamRows(listOf(entry)).single().answeredAsync)
        assertTrue(streamRows(listOf(entry, message)).first().answeredAsync)
    }
}
