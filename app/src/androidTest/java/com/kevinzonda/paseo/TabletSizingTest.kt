package com.kevinzonda.paseo

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.theme.CouiTheme
import com.kevinzonda.paseo.navigation.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TabletSizingTest {
    @get:Rule val compose = createComposeRule()
    private val prefs = InstrumentationRegistry.getInstrumentation().targetContext
        .getSharedPreferences("test_tablet_sizing", Context.MODE_PRIVATE)

    private var visible by mutableStateOf(true)

    @After fun clear() {
        // Dispose COUI springs on the UI thread before the test dispatcher tears down.
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        prefs.edit().clear().apply()
    }

    @Test fun orientationAndWindowChangesPreserveIndependentPreferences() {
        val land = TabletSizing(prefs, true, 1280)
        land.update(TabletColumn.Left, 410)
        land.update(TabletColumn.Right, 360)
        land.update(TabletColumn.Chat, -1)
        land.update(TabletColumn.Composer, 620)
        val port = TabletSizing(prefs, false, 800)
        assertEquals(268, port.width(TabletColumn.Left, 268, navigationRange(800)))
        assertEquals(726.dp, port.chatLimit)
        assertEquals(880.dp, port.composerLimit)
        port.update(TabletColumn.Chat, 840)
        port.update(TabletColumn.Composer, -1)
        val narrow = TabletSizing(prefs, true, 800)
        assertEquals(350, narrow.width(TabletColumn.Left, 268, navigationRange(800)))
        assertEquals(Dp.Infinity, narrow.chatLimit)
        assertEquals(620.dp, narrow.composerLimit)
        val restored = TabletSizing(prefs, true, 1280)
        assertEquals(410, restored[TabletColumn.Left])
        assertEquals(360, restored[TabletColumn.Right])
        restored.reset()
        assertEquals(726.dp, TabletSizing(prefs, true, 1280).chatLimit)
        assertEquals(880.dp, TabletSizing(prefs, true, 1280).composerLimit)
        assertEquals(840.dp, TabletSizing(prefs, false, 800).chatLimit)
        assertEquals(Dp.Infinity, TabletSizing(prefs, false, 800).composerLimit)
    }

    private fun openSettings(sizing: TabletSizing, height: Int = if (sizing.landscape) 800 else 1280) {
        var open by mutableStateOf(false)
        compose.setContent {
            if (visible) CouiTheme {
                CompositionLocalProvider(
                    LocalTabletSizing provides sizing,
                    LocalWorkspaceLayout provides workspaceLayout(sizing.windowWidth, height, 1f),
                ) {
                    if (open) TabletLayoutForm(height)
                    else TabletLayoutPreference { open = true }
                }
            }
        }
        compose.onNodeWithText(ui("平板布局")).performClick()
    }

    @Test fun orientationSelectorUsesRotatedBoundsAndOnlyResetsTheChosenOrientation() {
        val land = TabletSizing(prefs, true, 1280)
        land.update(TabletColumn.Chat, 928)
        openSettings(land)
        compose.onNodeWithText(ui("竖屏")).performClick()
        compose.onNodeWithContentDescription("${ui("会话")} 268 dp").assertExists()
        compose.onNodeWithContentDescription("${ui("消息")} 488 dp").assertExists()
        compose.onAllNodesWithText(ui("铺满")).onFirst().performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(Dp.Infinity, TabletSizing(prefs, false, 800).chatLimit)
            assertEquals(928.dp, land.chatLimit)
        }
        compose.onNodeWithText(ui("恢复默认布局")).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(726.dp, TabletSizing(prefs, false, 800).chatLimit)
            assertEquals(928.dp, TabletSizing(prefs, true, 1280).chatLimit)
        }
        compose.onNodeWithText(ui("横屏")).performScrollTo().performClick()
        compose.onNodeWithContentDescription("${ui("会话")} 300 dp").assertExists()
        compose.onNodeWithText("928 dp").assertExists()
    }

    @Test fun narrowWindowHidesEntryAndDisablesAnOpenPageUntilWideAgain() {
        val land = TabletSizing(prefs, true, 1280)
        var sizing by mutableStateOf<TabletSizing?>(null)
        var open by mutableStateOf(false)
        compose.setContent {
            if (visible) CouiTheme {
                CompositionLocalProvider(LocalTabletSizing provides sizing) {
                    if (open) TabletLayoutForm(800)
                    else TabletLayoutPreference { open = true }
                }
            }
        }
        compose.onNodeWithText(ui("平板布局")).assertDoesNotExist()
        compose.runOnIdle { sizing = land }
        compose.onNodeWithText(ui("平板布局")).performClick()
        compose.onNodeWithText(TabletColumn.Chat.label).assertExists()
        compose.runOnIdle { sizing = null }
        compose.onNodeWithText(ui("请放大窗口以调整平板布局。")).assertIsDisplayed()
        compose.onNodeWithText(TabletColumn.Chat.label).assertDoesNotExist()
        compose.runOnIdle { sizing = land }
        compose.onNodeWithText(TabletColumn.Chat.label).assertExists()
    }

    @Test fun returningFromFillRestoresCustomChatWidth() {
        val sizing = TabletSizing(prefs, true, 1280)
        sizing.update(TabletColumn.Chat, 928)
        openSettings(sizing)
        compose.onAllNodesWithText(ui("铺满")).onFirst().performScrollTo().performClick()
        compose.runOnIdle { assertEquals(Dp.Infinity, sizing.chatLimit) }
        compose.onAllNodesWithText(ui("自定义"))[2].performScrollTo().performClick()
        compose.runOnIdle { assertEquals(928.dp, TabletSizing(prefs, true, 1280).chatLimit) }
    }

    @Test fun shortWideWindowKeepsChatAndComposerControlsWithoutSidebarSettings() {
        val sizing = TabletSizing(prefs, true, 1280)
        sizing.update(TabletColumn.Composer, 560)
        openSettings(sizing, height = 479)
        compose.onNodeWithText(ui("竖屏")).assertDoesNotExist()
        compose.onNodeWithText(ui("分栏预览（dp）")).assertDoesNotExist()
        compose.onNodeWithText(TabletColumn.Left.label).assertDoesNotExist()
        compose.onNodeWithText(TabletColumn.Right.label).assertDoesNotExist()
        compose.onNodeWithText(TabletColumn.Chat.label).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(TabletColumn.Composer.label).performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText(ui("铺满")).onLast().performScrollTo().performClick()
        compose.runOnIdle { assertEquals(Dp.Infinity, sizing.composerLimit) }
        compose.onAllNodesWithText(ui("自定义")).onLast().performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(560.dp, sizing.composerLimit)
            assertEquals(726.dp, sizing.chatLimit)
        }
    }

    @Test fun previewShowsEffectiveWidthsWithoutOverwritingCustomSizes() {
        val sizing = TabletSizing(prefs, true, 1200)
        sizing.update(TabletColumn.Left, 420)
        sizing.update(TabletColumn.Right, 520)
        openSettings(sizing)
        compose.onNodeWithContentDescription("${ui("会话")} 360 dp").assertExists()
        compose.onNodeWithContentDescription("${ui("消息")} 560 dp").assertExists()
        compose.onNodeWithContentDescription("${ui("文件")} 280 dp").assertExists()
        compose.runOnIdle {
            assertEquals(420, sizing[TabletColumn.Left])
            assertEquals(520, sizing[TabletColumn.Right])
        }
    }

    @Test fun twoPanePreviewShowsSessionsAndFilesAsAlternatives() {
        openSettings(TabletSizing(prefs, false, 800))
        compose.onNodeWithContentDescription("${ui("会话")} 268 dp").assertExists()
        compose.onNodeWithContentDescription("${ui("消息")} 532 dp").assertExists()
        compose.onNodeWithContentDescription("${ui("消息")} 488 dp").assertExists()
        compose.onNodeWithContentDescription("${ui("文件")} 312 dp").assertExists()
    }

    @Test fun customWidthsSurviveAutoAndRecreationUntilResetForThatOrientation() {
        val widths = mapOf(
            TabletColumn.Left to 410, TabletColumn.Right to 500, TabletColumn.Chat to 928, TabletColumn.Composer to 640,
        )
        val land = TabletSizing(prefs, true, 1600)
        val port = TabletSizing(prefs, false, 800)
        for ((column, width) in widths) {
            land.update(column, width)
            land.update(column, 0)
            port.update(column, width - 30)
            port.update(column, 0)
        }
        val restored = TabletSizing(prefs, true, 1200)
        for ((column, width) in widths) {
            assertEquals(0, restored[column])
            assertEquals(width, restored.customWidth(column, column.range.first))
        }
        restored.reset()
        for ((column, width) in widths) {
            assertEquals(column.range.first, restored.customWidth(column, column.range.first))
            assertEquals(width - 30, port.customWidth(column, column.range.first))
        }
    }

    @Test fun continuousSliderDragSavesItsFinalValue() {
        val sizing = TabletSizing(prefs, true, 1280)
        val column = TabletColumn.Left
        openSettings(sizing)
        val slider = compose.onNodeWithContentDescription(column.label)
        slider.performScrollTo()
        val initial = compose.onNodeWithContentDescription("${ui("会话")} 300 dp")
        initial.assertExists()
        slider.performTouchInput {
            down(center.copy(x = width * .33f))
            moveTo(center.copy(x = width * .5f))
        }
        compose.waitForIdle()
        initial.assertDoesNotExist()
        assertEquals(0, TabletSizing(prefs, true, 1280)[column])
        slider.performTouchInput {
            moveTo(center.copy(x = width * .85f))
            up()
        }
        compose.waitForIdle()
        assertTrue(TabletSizing(prefs, true, 1280)[column] > 340)
    }

    @Test fun fixedRangeHasNoHandleAndBoundaryGesturesKeepTheUnclampedPreference() {
        val column = TabletColumn.Right
        val sizing = TabletSizing(prefs, true, 1200)
        sizing.update(column, 520)
        var navigation by mutableIntStateOf(360)
        compose.setContent {
            CouiTheme {
                Box(Modifier.fillMaxSize()) {
                    val range = inspectorRange(1200, navigation, 0)
                    PaneHandle(sizing, column, sizing.width(column, 320, range).dp, range)
                }
            }
        }
        val handle = compose.onNodeWithContentDescription(column.label)
        handle.assertDoesNotExist()
        compose.runOnIdle { navigation = 340 }
        handle.performSemanticsAction(SemanticsActions.SetProgress) { assertFalse(it(320f)) }
        handle.performTouchInput {
            down(center)
            moveTo(center.copy(x = center.x + 50.dp.toPx()))
            moveTo(center.copy(x = center.x - 30.dp.toPx()))
            up()
        }
        compose.runOnIdle {
            assertNull(sizing.dragging)
            assertEquals(520, sizing[column])
            assertEquals(520, TabletSizing(prefs, true, 1600)[column])
        }
    }

    @Test fun draggingAgainstTheLimitDoesNotSwitchAutoToCustom() {
        val column = TabletColumn.Left
        val sizing = TabletSizing(prefs, true, 760)
        compose.setContent {
            CouiTheme {
                Box(Modifier.fillMaxSize()) {
                    val range = navigationRange(760)
                    PaneHandle(sizing, column, sizing.width(column, 310, range).dp, range)
                }
            }
        }
        compose.onNodeWithContentDescription(column.label).performTouchInput {
            swipe(center, center.copy(x = center.x + 32.dp.toPx()), 200)
        }
        compose.runOnIdle {
            assertEquals(0, sizing[column])
            assertEquals(0, TabletSizing(prefs, true, 1280)[column])
        }
    }

    @Test fun rtlFileHandleMovesBeforeReleaseAndCancelLeavesAutoWidthIntact() {
        val sizing = TabletSizing(prefs, true, 1280)
        val column = TabletColumn.Right
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Box(Modifier.fillMaxSize()) {
                    PaneHandle(sizing, column, sizing.width(column, 280, column.range).dp, column.range)
                }
            }
        }
        val handle = compose.onNodeWithContentDescription(column.label)
        val start = handle.fetchSemanticsNode().boundsInRoot.left
        handle.performTouchInput {
            down(center)
            moveTo(center.copy(x = center.x + 18.dp.toPx()))
            moveTo(center.copy(x = center.x + 36.dp.toPx()))
        }
        compose.waitForIdle()
        assertTrue(handle.fetchSemanticsNode().boundsInRoot.left > start)
        compose.runOnIdle {
            assertEquals(column, sizing.dragging)
            assertEquals(0, sizing[column])
        }
        handle.performTouchInput { cancel() }
        compose.waitForIdle()
        assertEquals(start, handle.fetchSemanticsNode().boundsInRoot.left, 1f)
        compose.runOnIdle {
            assertNull(sizing.dragging)
            assertEquals(0, sizing[column])
            assertEquals(0, TabletSizing(prefs, true, 1280)[column])
        }
    }

    @Test fun dragSavesAndDoubleTapResetsOneDivider() {
        val sizing = TabletSizing(prefs, true, 1280)
        val column = TabletColumn.Left
        sizing.update(TabletColumn.Right, 370)
        compose.setContent {
            CouiTheme {
                Box(Modifier.fillMaxSize()) {
                    PaneHandle(sizing, column, sizing.width(column, 280, column.range).dp, column.range)
                }
            }
        }
        val handle = compose.onNodeWithContentDescription(column.label)
        handle.performTouchInput { swipe(center, center.copy(x = center.x - 90.dp.toPx()), 350) }
        compose.runOnIdle {
            assertEquals(240, TabletSizing(prefs, true, 1280)[column])
            assertNull(sizing.dragging)
        }
        handle.performTouchInput { doubleClick() }
        compose.runOnIdle {
            val restored = TabletSizing(prefs, true, 1280)
            assertEquals(280, restored.width(column, 280, column.range))
            assertEquals(370, restored[TabletColumn.Right])
        }
    }
}
