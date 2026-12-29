package com.kevinzonda.paseo

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.feature.media.BlockReader
import com.kevinzonda.paseo.feature.media.RichCodeBlock
import com.kevinzonda.paseo.feature.media.RichSpecial
import com.kevinzonda.paseo.feature.media.RichTable
import com.kevinzonda.paseo.feature.media.LocalTranscriptMarkdown
import com.kevinzonda.paseo.feature.media.MarkdownLinks
import com.kevinzonda.paseo.feature.media.TranscriptMarkdownCache
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test fun settledPreviewRepaintsWhenItsTextChangesAtTheSameSize() {
        val cache = TranscriptMarkdownCache()
        var text by mutableStateOf("aaaa\n".repeat(8))
        show {
            CompositionLocalProvider(LocalTranscriptMarkdown provides cache) {
                Box(Modifier.width(300.dp).testTag("preview")) {
                    RichCodeBlock(text, "", false)
                }
            }
        }
        fun pixels() = compose.onNodeWithTag("preview").captureToImage().asAndroidBitmap()
        val first = pixels()
        compose.runOnIdle { text = "bbbb\n".repeat(8) }
        compose.onNodeWithText("bbbb", substring = true).assertIsDisplayed()
        assertFalse(first.sameAs(pixels()))
        compose.runOnIdle { text = "aaaa\n".repeat(8) }
        assertTrue(first.sameAs(pixels()))
        compose.onNodeWithContentDescription(ui("全屏阅读")).performClick()
        compose.onNodeWithContentDescription(ui("退出全屏")).assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(ui("复制原文")).assertHasClickAction()
    }

    @Test fun codeOnlyScrollsWhenTheVisibleLinesOverflow() {
        val horizontal = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)
        val short = "val n = 10"
        var code by mutableStateOf(short)
        show {
            Box(Modifier.width(300.dp)) { RichCodeBlock(code, "kt", false) }
        }
        compose.onNodeWithText(short).assertIsDisplayed()
        compose.onAllNodes(horizontal, useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithContentDescription(ui("行号")).performClick()
        compose.onNodeWithContentDescription(ui("行号")).assertIsSelected()
        compose.onAllNodes(horizontal, useUnmergedTree = true).assertCountEquals(0)
        compose.runOnIdle { code = "x".repeat(120) }
        compose.onAllNodes(horizontal, useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithContentDescription(ui("自动换行")).performClick()
        compose.onAllNodes(horizontal, useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithContentDescription(ui("自动换行")).performClick()
        compose.onAllNodes(horizontal, useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithContentDescription(ui("复制原文")).assertHasClickAction()
    }

    @Test fun resizingAndExpandingReevaluateTheCodeScrollRange() {
        val horizontal = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)
        var width by mutableStateOf(300.dp)
        val code = ("a".repeat(36) + "\n").repeat(14) + "z".repeat(100)
        show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1f)) {
                Box(Modifier.requiredWidth(width)) {
                    RichCodeBlock(code, "kt", false, fontSize = 16f)
                }
            }
        }
        // At default density scaling the visible rows need about 340 dp.
        compose.onAllNodes(horizontal, useUnmergedTree = true).assertCountEquals(1)
        compose.runOnIdle { width = 420.dp }
        compose.onAllNodes(horizontal, useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithText(ui("展开全部 {0} 行", displayCount(15))).performClick()
        compose.onAllNodes(horizontal, useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText(ui("收起代码")).performClick()
        compose.onAllNodes(horizontal, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun fittingTableKeepsHeadingsAndActionsWithoutEmptyScrollTargets() {
        val links = MarkdownLinks("") { error("Unexpected link click") }
        var narrow by mutableStateOf(false)
        show {
            Box(Modifier.width(if (narrow) 180.dp else 280.dp)) {
                RichTable(links, "| Name | Value |\n| --- | --- |\n| Key | 123 |", 16f)
            }
        }
        val horizontal = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)
        compose.onAllNodes(horizontal, useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithText("Name").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithText("123").assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("复制原文")).assertHasClickAction()
        compose.runOnIdle { narrow = true }
        // 180 dp leaves less space than the two action buttons require.
        compose.onNodeWithContentDescription(ui("复制原文")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("固定首列")).assertHasClickAction()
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
