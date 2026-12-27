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
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.itos.coui.button.Button
import com.itos.coui.button.CouiButtonDefaults
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.progressbar.ProgressBar
import com.itos.coui.shape.CouiShape
import com.itos.coui.sheet.BottomSheet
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
    Button(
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

@Composable
internal fun PaseoSheet(
    close: () -> Unit,
    title: String? = null,
    scrollable: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val visible = remember { mutableStateOf(true) }
    val dismiss by rememberUpdatedState(close)
    BottomSheet(
        visible = visible,
        showDragHandle = true,
        nestedScrollEnabled = true,
        scrollableContent = scrollable,
        dismissDescription = ui("关闭面板"),
        titleContent =
            title?.let { heading ->
                @Composable {
                    com.itos.coui.text.Text(text = heading, kind = CouiTextKind.SheetTitle)
                }
            },
    ) {
        // Keep the dialog mounted until COUI finishes the drag/back exit transition.
        DisposableEffect(Unit) { onDispose { if (!visible.value) dismiss() } }
        content()
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
internal fun Notice(m: PaseoModel, modifier: Modifier) {
    val message = m.error
    val manager = LocalAccessibilityManager.current
    val motion = LocalMotion.current
    LaunchedEffect(message, manager) {
        if (message.isBlank()) return@LaunchedEffect
        delay(
            manager?.calculateRecommendedTimeoutMillis(
                5000L,
                containsText = true,
                containsControls = true,
            ) ?: 5000L
        )
        if (m.error == message) m.error = ""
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
        if (value.isNotBlank()) {
            Row(
                Modifier.widthIn(max = 520.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .shadow(6.dp, CouiShape(22.dp))
                    .background(ink)
                    .padding(start = 16.dp, end = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    value,
                    Modifier.weight(1f, fill = false)
                        .heightIn(max = 180.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 12.dp),
                    color = palette.surface,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                )
                Button(
                    onClick = { if (m.error == value) m.error = "" },
                    style = CouiButtonStyle.Transparent,
                    colors = CouiButtonDefaults.transparentColors().copy(content = palette.surface),
                ) {
                    com.itos.coui.text.Text(text = ui("关闭"), kind = CouiTextKind.Button)
                }
            }
        }
    }
}
