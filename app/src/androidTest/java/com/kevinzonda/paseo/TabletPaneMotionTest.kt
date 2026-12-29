package com.kevinzonda.paseo

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.itos.coui.theme.CouiTheme
import com.kevinzonda.paseo.feature.media.RichMarkdown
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

    @Test fun streamingTailStaysVisibleAcrossResizeAndRetry() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = compose.runOnIdle { PaseoModel(app) }
        val sizing = TabletSizing(app.getSharedPreferences("stream_resize", Context.MODE_PRIVATE), true, 1280)
        val right = TabletColumn.Right
        sizing.update(right, 336, save = false)
        val drawer = SidePanelState(PanelSide.Files)
        val list = LazyListState()
        val widths = mutableSetOf<Int>()
        fun paragraphs(count: Int) = (1..count).joinToString("\n\n") { "Paragraph $it" }
        var source by mutableStateOf(paragraphs(160))
        compose.setContent {
            CouiTheme {
                CompositionLocalProvider(
                    LocalTabletSizing provides sizing,
                    LocalWorkspaceLayout provides workspaceLayout(1280, 800, 1f),
                ) {
                    Box(Modifier.requiredSize(1280.dp, 360.dp)) {
                        SidePanel(drawerContent = {}, drawerState = drawer, filesContent = {}) {
                            LazyColumn(Modifier.fillMaxSize().onSizeChanged { widths.add(it.width) },
                                state = list, reverseLayout = true) {
                                item("reply") { RichMarkdown(model, source, 16f, "reply", true, listState = list) }
                            }
                        }
                    }
                }
            }
        }
        fun checkTail(count: Int) {
            val tail = "Paragraph $count"
            compose.waitUntil(20_000) { compose.onAllNodesWithText(tail).fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            compose.onNodeWithText(tail).assertIsDisplayed()
            val nodes = compose.onAllNodes(hasText("Paragraph ", substring = true)).fetchSemanticsNodes()
            assertTrue("Offscreen paragraphs mounted: ${nodes.size}", nodes.size in 2..30)
        }
        checkTail(160)
        compose.runOnIdle { sizing.dragging = right }
        for (width in 339..360 step 3) compose.runOnIdle { sizing.update(right, width, save = false) }
        compose.runOnIdle { source = paragraphs(161) }
        checkTail(161)
        compose.runOnIdle {
            assertEquals(1, widths.size)
            sizing.update(right, 360)
            sizing.dragging = null
        }
        checkTail(161)
        compose.runOnIdle {
            assertEquals(2, widths.size)
            source = paragraphs(50)
        }
        checkTail(50)
    }

    @Test fun threePaneSlideOnlyReflowsOncePerDirection() = checkSlide(1280, LayoutDirection.Ltr)

    @Test fun widerSessionsReplaceNarrowFilesDuringRtlBackAndCancel() = checkSlide(960, LayoutDirection.Rtl)

    @Test fun dividerPreviewAndFileZoomOnlyRemeasureAtEndpoints() {
        val prefs = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("test_tablet_resize", Context.MODE_PRIVATE)
        val sizing = TabletSizing(prefs, true, 1280).apply {
            update(TabletColumn.Left, 300, save = false)
            update(TabletColumn.Right, 336, save = false)
        }
        val drawer = SidePanelState(PanelSide.Files)
        val chat = mutableListOf<Int>()
        val files = mutableListOf<Int>()
        lateinit var enlarged: MutableState<Boolean>
        compose.setContent {
            CouiTheme {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalTabletSizing provides sizing,
                    LocalWorkspaceLayout provides workspaceLayout(1280, 800, 1f),
                ) {
                    Box(Modifier.requiredSize(1280.dp, 500.dp)) {
                        SidePanel(
                            drawerState = drawer, drawerContent = {},
                            filesContent = {
                                enlarged = checkNotNull(LocalExpandPanel.current)
                                Spacer(Modifier.fillMaxSize().onSizeChanged { files.add(it.width) })
                            },
                        ) {
                            Spacer(Modifier.fillMaxSize().onSizeChanged { chat.add(it.width) })
                        }
                    }
                }
            }
        }
        val right = TabletColumn.Right
        compose.runOnIdle { sizing.dragging = right }
        for (width in listOf(348, 360, 372, 384)) {
            compose.runOnIdle { sizing.update(right, width, save = false) }
            compose.runOnIdle {
                assertEquals(width.dp, sizing.handleWidth(right, 336.dp))
                assertEquals(336, sizing[right])
                assertEquals(1, chat.distinct().size)
                assertEquals(1, files.distinct().size)
            }
        }
        compose.runOnIdle {
            sizing.update(right, 384)
            sizing.dragging = null
        }
        compose.runOnIdle {
            assertEquals(2, chat.distinct().size)
            assertEquals(2, files.distinct().size)
            assertTrue(chat.last() < chat.first())
            assertTrue(files.last() > files.first())
            enlarged.value = true
        }
        compose.runOnIdle {
            assertTrue(files.last() > files.first())
            enlarged.value = false
        }
        compose.runOnIdle {
            assertEquals("Unexpected chat widths: $chat", 3, chat.distinct().size)
            assertEquals("Unexpected file widths: $files", 3, files.distinct().size)
            assertEquals(files.distinct()[1], files.last())
        }
    }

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
