package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.feature.chat.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class QuestionFormTest {
    private fun question(prompt: String) = json("question" to prompt, "header" to "Topic",
        "isOther" to true, "options" to JSONArray().put(json("label" to "a, b")).put(json("label" to "x")))
    private val first = question("First?")
    private val second = question("Second?").put("multiSelect", true)
    private val request = json("input" to json("questions" to JSONArray(listOf(first, second))))

    @Test fun hostAgentAndRequestIsolateDraftsAndResolvedRequestsAreRemoved() {
        val host = QuestionDrafts()
        request.put("id", "r1")
        val draft = host.open("a", request)
        draft[0] = draft[0].pick("x", false)
        draft.index = 1
        draft[1] = draft[1].toggleOther(true).copy(other = "details")
        val other = Json(request.toString()).put("id", "r2")
        assertEquals(0, host.open("a", other).answered)
        assertEquals(0, host.open("b", request).answered)
        assertEquals(0, QuestionDrafts().open("a", request).answered)
        val agent = json("id" to "a", "pendingPermissions" to JSONArray().put(request))
        host.retainPending(listOf(agent))
        val restored = host.open("a", Json(request.toString()))
        assertEquals(1, restored.index)
        assertEquals("x", restored[0].value(first))
        assertEquals("details", restored[1].value(second))
        agent.put("pendingPermissions", JSONArray().put(other))
        host.retainPending(listOf(agent))
        assertEquals(0, host.open("a", request).answered)
    }

    @Test fun mixedFormRestoresOrdinaryRepliesButRevisitsClearedSecret() {
        val host = QuestionDrafts()
        request.put("id", "r")
        first.put("isSecret", true)
        val draft = host.open("a", request)
        draft[0] = draft[0].toggleOther(false).copy(other = "private")
        draft.index = 1
        draft[1] = draft[1].pick("x", true)
        assertEquals(2, draft.answered)
        val restored = host.open("a", request)
        assertEquals(0, restored.index)
        assertEquals(QuestionReply(), restored[0])
        assertEquals("x", restored[1].value(second))
        assertNull(restored.response(request, null))
        second.put("question", "Changed?")
        assertEquals(0, host.open("a", request).answered)
    }

    @Test fun customApprovalUsesSeparateInputsEvenWithMatchingHeaders() {
        val host = QuestionDrafts()
        request.put("id", "r").obj("input").put("command", "test")
        second.put("isSecret", true)
        val draft = host.open("a", request)
        assertFalse(draft.simple)
        draft[0] = QuestionReply(ApprovalAnswer("public"))
        draft[1] = QuestionReply(ApprovalAnswer("private"))
        assertEquals("public", draft[0].options.text)
        assertEquals("public", draft.approvalAnswers().str("First?"))
        assertEquals("private", draft.approvalAnswers().str("Second?"))
        assertFalse(request.obj("input").has("answers"))
        val restored = host.open("a", request)
        assertEquals("public", restored[0].options.text)
        assertEquals(QuestionReply(), restored[1])
    }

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
        assertTrue(entry.questionRecord().body.contains("☐  a, b"))
        tool.remove("metadata")
        tool.put("name", "request_user_input_async")
        assertFalse(entry.questionRecord().answered)
        val message = Entry("reply", json("type" to "user_message"), "turn", 3,
            "Answers to your questions:\n\nFirst?\nprivate")
        assertFalse(streamRows(listOf(entry)).single().answeredAsync)
        assertTrue(streamRows(listOf(entry, message)).first().answeredAsync)
    }
}
