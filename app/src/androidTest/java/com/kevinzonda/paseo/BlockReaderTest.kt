package com.kevinzonda.paseo

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.feature.media.BlockReader
import com.kevinzonda.paseo.feature.media.RichCodeBlock
import com.kevinzonda.paseo.feature.media.RichSpecial
import org.junit.Rule
import org.junit.Test

class BlockReaderTest {
    @get:Rule val compose = createComposeRule()

    // COUI owns Android springs. Dispose them on Main before the test scheduler shuts down.
    private var mounted by mutableStateOf(true)

    private fun show(content: @Composable () -> Unit) {
        compose.setContent { if (mounted) content() }
    }

    @org.junit.After fun closeReader() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun cancelledBackKeepsReaderUntilCommitted() {
        var open by mutableStateOf(true)
        lateinit var dispatcher: OnBackPressedDispatcher
        show {
            if (open) BlockReader("Code", { open = false }, actions = {}) {
                dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            }
        }
        compose.runOnIdle {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 200f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(120f, 200f, .5f, BackEventCompat.EDGE_LEFT))
        }
        compose.runOnIdle { dispatcher.dispatchOnBackCancelled() }
        compose.onNodeWithText("Code").assertIsDisplayed()
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.onNodeWithText("Code").assertDoesNotExist()
    }

    @Test fun narrowInlineBarStillOpensAndClosesReader() {
        show {
            Box(Modifier.width(180.dp)) {
                RichCodeBlock("@@ hunk @@\n-before\n+after", "diff", false)
            }
        }
        val open = compose.onNodeWithContentDescription(ui("全屏阅读"))
        open.assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(ui("退出全屏")).assertIsDisplayed().performClick()
        open.assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("退出全屏")).assertDoesNotExist()
    }

    @Test fun htmlPreviewRequiresCompletedSourceAndKeepsSourceAccessible() {
        var streaming by mutableStateOf(true)
        show { RichSpecial("<h2>Heading</h2>", "html", 16f, streaming) }
        val preview = compose.onNodeWithText(ui("HTML 预览"))
        preview.assertDoesNotExist()
        compose.runOnIdle { streaming = false }
        preview.performClick()
        compose.onNodeWithText(ui("源码")).assertIsDisplayed().performClick()
        compose.onNodeWithText(ui("预览")).assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("退出全屏")).performClick()
        compose.onNodeWithText("<h2>Heading</h2>").assertIsDisplayed()
    }

    @Test fun unsupportedMermaidHasOnlySourceReader() {
        show {
            RichSpecial("graph TD\nA-->B\nclick A callback", "mermaid", 16f, false)
        }
        compose.onNodeWithText(ui("查看图表")).assertDoesNotExist()
        compose.onNodeWithContentDescription(ui("全屏阅读")).performClick()
        compose.onNodeWithText("click A callback").assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("退出全屏")).performClick()
    }
}
