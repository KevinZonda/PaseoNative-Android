package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.backdrop.rememberCouiBackdrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ComposerRowsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun stopAndSendAreSeparateWithTextAndPhoto() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val photo = PendingFile.Photo("draft.png", "image/png", "")
        val files = mutableStateListOf<PendingFile>(photo)
        var mounted by mutableStateOf(true)
        var running by mutableStateOf(true)
        var sent = 0
        val stop: () -> Unit = { running = false }
        compose.setContent {
            if (!mounted) return@setContent
            var editor by remember { mutableStateOf(TextFieldValue("draft")) }
            ComposerSurface(
                model, rememberCouiBackdrop(), Modifier.width(320.dp), rememberComposerInput("chat"),
                editor, { editor = it }, files, "", "",
                online = false, waiting = false, current = { true }, openModel = {}, cwd = "",
                viewport = ChatViewport(180.dp, 0.dp, 60.dp, keyboard = true),
                stopTask = if (running) stop else null, jump = {}, pendingCount = 2,
            ) { size, _, _ ->
                val action = composerAction(false, running, hasComposerInput(editor.text, files), "queue")
                ComposerSendButton(action, size, null, singleRow = true) { sent++ }
            }
        }
        compose.onNodeWithContentDescription(ComposerAction.QUEUE.label).assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("待处理 {0}", "2")).assertIsDisplayed()
        val stopButton = compose.onNodeWithContentDescription(ComposerAction.STOP.label)
        stopButton.assertIsDisplayed().performClick()
        stopButton.assertDoesNotExist()
        compose.onNodeWithContentDescription(ComposerAction.SEND.label).assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertTextEquals("draft")
        compose.runOnIdle {
            assertSame(photo, files.single())
            assertEquals(0, sent)
            mounted = false
        }
        compose.waitForIdle()
    }

    @Test fun compactSendRetainsItsFullTouchTarget() {
        var sent = false
        var mounted by mutableStateOf(true)
        compose.setContent {
            if (mounted) ComposerSendButton(ComposerAction.SEND, 44.dp, null, singleRow = true) { sent = true }
        }
        compose.onNodeWithContentDescription(ComposerAction.SEND.label)
            .assertWidthIsEqualTo(44.dp).assertHeightIsEqualTo(44.dp)
            .performTouchInput { click(androidx.compose.ui.geometry.Offset(2f, center.y)) }
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
        assertTrue(sent)
    }

    @Test fun switchingRowsKeepsFocusAndReservesSpaceForSend() {
        val compact = mutableStateOf(false)
        compose.setContent {
            var text by remember { mutableStateOf("") }
            Box(Modifier.width(300.dp)) {
                ComposerRows(compact.value, editor = {
                    BasicTextField(text, { text = it }, Modifier.weight(1f).testTag("editor"),
                        maxLines = if (compact.value) 1 else 6)
                }, controls = {
                    Spacer(Modifier.size(44.dp).testTag("send"))
                })
            }
        }
        val editor = compose.onNodeWithTag("editor")
        val send = compose.onNodeWithTag("send")
        editor.performClick().performTextInput("draft")
        compose.runOnIdle { compact.value = true }
        editor.assertIsFocused().performTextInput(" text")
        editor.assertTextEquals("draft text")
        send.assertWidthIsEqualTo(44.dp).assertHeightIsEqualTo(44.dp)
        val field = editor.getUnclippedBoundsInRoot()
        val button = send.getUnclippedBoundsInRoot()
        assertTrue(field.right <= button.left && field.bottom <= button.bottom)
        compose.runOnIdle { compact.value = false }
        editor.assertIsFocused().assertTextEquals("draft text")
        assertTrue(editor.getUnclippedBoundsInRoot().bottom <= send.getUnclippedBoundsInRoot().top)
    }
}
