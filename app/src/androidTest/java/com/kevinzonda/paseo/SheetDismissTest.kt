package com.kevinzonda.paseo

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.design.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SheetDismissTest {
    @get:Rule val compose = createComposeRule()

    private var mounted by mutableStateOf(true)

    @org.junit.After fun dismiss() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun closingNestedConfirmationKeepsParentEditorMounted() {
        var level by mutableIntStateOf(2)
        compose.setContent {
            if (!mounted || level < 0) return@setContent
            PaseoSheet(
                { level = -1 }, "Labels", scrollable = true,
                back = if (level > 0) sheetAction(I.ArrowBack, ui("返回")) { level-- } else null,
                stepBackOnDismiss = true,
            ) {
                Text(when (level) { 2 -> "Delete"; 1 -> "Edit"; else -> "List" })
            }
        }
        val close = compose.onNode(hasText(ui("关闭")) or hasContentDescription(ui("关闭")))
        compose.onNodeWithText("Delete").assertIsDisplayed()
        close.performClick()
        compose.onNodeWithText("Edit").assertIsDisplayed()
        close.performClick()
        compose.onNodeWithText("List").assertIsDisplayed()
        close.performClick()
        compose.onNodeWithText("List").assertDoesNotExist()
        compose.runOnIdle { assertEquals(-1, level) }
    }

    @Test fun submissionBlocksDismissalUntilTheResultIsShownAndAllowsReopening() {
        var open by mutableStateOf(false)
        var busy by mutableStateOf(false)
        var closed = 0
        lateinit var dispatcher: OnBackPressedDispatcher
        compose.setContent {
            if (!mounted) return@setContent
            Cta("Open settings") { open = true }
            if (open) Sheet("Server settings", { closed++; open = false }, dismissEnabled = !busy) {
                dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
                Box(Modifier.fillMaxWidth().height(160.dp).testTag("body")) {
                    if (busy) Text("Submitting") else Cta("Save") { busy = true }
                }
            }
        }
        val settings = compose.onNodeWithText("Open settings")
        val close = compose.onNodeWithContentDescription(ui("关闭"))
        val submitting = compose.onNodeWithText("Submitting")
        settings.performClick()
        compose.onNodeWithText("Save").performClick()
        submitting.assertIsDisplayed()
        close.performTouchInput { click() }
        submitting.assertIsDisplayed()
        compose.runOnIdle { dispatcher.onBackPressed() }
        submitting.assertIsDisplayed()
        compose.onNodeWithTag("body").performTouchInput { swipeDown() }
        submitting.assertIsDisplayed()
        compose.onNode(isDialog()).performTouchInput { click(topCenter) }
        submitting.assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, closed)
            busy = false
        }
        compose.onNodeWithText("Save").assertIsDisplayed()
        close.performClick()
        compose.onNodeWithTag("body").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, closed) }
        settings.performClick()
        compose.onNodeWithText("Save").assertIsDisplayed()
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.onNodeWithTag("body").assertDoesNotExist()
        compose.runOnIdle { assertEquals(2, closed) }
    }
}
