package com.kevinzonda.paseo

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Dp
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
        val port = TabletSizing(prefs, false, 800)
        assertEquals(268, port.width(TabletColumn.Left, 268, navigationRange(800)))
        assertEquals(726.dp, port.chatLimit)
        port.update(TabletColumn.Chat, 840)
        val narrow = TabletSizing(prefs, true, 800)
        assertEquals(350, narrow.width(TabletColumn.Left, 268, navigationRange(800)))
        assertEquals(Dp.Infinity, narrow.chatLimit)
        val restored = TabletSizing(prefs, true, 1280)
        assertEquals(410, restored[TabletColumn.Left])
        assertEquals(360, restored[TabletColumn.Right])
        restored.reset()
        assertEquals(726.dp, TabletSizing(prefs, true, 1280).chatLimit)
        assertEquals(840.dp, TabletSizing(prefs, false, 800).chatLimit)
    }

    @Test fun continuousSliderDragSavesItsFinalValue() {
        val sizing = TabletSizing(prefs, true, 1280)
        val column = TabletColumn.Left
        compose.setContent {
            if (visible) CouiTheme {
                CompositionLocalProvider(
                    LocalTabletSizing provides sizing,
                    LocalWorkspaceLayout provides WorkspaceLayout(300, 336),
                ) { TabletLayoutPreference() }
            }
        }
        compose.onNodeWithText(ui("平板布局")).performClick()
        val slider = compose.onNodeWithContentDescription(column.label)
        slider.performScrollTo()
        slider.performTouchInput {
            down(center.copy(x = width * .33f))
            moveTo(center.copy(x = width * .5f))
        }
        compose.waitForIdle()
        slider.performTouchInput {
            moveTo(center.copy(x = width * .85f))
            up()
        }
        compose.waitForIdle()
        assertTrue(TabletSizing(prefs, true, 1280)[column] > 340)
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
