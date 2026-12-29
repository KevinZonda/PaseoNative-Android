package com.kevinzonda.paseo.design

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.effect.CouiFloatingMaterial
import com.itos.coui.effect.CouiFloatingRenderer
import com.itos.coui.effect.CouiFloatingShadow
import com.itos.coui.effect.CouiFloatingSurface
import com.itos.coui.effect.couiFloatingSurface
import com.itos.coui.shape.CouiShape

// The path is local to one panel. Moving it changes COUI's viewport and shadow inputs,
// but only a change to its geometry requires sampling the smooth corners again.
internal class GlassOutline(val shape: Shape) : Shape {
    private var lastSize = Size.Unspecified
    private var lastDirection: LayoutDirection? = null
    private var lastDensity = Float.NaN
    private var outline: Outline? = null

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val cached = outline
        if (cached != null && lastSize == size && lastDirection == layoutDirection && lastDensity == density.density)
            return cached
        return shape.createOutline(size, layoutDirection, density).also {
            lastSize = size
            lastDirection = layoutDirection
            lastDensity = density.density
            outline = it
        }
    }
}

// Pass this same shape to the panel, its background and its rim. Preserve the identity
// of COUI's button capsule, which already has a cache in the floating renderer.
@Composable
internal fun rememberGlassShape(shape: Shape): Shape =
    if (shape is CouiShape) remember(shape) { GlassOutline(shape) } else shape

@Composable
internal fun Modifier.cachedGlassPanel(
    backdrop: CouiBackdrop,
    renderer: CouiFloatingRenderer,
    shape: Shape,
    material: CouiFloatingMaterial,
    shadow: CouiFloatingShadow,
    contourGlowEnabled: Boolean,
): Modifier {
    val clip = rememberGlassShape(shape)
    val panel = (clip as? GlassOutline)?.shape as? CouiShape
    val rounded = clip as? ChatPanelShape
    val radius = with(LocalDensity.current) { (panel?.radius ?: rounded?.radius)?.toPx() }
    val layer = rememberGraphicsLayer()
    var size by remember { mutableStateOf(IntSize.Zero) }
    val surface by remember(panel, rounded, radius) {
        derivedStateOf {
            CouiFloatingSurface(
                bounds = Rect(Offset.Zero, size.toSize()),
                cornerWeight = panel?.cornerWeight ?: if (rounded != null) 2f else 1f,
                cornerRadius = radius,
            )
        }
    }
    return onSizeChanged { size = it }
        .couiFloatingSurface(
            backdrop, renderer, material, shadow, clip, layer, contourGlowEnabled, foregroundComposition = true,
        ) { surface }
        .drawWithContent { layer.record { this@drawWithContent.drawContent() } }
}
