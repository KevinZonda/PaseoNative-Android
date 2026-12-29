package com.kevinzonda.paseo.design

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.itos.coui.button.Button
import com.itos.coui.button.CouiButtonColors
import com.itos.coui.button.CouiButtonDefaults
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.effect.*
import com.itos.coui.sheet.CouiSheetButton
import com.itos.coui.sheet.CouiSheetDefaults
import com.itos.coui.theme.LocalCouiContentColor
import com.itos.coui.theme.LocalCouiTextStyle

// COUI 17 owns its springs internally. Keep its color, shape, type and size tokens
// when movement is disabled, with an immediate pressed state instead of a scale.
@Composable
internal fun PaseoButton(
    onClick: () -> Unit,
    style: CouiButtonStyle,
    colors: CouiButtonColors,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = CouiButtonDefaults.contentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val motion = LocalMotion.current
    if (motion && style != CouiButtonStyle.Primary) {
        Button(modifier = modifier, onClick = onClick, enabled = enabled, style = style,
            colors = colors, contentPadding = contentPadding, content = content)
        return
    }
    val source = remember { MutableInteractionSource() }
    val color = if (enabled) colors.content else colors.disabledContent
    // At tablet widths the COUI capsule's generic path can fail hit testing even
    // at its centre. Keep input outside the clipped drawing layer in both modes.
    val button = modifier.defaultMinSize(minWidth = CouiButtonDefaults.minHeight, minHeight = CouiButtonDefaults.minHeight)
        .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
        .cancelClickOnDrag()
        .floatingMotion(motion && enabled)
    val surface = if (enabled) colors.surface else colors.disabledSurface
    val visual = if (motion) {
        val dark = LocalDark.current
        val (lightInput, light) = rememberCouiSpotlight(
            interactive = enabled, preset = SpotlightPreset.OpaqueMedium1, dark = dark, cancelOnConsumedMove = true,
        )
        button.then(lightInput).clip(CouiButtonDefaults.shape).background(surface)
            .drawWithContent {
                drawContent()
                light?.invoke(this)
            }
            .primaryContour(dark, enabled)
            .couiButtonFeedback(dark, source, enabled)
    } else {
        val held by source.collectIsPressedAsState()
        button.clip(CouiButtonDefaults.shape).background(surface)
            .drawWithContent {
                drawContent()
                if (enabled && held) drawRect(color.copy(alpha = .12f))
            }
    }
    CompositionLocalProvider(
        LocalCouiContentColor provides color,
        LocalCouiTextStyle provides if (motion) CouiButtonDefaults.textStyle() else LocalCouiTextStyle.current,
    ) {
        Row(
            visual.padding(contentPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            content = content,
        )
    }
}

@Composable
private fun Modifier.primaryContour(dark: Boolean, enabled: Boolean): Modifier {
    if (!LocalCouiContourGlowEnabled.current) return this
    val contour = remember { CouiContour(style = CouiContourStyle.Button) }
    return drawWithCache {
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.shader = contour.shader(
            size, density, size.minDimension / 2f, if (size.width == size.height) 2f else 1f,
            Color.Transparent, innerGlowAlpha = if (enabled) .1f else if (dark) .06f else .04f,
            lineAlpha = if (!dark) .3f else if (enabled) .25f else .05f, effectAlpha = 1f,
        )
        onDrawBehind { drawIntoCanvas { it.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint) } }
    }
}

@Composable
private fun StillSheetButton(button: CouiSheetButton?) {
    if (button == null) return
    LinkButton(button.onClick, button.modifier, button.enabled) {
        button.icon?.invoke() ?: button.label?.let { Text(it) }
    }
    button.popupContent?.invoke()
}

// Reuse the same body and back handling as the animated sheet. The handle still
// accepts a deliberate swipe to dismiss; no drag, entry or exit spring runs.
@Composable
internal fun StillSheet(
    modifier: Modifier,
    leading: CouiSheetButton,
    title: @Composable () -> Unit,
    trailing: CouiSheetButton?,
    scrollable: Boolean,
    draggable: Boolean,
    dismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            window?.setWindowAnimations(0)
            onDispose {}
        }
        val requestDismiss by rememberUpdatedState(dismiss)
        val radius = CouiSheetDefaults.cornerRadius
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { requestDismiss() } })
            Column(
                modifier.safeDrawingPadding().imePadding().widthIn(max = CouiSheetDefaults.maxWidth)
                    .fillMaxWidth().padding(top = CouiSheetDefaults.topSpacing)
                    .clip(RoundedCornerShape(topStart = radius, topEnd = radius))
                    .background(palette.background)
                    // Keep taps in empty parts of the sheet off the scrim.
                    .pointerInput(Unit) { detectTapGestures() },
            ) {
                if (draggable) Box(
                    Modifier.fillMaxWidth().height(CouiSheetDefaults.handleHeight)
                        .pointerInput(Unit) {
                            var offset = 0f
                            detectVerticalDragGestures(
                                onDragStart = { offset = 0f },
                                onDragEnd = { if (offset >= 32.dp.toPx()) requestDismiss() },
                            ) { _, dy -> offset += dy }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Spacer(Modifier.size(36.dp, 4.dp).background(muted.copy(.5f), RoundedCornerShape(2.dp)))
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = CouiSheetDefaults.toolbarHeight)
                        .padding(horizontal = CouiSheetDefaults.toolbarHorizontalPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StillSheetButton(leading)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { title() }
                    StillSheetButton(trailing)
                }
                Column(
                    if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier,
                    content = content,
                )
            }
        }
    }
}
