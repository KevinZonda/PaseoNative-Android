package com.kevinzonda.paseo

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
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
import com.kevinzonda.paseo.design.LocalActivityPaused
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

    @Test fun scrimTracksTheDragWithoutRedrawingTheTranscript() {
        val drawer = SidePanelState(PanelSide.Chat)
        val token = drawer.begin()
        drawer.drag(token, PanelSide.Sessions, .25f)
        var draws = 0
        compose.setContent {
            Box(Modifier.size(300.dp, 240.dp).testTag("viewport")) {
                SidePanel(
                    drawerState = drawer,
                    drawerContent = { Box(Modifier.fillMaxSize().background(Color.Blue)) },
                    filesContent = {},
                ) {
                    Box(Modifier.fillMaxSize().drawBehind { draws++; drawRect(Color.White) })
                }
            }
        }
        fun checkScrim(progress: Float) {
            val image = compose.onNodeWithTag("viewport").captureToImage().toPixelMap()
            val pixel = image[image.width * 9 / 10, image.height / 2]
            assertEquals(1f - .46f * progress, pixel.red, .025f)
        }
        checkScrim(.25f)
        val before = compose.runOnIdle { draws }
        for (progress in listOf(.5f, .75f, .35f)) {
            compose.runOnIdle { drawer.drag(token, PanelSide.Sessions, progress) }
            checkScrim(progress)
        }
        compose.runOnIdle { assertEquals(before, draws) }
    }

    @Test fun repeatedVisitsReuseOnlyTheRecentDrawerAndLeaveChatInteractive() {
        val drawer = SidePanelState(PanelSide.Chat).apply { drag(begin(), PanelSide.Sessions, 1f) }
        var mounts = 0
        var disposals = 0
        var paused = false
        var chatTaps = 0
        var draws = 0
        var color by mutableStateOf(Color.Blue)
        compose.setContent {
            SidePanel(
                drawerContent = {
                    val inactive = LocalActivityPaused.current
                    SideEffect { paused = inactive }
                    DisposableEffect(Unit) {
                        mounts++
                        onDispose { disposals++ }
                    }
                    Box(Modifier.fillMaxSize().testTag("sessions").drawBehind {
                        draws++
                        drawRect(color)
                    }.clickable { error("hidden drawer received a tap") })
                },
                drawerState = drawer, filesContent = {},
            ) {
                Box(Modifier.fillMaxSize().testTag("chat").clickable { chatTaps++ })
            }
        }
        fun show(value: Float) = compose.runOnIdle {
            drawer.drag(drawer.begin(), PanelSide.Sessions, value)
        }
        show(0f)
        val parked = compose.runOnIdle { draws.also { color = Color.Red } }
        compose.onNodeWithTag("sessions").assertDoesNotExist()
        compose.onNodeWithTag("chat").performTouchInput { click(center) }
        compose.runOnIdle {
            assertEquals(1, chatTaps)
            assertEquals(parked, draws)
            assertTrue(paused)
            assertEquals(0, disposals)
        }
        show(1f)
        compose.onNodeWithTag("sessions").assertIsDisplayed()
        compose.runOnIdle {
            assertFalse(paused)
            assertEquals(1, mounts)
            assertTrue(draws > parked)
        }
        show(0f)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(10_200)
        compose.runOnIdle { assertEquals(1, disposals) }
    }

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
