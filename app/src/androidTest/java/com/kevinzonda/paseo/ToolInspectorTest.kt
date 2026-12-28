package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.itos.coui.theme.CouiTheme
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.design.LocalGlassLevel
import com.kevinzonda.paseo.feature.chat.*
import com.kevinzonda.paseo.navigation.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ToolInspectorTest {
    @get:Rule val compose = createComposeRule()

    private fun read(i: Int, state: String = "completed") = Entry(
        "tool:$i",
        json("type" to "tool_call", "status" to state, "error" to "access denied",
            "detail" to json("type" to "read", "path" to "/work/file-$i.kt")),
        "turn", i.toLong(),
    )

    private var entries by mutableStateOf(listOf(read(1, "failed"), read(2, "canceled")))
    private var mounted by mutableStateOf(true)
    private lateinit var inspector: ToolInspector
    private var active by mutableStateOf(true)

    @After fun dispose() {
        // Dispose COUI's springs on the main thread before the test scope is cancelled.
        compose.runOnIdle { active = false }
        compose.waitForIdle()
    }

    private fun show(split: Boolean = false) {
        compose.setContent {
            if (!active) return@setContent
            CompositionLocalProvider(
                LocalGlassLevel provides 0,
                LocalWorkspaceLayout provides if (split) WorkspaceLayout(300) else WorkspaceLayout(),
            ) {
                CouiTheme {
                    inspector = rememberToolInspector()
                    ToolInspectorHost(listOf(StreamRow(entries)), true, null, inspector) {
                        if (mounted) StreamToolGroup(entries, true, "", null) {}
                    }
                }
            }
        }
    }

    private fun file(i: Int) = compose.onNode(hasText("file-$i.kt", substring = true) and hasClickAction())
    private fun title() = compose.onNodeWithText(ui("工具详情"))
    private fun summary() = compose.onNodeWithText(toolSummary(entries))

    @Test fun phoneOpensGroupWithoutMovingHeaderAndKeepsLiveDataAfterRowDisposal() {
        show()
        val y = summary().getUnclippedBoundsInRoot().top
        compose.onNodeWithText(ui("失败")).assertDoesNotExist()
        compose.onNodeWithText(ui("已取消")).assertDoesNotExist()
        summary().performClick()
        title().assertIsDisplayed()
        assertEquals(y, summary().getUnclippedBoundsInRoot().top)
        compose.onNodeWithText(ui("失败")).assertDoesNotExist()
        compose.onNodeWithContentDescription(ui("失败")).assertIsDisplayed()
        compose.onNodeWithText(ui("已取消")).assertIsDisplayed()
        compose.runOnIdle {
            mounted = false
            entries = entries + read(3)
        }
        file(3).assertIsDisplayed()
        file(1).performClick()
        compose.onNodeWithText("/work/file-1.kt").assertIsDisplayed()
    }

    @Test fun singleOpensDirectlyAndCanChangeHeight() {
        entries = listOf(read(1))
        show()
        file(1).performClick()
        compose.onNodeWithText("/work/file-1.kt").assertIsDisplayed()
        fun top() = title().getUnclippedBoundsInRoot().top
        val half = top()
        compose.onNodeWithContentDescription(ui("全屏阅读")).performClick()
        assertTrue(top() < half)
        compose.onNodeWithContentDescription(ui("退出全屏")).performClick()
        assertEquals(half, top())
    }

    @Test fun jumpReachesTheEndOfATallExpandedLastCall() {
        val call = read(1)
        call.item.obj("detail").put("content", (1..58).joinToString("\n") { "log-$it" })
        entries = listOf(call)
        show()
        file(1).performClick()
        compose.onNodeWithText(ui("展开全部 {0} 行", displayCount(58))).performScrollTo().performClick()
        compose.onNodeWithContentDescription(ui("回到底部")).performClick()
        compose.onNodeWithText("log-58").assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("回到底部")).assertDoesNotExist()
    }

    @Test fun searchOpensPastPageLimitAndDoesNotFollowNewEntries() {
        entries = (1..64).map { read(it) }
        show()
        compose.runOnIdle { inspector.reveal(listOf(StreamRow(entries)), "tool:32") }
        compose.onNodeWithText("/work/file-32.kt").assertIsDisplayed()
        compose.runOnIdle { entries = entries + read(65) }
        compose.onNodeWithText("/work/file-32.kt").assertIsDisplayed()
        compose.onNodeWithContentDescription(ui("回到底部")).performClick()
        file(65).assertIsDisplayed()
        compose.runOnIdle { entries = entries + read(66) }
        file(66).assertIsDisplayed()
    }

    @Test fun splitPaneRetainsInPlaceExpansion() {
        show(split = true)
        summary().performClick()
        title().assertDoesNotExist()
        file(2).assertIsDisplayed()
        file(1).performClick()
        compose.onNodeWithText("/work/file-1.kt").assertIsDisplayed()
    }

    @Test fun tabletOpensLiveToolsBesideChatAndCanReselectTheSameGroup() {
        val panels = TabletPanels()
        compose.setContent {
            if (!active) return@setContent
            CompositionLocalProvider(
                LocalGlassLevel provides 0,
                LocalWorkspaceLayout provides WorkspaceLayout(300, 336),
                LocalTabletPanels provides panels,
            ) {
                CouiTheme {
                    Row(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f)) {
                            inspector = rememberToolInspector("chat")
                            ToolInspectorHost(listOf(StreamRow(entries)), true, null, inspector) {
                                if (mounted) StreamToolGroup(entries, true, "", null) {}
                            }
                        }
                        Box(Modifier.weight(1f).testTag("tools")) { panels.Content() }
                    }
                }
            }
        }
        val inPane = hasAnyAncestor(hasTestTag("tools"))
        val first = compose.onNode(inPane and hasText("file-1.kt", substring = true) and hasClickAction())
        val path = compose.onNode(inPane and hasText("/work/file-1.kt"))
        summary().performClick()
        title().assertDoesNotExist()
        first.assertIsDisplayed().performClick()
        path.assertIsDisplayed()
        compose.runOnIdle { panels.show(TabletPaneKind.Files) }
        first.assertDoesNotExist()
        summary().performClick()
        path.assertIsDisplayed()
        first.performClick()
        compose.runOnIdle {
            mounted = false
            entries = entries + read(3)
        }
        compose.onNode(inPane and hasText("file-3.kt", substring = true)).assertIsDisplayed()
        compose.runOnIdle { inspector.dismiss() }
        first.assertDoesNotExist()
    }
}
