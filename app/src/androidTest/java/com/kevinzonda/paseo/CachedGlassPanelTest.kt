package com.kevinzonda.paseo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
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
import com.itos.coui.effect.couiGlassPanel
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.design.GlassOutline
import com.kevinzonda.paseo.design.cachedGlassPanel
import com.kevinzonda.paseo.design.rememberGlassShape
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CachedGlassPanelTest {
    @get:Rule val compose = createComposeRule()

    @Test fun outlineCacheIsLocalAndKeepsOnlyTheLatestGeometry() {
        val shape = CouiShape(18.dp, 2.22f)
        val panel = GlassOutline(shape)
        val size = Size(240f, 90f)
        val first = panel.createOutline(size, LayoutDirection.Ltr, Density(2f))
        assertSame(first, panel.createOutline(size, LayoutDirection.Ltr, Density(2f)))
        assertNotSame(first, GlassOutline(shape).createOutline(size, LayoutDirection.Ltr, Density(2f)))
        val rtl = panel.createOutline(size, LayoutDirection.Rtl, Density(2f))
        assertNotSame(first, rtl)
        val dense = panel.createOutline(size, LayoutDirection.Rtl, Density(3f))
        assertNotSame(rtl, dense)
        assertNotSame(dense, panel.createOutline(Size(200f, 90f), LayoutDirection.Rtl, Density(3f)))
        assertNotSame(dense, panel.createOutline(size, LayoutDirection.Rtl, Density(3f)))
    }

    @Test fun movingAndResizingThePanelMatchesCouiPixels() {
        var optimized by mutableStateOf(false)
        var moved by mutableStateOf(false)
        compose.setContent {
            val backdrop = rememberCouiBackdrop()
            val renderer = remember { CouiFloatingRenderer.standalone() }
            val shape = if (moved) CouiShape(13.dp, 2.22f) else CouiShape(24.dp, 2f)
            val material = CouiGlassPanelDefaults.material(false, Color.White).copy(blurRadius = 25f)
            val shadow = CouiGlassPanelDefaults.shadow(false, LocalDensity.current.density, moved)
            Box(Modifier.size(240.dp, 120.dp).testTag("scene"), contentAlignment = Alignment.Center) {
                val colors = listOf(Color.Magenta, Color.White, Color.Cyan)
                Box(Modifier.matchParentSize().couiBackdrop(backdrop).background(Brush.horizontalGradient(colors)))
                val outline = if (optimized) rememberGlassShape(shape) else shape
                val panel = Modifier.offset(x = if (moved) 24.dp else 0.dp)
                    .size(if (moved) 144.dp else 116.dp, 48.dp)
                val surface = if (optimized) {
                    panel.cachedGlassPanel(backdrop, renderer, outline, material, shadow, moved)
                } else {
                    panel.couiGlassPanel(backdrop, renderer, false, shape, material, shadow, moved)
                }
                Box(surface.background(Color.White.copy(.3f), outline).border(.75.dp, Color.Blue, outline)) {
                    Box(Modifier.size(24.dp).background(Color.Black))
                }
            }
        }
        fun pixels() = compose.onNodeWithTag("scene").captureToImage().asAndroidBitmap()
        val reference = pixels()
        compose.runOnIdle { optimized = true }
        assertTrue(reference.sameAs(pixels()))
        compose.runOnIdle { moved = true }
        val changed = pixels()
        assertFalse(reference.sameAs(changed))
        compose.runOnIdle { optimized = false }
        assertTrue(changed.sameAs(pixels()))
    }
}
