package com.kevinzonda.paseo.design

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.itos.coui.button.CouiButtonDefaults
import com.itos.coui.effect.CouiFloatingRenderer
import com.itos.coui.effect.CouiFloatingSurface
import com.itos.coui.effect.CouiGlassPanelDefaults
import com.itos.coui.effect.couiFloatingSurface
import com.itos.coui.effect.couiGlassPanel
import com.itos.coui.shape.CouiShape

// These kit components have built-in glass and springs that cannot be disabled individually.
@Composable
internal fun useFloatingControls() =
    LocalGlassLevel.current > 0 && LocalMotion.current &&
        !LocalInspectionMode.current && LocalView.current.isHardwareAccelerated

// Collect only the backing surface. Sampling an ancestor that includes the control itself
// would feed a glass layer back into its own renderer when hosted inside a drawer.
@Composable
internal fun ControlSurface(modifier: Modifier, content: @Composable (CouiBackdrop) -> Unit) {
    val source = rememberCouiBackdrop()
    Box(modifier.fillMaxWidth()) {
        Box(Modifier.matchParentSize().couiBackdrop(source).background(palette.background))
        content(source)
    }
}

@Composable
fun Modifier.glass(backdrop: CouiBackdrop, radius: Dp, level: Int): Modifier =
    glassOrSolid(backdrop, radius, level)

@Composable
fun Modifier.glassOrSolid(backdrop: CouiBackdrop?, radius: Dp, level: Int): Modifier =
    glassSurface(backdrop, CouiShape(radius, cornerWeight = 2.22f), level)

@Composable
internal fun Modifier.glassButton(backdrop: CouiBackdrop, level: Int): Modifier =
    glassSurface(backdrop, CouiButtonDefaults.shape, level)

@Composable
private fun Modifier.glassSurface(backdrop: CouiBackdrop?, shape: Shape, level: Int): Modifier {
    val dark = LocalDark.current
    val solid = palette.surface
    val accelerated = LocalView.current.isHardwareAccelerated
    val canBlur = level > 0 && backdrop != null && accelerated && !LocalInspectionMode.current
    // COUI's renderer owns per-node shader state. Never cache it globally.
    val renderer =
        remember(canBlur) {
            if (canBlur) runCatching { CouiFloatingRenderer.standalone() }.getOrNull() else null
        }
    if (renderer == null || backdrop == null)
        return shadow(5.dp, shape, clip = false)
            .background(solid, shape)
            .border(0.8.dp, palette.outlineVariant.copy(alpha = .8f), shape)
            .clip(shape)

    val glow = level >= 2
    val density = LocalDensity.current.density
    val material =
        CouiGlassPanelDefaults.material(dark, themeTint = solid)
            .copy(
                blurRadius = ((if (glow) 18f else 25f) * density).coerceIn(16f, 100f),
                firstColor = if (dark) Color(0x92393939) else Color(0xb2d9dce2),
                secondColor = if (dark) Color(0xa20f0f0f) else Color(0x247a7c81),
                edgeWidthDp = if (glow) 2.5f else 1.5f,
                edgeAlpha = if (dark) .59f else .22f,
                innerGlowAlpha = if (glow) .12f else .05f,
            )
    val shadow =
        CouiGlassPanelDefaults.shadow(dark, density, glow)
            .copy(
                elevation = density * when {
                    shape === CouiButtonDefaults.shape -> 10f
                    glow -> 14f
                    else -> 21f
                },
                color = if (dark) Color(0x66000000) else Color(0x2516223a),
                lightY = -200f * density,
                lightZ = 1100f * density,
                lightRadius = 620f * density,
            )
    val veil = if (glow) .29f else .54f
    val rim =
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = if (dark) .20f else .86f),
            .42f to palette.outline.copy(alpha = .10f),
            .79f to palette.outline.copy(alpha = .05f),
            1f to Color.White.copy(alpha = if (dark) .15f else .61f),
        )
    val surface = if (shape is CouiShape) {
        couiGlassPanel(
            backdrop = backdrop,
            renderer = renderer,
            dark = dark,
            shape = shape,
            material = material,
            shadow = shadow,
            contourGlowEnabled = glow,
        )
    } else {
        // The button capsule needs the same contour for its glass shader and its outline.
        val layer = rememberGraphicsLayer()
        var bounds by remember { mutableStateOf(IntSize.Zero) }
        onSizeChanged { bounds = it }
            .couiFloatingSurface(
                backdrop, renderer, material, shadow, shape, layer, glow, foregroundComposition = true,
            ) {
                CouiFloatingSurface(bounds = Rect(Offset.Zero, bounds.toSize()))
            }
            .drawWithContent { layer.record { this@drawWithContent.drawContent() } }
    }
    return surface
        .background(solid.copy(alpha = veil), shape)
        .border(.75.dp, rim, shape)
}
