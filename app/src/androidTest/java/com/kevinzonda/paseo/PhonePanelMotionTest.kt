package com.kevinzonda.paseo

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.itos.coui.theme.CouiTheme
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.navigation.NavigationIsland
import com.kevinzonda.paseo.ui.PanelSide
import com.kevinzonda.paseo.ui.SidePanel
import com.kevinzonda.paseo.ui.SidePanelState
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PhonePanelMotionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun partialDrawersKeepPhysicalEdgesAndOnlyInterceptTheirVisibleArea() {
        val state = SidePanelState(PanelSide.Chat).apply { motion = false }
        var taps = 0
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Box(Modifier.size(300.dp, 240.dp).testTag("viewport")) {
                    val panel: @Composable () -> Unit = {
                        Box(Modifier.fillMaxSize().testTag("panel").clickable { taps++ })
                    }
                    SidePanel(drawerContent = panel, drawerState = state, filesContent = panel) {}
                }
            }
        }
        val root = compose.onNodeWithTag("viewport")
        for (side in listOf(PanelSide.Sessions, PanelSide.Files)) {
            val token = compose.runOnIdle { state.begin() }
            for (fraction in listOf(.2f, .65f, .5f)) {
                compose.runOnIdle { state.drag(token, side, side.sign * fraction) }
                val panel = compose.onNodeWithTag("panel").fetchSemanticsNode()
                val visible = panel.boundsInRoot
                val viewport = root.fetchSemanticsNode().boundsInRoot
                val edge = if (side == PanelSide.Sessions) visible.right - viewport.left
                    else viewport.right - visible.left
                assertEquals(panel.size.width * fraction, edge, 1.1f)
            }
            val before = taps
            val x = if (side == PanelSide.Sessions) .2f else .8f
            root.performTouchInput { click(Offset(width * x, center.y)) }
            compose.runOnIdle { assertEquals(before + 1, taps) }
            root.performTouchInput { click(Offset(width * (1f - x), center.y)) }
            compose.runOnIdle {
                assertEquals(before + 1, taps)
                assertFalse(state.isOpen)
            }
        }
    }

    @Test fun islandInitiallyOutsideViewportMatchesFullyOpenGlassAfterDrag() {
        val state = SidePanelState(PanelSide.Chat)
        val token = state.begin()
        compose.setContent {
            CouiTheme(darkTheme = false) {
                CompositionLocalProvider(LocalMotion provides false) {
                    SidePanel(
                        drawerState = state,
                        drawerContent = {
                            val source = rememberCouiBackdrop()
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Box(Modifier.matchParentSize().couiBackdrop(source).background(Color.Blue))
                                Box(Modifier.testTag("glass").padding(16.dp)) {
                                    NavigationIsland(source, level = 1) { Spacer(Modifier.width(128.dp)) }
                                }
                            }
                        },
                        filesContent = {},
                    ) {}
                }
            }
        }
        fun drag(fraction: Float) {
            compose.runOnIdle { state.drag(token, PanelSide.Sessions, fraction) }
            compose.waitForIdle()
        }
        fun sample(): List<Color> {
            val pixels = compose.onNodeWithTag("glass").captureToImage().toPixelMap()
            return buildList {
                for (y in 0 until pixels.height step 4)
                    for (x in 0 until pixels.width step 4) add(pixels[x, y])
            }
        }
        drag(1f)
        val reference = sample()
        assertTrue("Expected visible glass over blue", reference.any { it.red > .25f })
        drag(0f)
        compose.onNodeWithTag("glass").assertDoesNotExist()
        drag(.04f)
        drag(.5f)
        drag(1f)
        val result = sample()
        assertEquals(reference.size, result.size)
        val changed = reference.zip(result).count { (a, b) ->
            maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue)) > .03f
        }
        assertTrue("Clipped or stale glass: $changed differing samples", changed < result.size / 100)
    }
}
