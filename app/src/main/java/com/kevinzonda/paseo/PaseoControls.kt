package com.kevinzonda.paseo

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.itos.coui.button.CouiButtonDefaults
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.progressbar.ProgressBar
import com.itos.coui.shape.CouiShape
import com.itos.coui.sheet.BottomSheet
import com.itos.coui.sheet.CouiSheetButton
import com.itos.coui.sheet.CouiSheetDefaults
import com.itos.coui.menu.rememberCouiWindowBackdrop
import androidx.compose.ui.platform.LocalView
import com.itos.coui.text.CouiTextKind
import com.itos.coui.theme.CouiTheme
import com.itos.coui.theme.LocalCouiTextStyle
import kotlinx.coroutines.delay

/** Free-form chat and code typography inherits COUI's current slot (e.g. button or sheet). */
@Composable
internal fun Text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = CouiTheme.contentColor,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    autoSize: androidx.compose.foundation.text.TextAutoSize? = null,
    textAlign: TextAlign = TextAlign.Unspecified,
) {
    val style =
        LocalCouiTextStyle.current.merge(
            TextStyle(
                color = color,
                fontSize = fontSize,
                fontWeight = fontWeight,
                fontFamily = fontFamily,
                lineHeight = lineHeight,
                letterSpacing = letterSpacing,
                textAlign = textAlign,
            )
        )
    BasicText(text, modifier, style, maxLines = maxLines, overflow = overflow, autoSize = autoSize)
}

@Composable
internal fun Text(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    fontFamily: FontFamily? = null,
    fontSize: TextUnit = TextUnit.Unspecified,
    lineHeight: TextUnit = TextUnit.Unspecified,
) {
    BasicText(
        text,
        modifier,
        LocalCouiTextStyle.current.merge(
            TextStyle(
                color = ink,
                fontFamily = fontFamily,
                fontSize = fontSize,
                lineHeight = lineHeight,
            )
        ),
    )
}

@Composable
internal fun Icon(
    imageVector: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = CouiTheme.contentColor,
) {
    com.itos.coui.icon.Icon(modifier, imageVector, contentDescription, tint)
}

@Composable
internal fun actionColors() =
    CouiButtonDefaults.primaryColors(accent)
        .copy(
            content = palette.onPrimary,
            disabledSurface = palette.surfaceVariant,
            disabledContent = muted,
        )

@Composable
internal fun LinkButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    PaseoButton(
        modifier = modifier,
        onClick = onClick,
        enabled = enabled,
        style = CouiButtonStyle.Transparent,
        colors = CouiButtonDefaults.transparentColors().copy(content = accent),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        content = content,
    )
}

@Composable
internal fun Toggle(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    com.itos.coui.switch.Switch(
        modifier = Modifier.semantics { contentDescription = label },
        checked = checked,
        onCheckedChange = onCheckedChange,
    )
}

@Composable
internal fun UsageBar(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    color: Color = accent,
    trackColor: Color = palette.surfaceVariant,
) {
    ProgressBar(
        modifier = modifier,
        progress = progress().coerceIn(0f, 1f),
        playing = false,
        thickness = 5.dp,
        color = color,
        trackColor = trackColor,
    )
}

@Composable
private fun busyPhase(): State<Float> {
    if (!LocalMotion.current) return remember { mutableFloatStateOf(0f) }
    return rememberInfiniteTransition(label = "Busy")
        .animateFloat(
            0f,
            1f,
            infiniteRepeatable(tween(950, easing = LinearEasing)),
            label = "Phase",
        )
}

@Composable
internal fun Spinner(
    modifier: Modifier = Modifier,
    strokeWidth: Dp = 3.dp,
    color: Color = accent,
) {
    val phase by busyPhase()
    Canvas(modifier.size(32.dp).progressSemantics()) {
        val w = strokeWidth.toPx()
        inset(w / 2) {
            drawArc(color.copy(alpha = .15f), 0f, 360f, false, style = Stroke(w))
            drawArc(
                color,
                phase * 360f - 90f,
                108f,
                false,
                style = Stroke(w, cap = StrokeCap.Round),
            )
        }
    }
}

@Composable
internal fun BusyLine(modifier: Modifier = Modifier) {
    val phase by busyPhase()
    val tint = accent
    Canvas(
        modifier
            .height(3.dp)
            .clip(CircleShape)
            .background(tint.copy(alpha = .13f))
            .progressSemantics()
    ) {
        val x = size.width * phase
        val segment = Size(size.width * .34f, size.height)
        drawRect(tint, Offset(x, 0f), segment)
        drawRect(tint, Offset(x - size.width, 0f), segment)
    }
}

internal fun sheetAction(icon: ImageVector, label: String, click: () -> Unit) =
    CouiSheetButton(onClick = click, icon = { Icon(icon, label, Modifier.size(22.dp), ink) })

internal fun workspaceRefreshAction(refreshing: Boolean, refresh: () -> Unit) =
    CouiSheetButton(
        enabled = !refreshing,
        onClick = refresh,
        icon = {
            val phase = if (refreshing) busyPhase() else null
            Icon(
                I.Refresh,
                if (refreshing) ui("正在同步…") else ui("刷新工作区"),
                Modifier.size(22.dp).graphicsLayer { rotationZ = (phase?.value ?: 0f) * 360f },
                if (refreshing) accent else ink,
            )
        },
    )

@Composable
internal fun PaseoSheet(
    close: () -> Unit,
    title: String,
    scrollable: Boolean = false,
    back: CouiSheetButton? = null,
    trailing: CouiSheetButton? = null,
    modifier: Modifier = Modifier,
    dismissEnabled: Boolean = true,
    stepBackOnDismiss: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val motion = LocalMotion.current
    val visible = remember { mutableStateOf(true) }
    val dismiss by rememberUpdatedState(close)
    // COUI keeps the dialog mounted during exit. Veto dismissal before its visible state changes.
    val canDismiss by rememberUpdatedState(dismissEnabled)
    // A nested confirmation can return to the editor without hiding the whole dialog.
    val stepBack = back?.takeIf { stepBackOnDismiss && it.enabled }
    val requestDismiss: () -> Unit = {
        if (canDismiss) {
            when {
                stepBack != null -> stepBack.onClick()
                !motion -> dismiss()
                else -> visible.value = false
            }
        }
    }
    val draggable = dismissEnabled && stepBack == null
    val closeLabel = ui("关闭")
    val closeButton = if (closeLabel.length <= 5 && title.length <= 12)
        CouiSheetButton(onClick = requestDismiss, label = closeLabel, enabled = dismissEnabled)
    else sheetAction(I.Close, closeLabel, requestDismiss).copy(enabled = dismissEnabled)
    val backMotion = remember { BackMotion() }
    val backButton = if (dismissEnabled) back else back?.copy(enabled = false)
    val nested = backButton?.enabled == true
    val leading = backButton ?: closeButton
    val end = if (back != null) closeButton else trailing
    val heading: @Composable () -> Unit = {
        com.itos.coui.text.Text(
            text = title, kind = CouiTextKind.SheetTitle, textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
    val body: @Composable ColumnScope.() -> Unit = {
        // This handler must live in the dialog window. COUI owns the rest of the exit.
        androidx.activity.compose.BackHandler(enabled = !dismissEnabled) {}
        backMotion.HandleBack(visible.value && dismissEnabled) {
            if (backButton?.enabled == true) {
                backMotion.reset()
                backButton.onClick()
            } else requestDismiss()
        }
        // Keep the dialog mounted until COUI finishes the drag/back exit transition.
        if (motion) DisposableEffect(Unit) { onDispose { if (!visible.value) dismiss() } }
        // Only the outer shell samples the window. Text and controls sit on an
        // opaque surface, including lazy lists that own their scrolling.
        CompositionLocalProvider(LocalSheetBack provides backMotion) {
            Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp)
                    .clip(CouiShape(22.dp)).background(palette.surface)
                    .sheetBodyHeight(backMotion, visible.value)
                    .graphicsLayer {
                        val p = if (nested) backMotion.progress else 0f
                        translationX = 24.dp.toPx() * p * backMotion.direction
                        alpha = 1f - .3f * p
                    }
                    .padding(vertical = 4.dp),
                content = content,
            )
        }
    }
    if (!motion) {
        StillSheet(modifier, leading, heading, end, scrollable, draggable, requestDismiss, body)
        return
    }
    val backdrop = rememberCouiWindowBackdrop()
    val glass = LocalGlassLevel.current > 0 && backdrop != null && LocalView.current.isHardwareAccelerated
    BottomSheet(
        modifier = modifier.graphicsLayer {
            translationY = if (nested) 0f else size.height * .32f * backMotion.progress
        },
        backdrop = backdrop,
        material = if (glass) CouiSheetDefaults.material(LocalDark.current) else null,
        colors = com.itos.coui.dialog.CouiDialogDefaults.themeColors(LocalDark.current)
            .copy(surface = palette.background),
        leadingButton = leading,
        trailingButton = end,
        visible = visible,
        onDismissRequest = requestDismiss,
        draggable = draggable,
        dismissOnClickOutside = dismissEnabled,
        showDragHandle = draggable,
        nestedScrollEnabled = draggable,
        scrollableContent = scrollable,
        dismissDescription = ui("关闭面板"),
        titleContent = heading,
        content = body,
    )
}

@Composable
internal fun Notice(m: PaseoModel, modifier: Modifier) {
    val message = m.notice
    val context = LocalContext.current
    val manager = LocalAccessibilityManager.current
    val motion = LocalMotion.current
    val undo = message.undoArchive
    var confirming by remember(undo) { mutableStateOf(false) }
    val stale = undo != null && !undo.available(m)
    if (confirming && undo != null && !stale) {
        Confirm(ui("撤销工作区归档？"), archiveUndoDetail(undo.client, undo.title), { confirming = false }) {
            undo.confirm(m)
        }
    }
    val pending = undo != null && undo.archivedAt.isBlank()
    LaunchedEffect(message, manager, confirming, stale, pending) {
        if (stale) {
            if (m.notice == message) m.error = ""
            return@LaunchedEffect
        }
        if (message.text.isBlank() || confirming || pending) return@LaunchedEffect
        val duration = if (undo != null) 8000L else 5000L
        delay(
            manager?.calculateRecommendedTimeoutMillis(
                duration,
                containsText = true,
                containsControls = true,
            ) ?: duration
        )
        if (m.notice == message) m.error = ""
    }
    AnimatedContent(
        targetState = message,
        modifier = modifier.padding(horizontal = 16.dp),
        transitionSpec = {
            val ms = if (motion) 170 else 0
            (fadeIn(tween(ms)) + slideInVertically(tween(ms)) { it / 4 }) togetherWith
                fadeOut(tween(ms / 2)) using
                null
        },
        label = "Notice",
    ) { value ->
        if (value.text.isNotBlank()) {
            Row(
                Modifier.widthIn(max = 520.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .shadow(6.dp, CouiShape(22.dp))
                    .background(ink)
                    .padding(start = 16.dp, end = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    value.text,
                    Modifier.weight(1f, fill = false)
                        .heightIn(max = 180.dp)
                        .then(if (value.file == null) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                        .padding(vertical = 12.dp),
                    color = palette.surface,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    maxLines = if (value.file == null) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                PaseoButton(
                    onClick = {
                        if (m.notice == value) {
                            if (value.undoArchive != null) confirming = true
                            else m.error = value.file?.open(context).orEmpty()
                        }
                    },
                    style = CouiButtonStyle.Transparent,
                    colors = CouiButtonDefaults.transparentColors().copy(content = palette.surface),
                ) {
                    val label = when {
                        value.undoArchive != null -> ui("撤销归档")
                        value.file != null -> ui("打开")
                        else -> ui("关闭")
                    }
                    com.itos.coui.text.Text(text = label, kind = CouiTextKind.Button)
                }
                if (value.file != null || value.undoArchive != null) {
                    Action(I.Close, ui("关闭"), tint = palette.surface) {
                        if (m.notice == value) m.error = ""
                    }
                }
            }
        }
    }
}
