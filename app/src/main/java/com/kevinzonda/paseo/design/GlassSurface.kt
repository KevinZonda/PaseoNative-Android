package com.kevinzonda.paseo.design

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.itos.coui.button.CouiButtonDefaults
import com.itos.coui.effect.CouiFloatingRenderer
import com.itos.coui.effect.CouiGlassPanelDefaults
import com.itos.coui.shape.CouiShape

// These kit components have built-in glass and springs that cannot be disabled individually.
@Composable
internal fun useFloatingControls() =
    LocalMotion.current && canRenderGlass(LocalGlassLevel.current)

@Composable
internal fun canRenderGlass(level: Int) =
    level > 0 && !LocalInspectionMode.current && LocalView.current.isHardwareAccelerated

// A COUI backdrop records its whole subtree even without a reader. Only use this
// gate for sources whose consumers all switch to solid surfaces at the same level.
@Composable
internal fun Modifier.glassBackdrop(source: CouiBackdrop, level: Int): Modifier =
    if (canRenderGlass(level)) couiBackdrop(source) else this

// Collect only the backing surface. Sampling an ancestor that includes the control itself
// would feed a glass layer back into its own renderer when hosted inside a drawer.
@Composable
internal fun ControlSurface(
    modifier: Modifier,
    capture: Boolean = true,
    content: @Composable (CouiBackdrop) -> Unit,
) {
    val source = rememberCouiBackdrop()
    Box(modifier.fillMaxWidth()) {
        val backing = Modifier.matchParentSize()
        Box((if (capture) backing.couiBackdrop(source) else backing).background(palette.background))
        content(source)
    }
}

@Composable
fun Modifier.glass(backdrop: CouiBackdrop, radius: Dp, level: Int): Modifier =
    glassOrSolid(backdrop, radius, level)

// On the two wide chat panels, use the platform round-rect clip. Generic path
// clips can require a panel-sized mask on every frame of a scrolling backdrop.
internal data class ChatPanelShape(val radius: Dp) : Shape by RoundedCornerShape(radius)

@Composable
internal fun Modifier.chatGlass(backdrop: CouiBackdrop, radius: Dp, level: Int): Modifier =
    glassSurface(backdrop, remember(radius) { ChatPanelShape(radius) }, level)

// Keep caret and progress redraws inside the editor. A plain display list
// doesn't force a texture, and COUI still owns the clip and live backdrop.
@Composable
internal fun Modifier.composerGlass(backdrop: CouiBackdrop, radius: Dp, level: Int): Modifier =
    chatGlass(backdrop, radius, level).then(if (canRenderGlass(level)) Modifier.graphicsLayer() else Modifier)

@Composable
fun Modifier.glassOrSolid(backdrop: CouiBackdrop?, radius: Dp, level: Int): Modifier =
    glassSurface(backdrop, remember(radius) { CouiShape(radius, cornerWeight = 2.22f) }, level)

@Composable
internal fun Modifier.glassButton(backdrop: CouiBackdrop, level: Int): Modifier =
    glassSurface(backdrop, CouiButtonDefaults.shape, level)

@Composable
private fun Modifier.glassSurface(backdrop: CouiBackdrop?, shape: Shape, level: Int): Modifier {
    val dark = LocalDark.current
    val solid = palette.surface
    val canBlur = backdrop != null && canRenderGlass(level)
    // COUI's renderer owns per-node shader state. Never cache it globally.
    val renderer =
        remember(canBlur) {
            if (canBlur) runCatching { CouiFloatingRenderer.standalone() }.getOrNull() else null
        }
    val outlineShape = rememberGlassShape(shape)
    if (renderer == null || backdrop == null) {
        // Share the shadow's outline and graphics layer with the content clip.
        return shadow(5.dp, outlineShape, clip = true)
            .background(solid)
            .border(0.8.dp, palette.outlineVariant.copy(alpha = .8f), outlineShape)
    }

    val glow = level >= 2
    val density = LocalDensity.current.density
    val base = CouiGlassPanelDefaults.material(dark, themeTint = solid)
    val material = remember(base, dark, density, glow) {
        base
            .copy(
                blurRadius = ((if (glow) 18f else 25f) * density).coerceIn(16f, 100f),
                firstColor = if (dark) Color(0x92393939) else Color(0xb2d9dce2),
                secondColor = if (dark) Color(0xa20f0f0f) else Color(0x247a7c81),
                edgeWidthDp = if (glow) 2.5f else 1.5f,
                edgeAlpha = if (dark) .59f else .22f,
                innerGlowAlpha = if (glow) .12f else .05f,
            )
    }
    val button = shape === CouiButtonDefaults.shape
    val shadow = remember(dark, density, glow, button) {
        CouiGlassPanelDefaults.shadow(dark, density, glow)
            .copy(
                elevation = density * when {
                    button -> 10f
                    glow -> 14f
                    else -> 21f
                },
                color = if (dark) Color(0x66000000) else Color(0x2516223a),
                lightY = -200f * density,
                lightZ = 1100f * density,
                lightRadius = 620f * density,
            )
    }
    val veil = if (glow) .29f else .54f
    val outline = palette.outline
    val rim = remember(dark, outline) {
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = if (dark) .20f else .86f),
            .42f to outline.copy(alpha = .10f),
            .79f to outline.copy(alpha = .05f),
            1f to Color.White.copy(alpha = if (dark) .15f else .61f),
        )
    }
    return cachedGlassPanel(backdrop, renderer, outlineShape, material, shadow, glow)
        .background(solid.copy(alpha = veil), outlineShape)
        .border(.75.dp, rim, outlineShape)
}
