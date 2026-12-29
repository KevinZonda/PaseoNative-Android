package com.kevinzonda.paseo

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.design.LocalGlassLevel
import com.kevinzonda.paseo.design.glass
import com.kevinzonda.paseo.feature.chat.ChatTranscript
import com.kevinzonda.paseo.feature.chat.ChatViewport
import com.kevinzonda.paseo.feature.chat.rememberChatBands
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ChatBackdropTest {
    @get:Rule val compose = createComposeRule()

    @Test fun opaqueEdgeCullingMatchesTheUnclippedTranscript() {
        var level by mutableIntStateOf(1)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1.125f), LocalGlassLevel provides level) {
                val viewport = ChatViewport(387.dp, 21.dp, 60.dp, keyboard = false)
                val source = rememberCouiBackdrop()
                Box(Modifier.size(200.dp, viewport.height).background(Color.Red).testTag("chat")) {
                    ChatTranscript(source, viewport, 91.dp, false) {
                        Box(Modifier.fillMaxSize().background(Color.Blue))
                    }
                }
            }
        }
        val pane = compose.onNodeWithTag("chat")
        val full = pane.captureToImage().asAndroidBitmap()
        compose.runOnIdle { level = 0 }
        assertTrue(full.sameAs(pane.captureToImage().asAndroidBitmap()))
    }

    @Test fun bothGlassEdgesMatchFullCaptureAndKeepTheTranscriptInteractive() {
        var split by mutableStateOf(false)
        var joined by mutableStateOf(true)
        var dock by mutableStateOf(88.dp)
        var shift by mutableFloatStateOf(0f)
        var level by mutableIntStateOf(1)
        var height = 0f
        var taps = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1.125f), LocalGlassLevel provides level) {
                val viewport = ChatViewport(551.dp, 0.dp, 60.dp, keyboard = false)
                val source = rememberCouiBackdrop {
                    height = size.height
                    drawContent()
                }
                val bands = if (split) rememberChatBands(source, viewport, dock, 58.dp, joined) else null
                Box(Modifier.size(242.dp, viewport.height).testTag("chat")) {
                    ChatTranscript(source, viewport, dock, false, bands) {
                        Box(Modifier.fillMaxSize().background(Color.Cyan)
                            .clickable(interactionSource = null, indication = null) { taps++ }) {
                            Column(Modifier.fillMaxSize().graphicsLayer { translationY = shift }) {
                                repeat(11) {
                                    Spacer(Modifier.fillMaxWidth().height(25.dp).background(Color.Magenta))
                                    Spacer(Modifier.height(25.dp))
                                }
                            }
                        }
                    }
                    if (joined) Box(Modifier.align(Alignment.TopCenter).padding(top = 6.dp)
                        .size(200.dp, 60.dp).glass(bands?.header ?: source, 30.dp, level))
                    Box(Modifier.align(Alignment.BottomCenter).padding(bottom = dock + 12.dp)
                        .size(86.dp, 46.dp).glass(source, 23.dp, level))
                    Box(Modifier.align(Alignment.BottomCenter).size(210.dp, dock).glass(source, 24.dp, level))
                }
            }
        }
        val pane = compose.onNodeWithTag("chat")
        fun pixels() = pane.captureToImage().asAndroidBitmap()
        val full = pixels()
        assertEquals(full.height, height.toInt())
        compose.runOnIdle { split = true }
        assertTrue(full.sameAs(pixels()))
        assertTrue(height in 1f..(full.height / 2f))
        pane.performTouchInput {
            click(Offset(3f, 24f))
            click(center)
            click(Offset(3f, full.height - 24f))
        }
        compose.runOnIdle {
            assertEquals(3, taps)
            shift = -17f
            level = 2
            dock = 113.dp
        }
        val moved = pixels()
        assertFalse(moved.sameAs(full))
        compose.runOnIdle { split = false }
        assertTrue(moved.sameAs(pixels()))
        compose.runOnIdle { joined = false }
        val idle = pixels()
        compose.runOnIdle { split = true }
        assertTrue(idle.sameAs(pixels()))
        compose.runOnIdle { dock = 320.dp }
        assertEquals(full.height, pixels().height)
        assertEquals(full.height, height.toInt())
    }
}
