package com.kevinzonda.paseo

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.theme.CouiTheme
import com.kevinzonda.paseo.navigation.*
import com.kevinzonda.paseo.ui.PanelSide
import com.kevinzonda.paseo.ui.SidePanel
import com.kevinzonda.paseo.ui.SidePanelState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TabletPaneMotionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun threePaneSlideOnlyReflowsOncePerDirection() = checkSlide(1280, LayoutDirection.Ltr)

    @Test fun widerSessionsReplaceNarrowFilesDuringRtlBackAndCancel() = checkSlide(960, LayoutDirection.Rtl)

    private fun checkSlide(width: Int, direction: LayoutDirection) {
        val prefs = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("test_pane_motion", Context.MODE_PRIVATE)
        val sizing = TabletSizing(prefs, true, width).apply {
            update(TabletColumn.Left, 420, save = false)
            update(TabletColumn.Right, 280, save = false)
        }
        val drawer = SidePanelState(PanelSide.Files)
        lateinit var scope: CoroutineScope
        val widths = mutableSetOf<Int>()
        var chat = 0f..0f
        var files = 0f..0f
        var sessions = 0f..0f
        fun Modifier.bounds(record: (ClosedFloatingPointRange<Float>) -> Unit) = onGloballyPositioned {
            val x = it.positionInRoot().x
            record(x..(x + it.size.width))
        }
        compose.setContent {
            CouiTheme {
                scope = rememberCoroutineScope()
                CompositionLocalProvider(
                    LocalLayoutDirection provides direction,
                    LocalTabletSizing provides sizing,
                    LocalWorkspaceLayout provides workspaceLayout(width, 800, 1f),
                ) {
                    Box(Modifier.requiredSize(width.dp, 500.dp)) {
                        SidePanel(
                            drawerState = drawer,
                            drawerContent = { Spacer(Modifier.fillMaxSize().bounds { sessions = it }) },
                            filesContent = { Spacer(Modifier.fillMaxSize().bounds { files = it }) },
                        ) {
                            Spacer(Modifier.fillMaxSize().onSizeChanged { widths.add(it.width) }.bounds { chat = it })
                        }
                    }
                }
            }
        }
        val token = compose.runOnIdle { drawer.begin() }
        val positions = mutableSetOf<Float>()
        for (fraction in listOf(.85f, .55f, .1f, .35f, .7f)) {
            compose.runOnIdle { drawer.drag(token, PanelSide.Files, -fraction) }
            compose.runOnIdle {
                val left = if (direction == LayoutDirection.Ltr) sessions else files
                val right = if (direction == LayoutDirection.Ltr) files else sessions
                assertTrue("Overlapping panes: $left $chat $right",
                    left.endInclusive <= chat.start + 1 && chat.endInclusive <= right.start + 1)
                positions.add(chat.start)
            }
        }
        compose.runOnIdle { scope.launch { drawer.move(PanelSide.Files, id = token) } }
        compose.runOnIdle { scope.launch { drawer.close() } }
        compose.runOnIdle { scope.launch { drawer.files() } }
        compose.runOnIdle {
            assertEquals(-1f, drawer.offset)
            assertEquals(5, positions.size)
            assertEquals("Only the two endpoint widths should be measured: $widths", 2, widths.size)
        }
    }
}
