package com.kevinzonda.paseo.design

import android.animation.ValueAnimator
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import com.itos.coui.theme.CouiColorScheme

@Immutable
data class PaseoPalette(
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val background: Color,
    val surface: Color,
    val onSurface: Color,
    val surfaceVariant: Color,
    val onSurfaceVariant: Color,
    val outline: Color,
    val outlineVariant: Color,
    val error: Color,
    val onError: Color,
    val sweepBase: Color = onSurfaceVariant,
    val sweepPeak: Color = Color.White,
) {
    val scheme =
        CouiColorScheme(
            accent = primary,
            onAccent = onPrimary,
            surface = surface,
            container = surfaceVariant,
            onSurface = onSurface,
            onSurfaceVariant = onSurfaceVariant,
            outlineVariant = outlineVariant,
            background = background,
            card = surface,
            menuSurface = surface,
            barMaterialBase = surface,
        )
}

val LocalPaseoPalette = staticCompositionLocalOf { paseoColors(false, 0) }

internal val LocalGlassLevel = compositionLocalOf { 0 }
val LocalDark = compositionLocalOf { false }
val LocalMotion = compositionLocalOf { true }
val palette
    @Composable get() = LocalPaseoPalette.current
val ink
    @Composable get() = palette.onSurface
val muted
    @Composable get() = palette.onSurfaceVariant
val accent
    @Composable get() = palette.primary
val green
    @Composable get() = if (LocalDark.current) Color(0xff63d6a8) else Color(0xff158460)

/** Settings persist 0 warm, 1 cool, 2 OLED. System day/night is resolved by the activity. */
fun paseoColors(dark: Boolean, tone: Int): PaseoPalette =
    when {
        !dark -> daylight
        tone == 1 -> slate
        tone == 2 -> oled
        else -> graphite
    }

private val daylight by lazy {
    val primary = Color(0xff2358d6)
    val text = Color(0xff191b21)
    PaseoPalette(
        primary = primary,
        onPrimary = Color.White,
        primaryContainer = Color(0xffe4edff),
        background = Color(0xfff5f6fa),
        surface = Color.White,
        onSurface = text,
        surfaceVariant = Color(0xffeef0f5),
        onSurfaceVariant = Color(0xff646977),
        sweepPeak = Color(0xffb0b5c0),
        outline = Color(0xff777c89),
        outlineVariant = Color(0xffdfe2ea),
        error = Color(0xffb53236),
        onError = Color.White,
    )
}

private val graphite by lazy {
    nightPalette(
        canvas = 0xff1a1918,
        panel = 0xff22211f,
        field = 0xff302e2c,
        bubble = 0xff45413e,
        text = 0xfff7f5f2,
        detail = 0xffb7b3af,
        line = 0xff47433f,
        action = 0xffffa783,
        actionText = 0xff441c09,
    )
}

private val slate by lazy {
    nightPalette(
        canvas = 0xff101216,
        panel = 0xff1a1d23,
        field = 0xff282b32,
        bubble = 0xff253658,
        text = 0xfff3f5fb,
        detail = 0xffacb2c0,
        line = 0xff3c414c,
        action = 0xffa4beff,
        actionText = 0xff0b245d,
    )
}

private val oled by lazy {
    nightPalette(
        canvas = 0xff000000,
        panel = 0xff101012,
        field = 0xff1c1d21,
        bubble = 0xff2b2f39,
        text = 0xfff4f4f6,
        detail = 0xffaeb1ba,
        sweepBase = 0xff92969f,
        line = 0xff36373c,
        action = 0xffb1c9ff,
        actionText = 0xff102453,
    )
}

private fun nightPalette(
    canvas: Long,
    panel: Long,
    field: Long,
    bubble: Long,
    text: Long,
    detail: Long,
    line: Long,
    action: Long,
    actionText: Long,
    sweepBase: Long = 0xff999da6,
) =
    PaseoPalette(
        primary = Color(action),
        onPrimary = Color(actionText),
        primaryContainer = Color(bubble),
        background = Color(canvas),
        surface = Color(panel),
        onSurface = Color(text),
        surfaceVariant = Color(field),
        onSurfaceVariant = Color(detail),
        sweepBase = Color(sweepBase),
        outline = Color(detail),
        outlineVariant = Color(line),
        error = Color(0xffff9a97),
        onError = Color(0xff561310),
    )

/** React immediately when Android's "Remove animations" toggle changes. */
@Composable
fun motionAllowed(enabled: Boolean): Boolean {
    if (!enabled) return false
    var available by remember { mutableStateOf(ValueAnimator.areAnimatorsEnabled()) }
    DisposableEffect(Unit) {
        val listener = ValueAnimator.DurationScaleChangeListener { scale -> available = scale > 0f }
        ValueAnimator.registerDurationScaleChangeListener(listener)
        onDispose { ValueAnimator.unregisterDurationScaleChangeListener(listener) }
    }
    return available
}
