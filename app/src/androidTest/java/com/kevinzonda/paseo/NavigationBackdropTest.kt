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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.itos.coui.effect.CouiFloatingRenderer
import com.itos.coui.effect.CouiGlassPanelDefaults
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.design.DockBackdrop
import com.kevinzonda.paseo.design.cachedGlassPanel
import com.kevinzonda.paseo.design.glass
import com.kevinzonda.paseo.design.rememberDockBackdrop
import com.kevinzonda.paseo.feature.composer.GalleryLayout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NavigationBackdropTest {
    @get:Rule val compose = createComposeRule()

    @Test fun gallerySamplesOnlyTheFooterAndKeepsTheLiveGridThroughResizes() {
        var split by mutableStateOf(true)
        var paneHeight by mutableStateOf(448.dp)
        var footer by mutableStateOf(48.dp)
        var shift by mutableFloatStateOf(0f)
        var sampledHeight = 0f
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1.125f)) {
                val source = key(split) {
                    rememberCouiBackdrop {
                        sampledHeight = size.height
                        drawContent()
                    }
                }
                Box(Modifier.size(230.dp, paneHeight).testTag("gallery")) {
                    GalleryLayout(source, split, content = { _, body ->
                        val capture = if (split) body else Modifier.couiBackdrop(source)
                        Box(Modifier.fillMaxSize().then(capture).background(Color.Cyan)) {
                            Column(Modifier.fillMaxSize().graphicsLayer { translationY = shift }) {
                                repeat(10) {
                                    Spacer(Modifier.fillMaxWidth().height(25.dp).background(Color.Magenta))
                                    Spacer(Modifier.height(20.dp))
                                }
                            }
                        }
                    }) {
                        Spacer(Modifier.width(190.dp).height(footer).glass(source, 28.dp, 2))
                    }
                }
            }
        }
        fun pixels() = compose.onNodeWithTag("gallery").captureToImage().asAndroidBitmap()
        val initial = pixels()
        val small = sampledHeight
        assertTrue(small in 1f..(initial.height / 2f))
        compose.runOnIdle { footer = 52.dp }
        pixels()
        assertEquals(small, sampledHeight, 0f)
        compose.runOnIdle { footer = 112.dp }
        val tray = pixels()
        assertTrue(sampledHeight > small && sampledHeight < tray.height)
        compose.runOnIdle { shift = -20f }
        val scrolled = pixels()
        assertFalse(tray.sameAs(scrolled))
        compose.runOnIdle { split = false }
        assertTrue(scrolled.sameAs(pixels()))
        compose.runOnIdle { paneHeight = 185.dp }
        val short = pixels()
        compose.runOnIdle { split = true }
        assertTrue(short.sameAs(pixels()))
        assertEquals(short.height, sampledHeight.toInt())
    }

    @Test fun dockStripMatchesFullCaptureAfterContentAndSizeChanges() {
        var split by mutableStateOf(false)
        var resized by mutableStateOf(false)
        var slide by mutableFloatStateOf(0f)
        var tint by mutableStateOf(Color.Magenta)
        var height = 0f
        var clicks = 0
        compose.setContent {
            val source = key(split) {
                rememberCouiBackdrop {
                    height = size.height
                    drawContent()
                }
            }
            val density = LocalDensity.current.density
            val renderer = remember { CouiFloatingRenderer.standalone() }
            val material = CouiGlassPanelDefaults.material(false, Color.White).copy(blurRadius = 25f)
            val shadow = CouiGlassPanelDefaults.shadow(false, density, false)
            CompositionLocalProvider(LocalLayoutDirection provides if (resized) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                BoxWithConstraints(Modifier.size(240.dp, if (resized) 260.dp else 320.dp).testTag("pane").graphicsLayer { translationX = slide }) {
                    val capture = if (split) rememberDockBackdrop(source, true, constraints.maxHeight, 48.dp)
                        else DockBackdrop(Modifier.couiBackdrop(source))
                    Box(Modifier.fillMaxSize().then(capture.body).background(tint)
                        .clickable(interactionSource = null, indication = null) { clicks++ }) {
                        Box(Modifier.align(Alignment.BottomStart).width(80.dp).fillMaxHeight().background(Color.Blue))
                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(57.dp).background(Color.White))
                    }
                    capture.strip?.let { Spacer(it.align(Alignment.BottomCenter)) }
                    Box(Modifier.align(Alignment.BottomStart).padding(12.dp).size(152.dp, 48.dp)
                        .cachedGlassPanel(source, renderer, CouiShape(24.dp, 2f), material, shadow, false))
                }
            }
        }
        val pane = compose.onNodeWithTag("pane")
        fun pixels() = pane.captureToImage().asAndroidBitmap()
        val full = pixels()
        assertEquals(full.height, height.toInt())
        compose.runOnIdle { split = true }
        assertTrue(full.sameAs(pixels()))
        assertTrue(height in 1f..(full.height * .5f))
        pane.performTouchInput { click(Offset(width * .94f, center.y * 1.9f)) }
        compose.runOnIdle {
            assertEquals(1, clicks)
            tint = Color.Cyan
        }
        val recolored = pixels()
        assertFalse(full.sameAs(recolored))
        compose.runOnIdle { resized = true }
        val changed = pixels()
        compose.runOnIdle { split = false }
        assertTrue(changed.sameAs(pixels()))
        compose.runOnIdle { resized = false }
        assertTrue(recolored.sameAs(pixels()))
        // Compare the clipped, partially revealed phone drawer with the full source.
        compose.runOnIdle { slide = -recolored.width * .45f }
        val partial = pixels()
        compose.runOnIdle { split = true }
        assertTrue(partial.sameAs(pixels()))
    }
}
