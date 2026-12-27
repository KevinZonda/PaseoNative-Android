package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ComposerRowsTest {
    @get:Rule val compose = createComposeRule()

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
