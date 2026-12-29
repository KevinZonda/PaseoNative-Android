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
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.itos.coui.effect.CouiFloatingRenderer
import com.itos.coui.effect.CouiGlassPanelDefaults
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.design.cachedGlassPanel
import com.kevinzonda.paseo.navigation.NavigationBackdrop
import com.kevinzonda.paseo.navigation.navigationBackdrop
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NavigationBackdropTest {
    @get:Rule val compose = createComposeRule()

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
                    val capture = if (split) navigationBackdrop(source, true, 48.dp)
                        else NavigationBackdrop(Modifier.couiBackdrop(source))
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
