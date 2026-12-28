package com.kevinzonda.paseo

import androidx.compose.runtime.*
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.media.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class BlockCopyFeedbackTest {
    @get:Rule val compose = createComposeRule()
    private var mounted by mutableStateOf(true)
    @Volatile private var written: String? = null
    private var reject = false

    private fun show(motion: Boolean = true, content: @Composable () -> Unit) {
        compose.setContent {
            if (mounted) {
                val system = LocalClipboard.current
                val clipboard = remember(system) {
                    object : Clipboard by system {
                        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
                            if (reject) throw SecurityException("Test clipboard denied")
                            written = clipEntry?.clipData?.getItemAt(0)?.text?.toString()
                        }
                    }
                }
                CompositionLocalProvider(LocalClipboard provides clipboard, LocalMotion provides motion, content = content)
            }
        }
        compose.mainClock.autoAdvance = false
    }

    private fun copy() = compose.onNodeWithContentDescription(ui("复制原文"))
    private fun done() = compose.onNodeWithContentDescription(ui("已复制"))

    @After fun dispose() {
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    @Test fun tableConfirmsOnlyAfterChoosingAndWritingEachFormat() {
        val links = MarkdownLinks("") { error("Unexpected link click") }
        val source = "| A | B |\n| --- | --- |\n| 1 | 2 |"
        show(motion = false) { RichTable(links, source, 16f) }
        for (format in BlockCopyFormat.entries) {
            written = null
            copy().performClick()
            compose.mainClock.advanceTimeBy(64)
            done().assertDoesNotExist()
            compose.onNodeWithText(ui("复制 {0}", format.name)).performClick()
            compose.mainClock.advanceTimeBy(64)
            compose.waitUntil(5000) { written != null }
            compose.mainClock.advanceTimeBy(64)
            assertEquals(exportBlockTable(source, format), written)
            done().assertIsDisplayed()
            compose.mainClock.advanceTimeBy(1500)
            copy().assertIsDisplayed()
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun tableLinksUseTheCurrentWorkspaceAndHandler() {
        val path = "/project/main.kt#L12"
        val source = "| A | B |\n| --- | --- |\n| [source]($path) | 2 |"
        var first: RichTarget? = null
        var second: RichTarget? = null
        var links by mutableStateOf(MarkdownLinks("/project") { first = it })
        show { RichTable(links, source, 16f) }
        compose.onNodeWithText("source").performFirstLinkClick()
        compose.runOnIdle {
            assertEquals(resolveRichTarget(path, "/project"), first)
            links = MarkdownLinks("/other") { second = it }
        }
        compose.mainClock.advanceTimeBy(64)
        compose.onNodeWithText("source").performFirstLinkClick()
        compose.runOnIdle { assertEquals(resolveRichTarget(path, "/other"), second) }
    }

    @Test fun repeatRestartsTimerAndFailureClearsPreviousSuccess() {
        show { RichCodeBlock("example", "", false) }
        copy().performClick()
        compose.mainClock.advanceTimeBy(1100)
        done().assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeBy(800)
        done().assertIsDisplayed()
        compose.mainClock.advanceTimeBy(950)
        copy().assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeBy(200)
        compose.runOnIdle { reject = true }
        done().performClick()
        compose.mainClock.advanceTimeBy(200)
        done().assertDoesNotExist()
        copy().assertIsDisplayed()
    }

    @Test fun formulaSharesFeedbackAcrossFullScreenButNotAcrossSources() {
        var source by mutableStateOf("x^2")
        show { RichSpecial(source, "latex", 16f, false) }
        compose.onNodeWithContentDescription(ui("全屏阅读")).performClick()
        compose.mainClock.advanceTimeBy(160)
        compose.onNode(hasContentDescription(ui("复制原文")) and hasAnyAncestor(isDialog())).performClick()
        compose.mainClock.advanceTimeBy(200)
        compose.onNode(hasContentDescription(ui("已复制")) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("退出全屏")).performClick()
        compose.mainClock.advanceTimeBy(160)
        done().assertIsDisplayed()
        compose.runOnIdle { source = "y^2" }
        compose.mainClock.advanceTimeBy(200)
        copy().assertIsDisplayed()
        done().assertDoesNotExist()
    }
}
