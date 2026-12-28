package com.kevinzonda.paseo

import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.feature.chat.*
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class QuestionCardTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)
    private var response: Json? = null

    private fun show(multiple: Boolean = false) {
        val q = json("question" to "Choose a target", "header" to "Target",
            "options" to JSONArray().put(json("label" to "Phone")).put(json("label" to "Tablet")),
            "multiSelect" to multiple, "isOther" to true)
        val questions = if (multiple) listOf(q, json("question" to "Details", "header" to "Note")) else listOf(q)
        val req = json("input" to json("questions" to JSONArray(questions)))
        val draft = QuestionDraft(req.formQuestions())
        compose.setContent {
            if (mounted) QuestionCard(req, draft, true) { response = it }
        }
    }

    @After fun close() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun compactUntilCustomTextIsRequested() {
        show()
        val submit = compose.onNodeWithText(ui("确认回答"))
        val field = compose.onNodeWithContentDescription(ui("输入回答"))
        submit.assertIsNotEnabled()
        field.assertDoesNotExist()
        compose.onNodeWithText(ui("拒绝")).assertDoesNotExist()
        compose.onNodeWithText(ui("其他，手动输入")).performClick()
        field.performTextInput("Other")
        compose.onNodeWithText("Tablet").performClick()
        compose.waitForIdle()
        field.assertDoesNotExist()
        submit.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals("Tablet", response!!.obj("updatedInput").obj("answers").str("Target")) }
    }

    @Test fun secretWithCustomGrantIsMaskedAndClearedWhenLeaving() {
        val host = QuestionDrafts()
        val q = json("question" to "Access code", "isSecret" to true)
        val req = json("id" to "r", "input" to json("questions" to JSONArray().put(q)),
            "actions" to JSONArray().put(json("behavior" to "allow", "id" to "once")))
        compose.setContent {
            if (mounted) {
                val draft = remember { host.open("agent", req) }
                if (!draft.simple) ApprovalQuestion(draft, 0)
            }
        }
        val field = compose.onNodeWithContentDescription(ui("输入回答"))
        field.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        field.performTextInput("private")
        val masked = field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertTrue(masked.isNotEmpty() && !masked.contains("private"))
        compose.runOnIdle { mounted = false }
        field.assertDoesNotExist()
        compose.runOnIdle { mounted = true }
        field.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        assertEquals("", field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    @Test fun multipleQuestionsKeepSelectionsWhenGoingBack() {
        show(true)
        compose.onNodeWithText(ui("回答问题")).performClick()
        compose.onNodeWithText("Phone").performClick()
        compose.onNodeWithText("Tablet").performClick()
        compose.onNodeWithText(ui("下一题")).performClick()
        compose.onNodeWithText(ui("上一题")).performClick()
        compose.onNodeWithText("Phone").assertIsOn()
        compose.onNodeWithText("Tablet").assertIsOn()
        compose.onNodeWithText(ui("下一题")).performClick()
        compose.onNodeWithContentDescription(ui("输入回答")).performTextInput("Both")
        compose.onNodeWithText(ui("确认回答")).performClick()
        compose.runOnIdle {
            val answers = response!!.obj("updatedInput").obj("answers")
            assertEquals("Phone, Tablet", answers.str("Target"))
            assertEquals("Both", answers.str("Note"))
        }
    }
}
