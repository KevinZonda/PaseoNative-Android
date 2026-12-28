package com.kevinzonda.paseo.design

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.itos.coui.button.CouiButtonDefaults
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.progressbar.ProgressBar
import com.itos.coui.shape.CouiShape
import com.itos.coui.text.CouiTextKind
import com.itos.coui.textfield.CouiTextFieldDefaults
import com.itos.coui.textfield.TextField
import com.itos.coui.theme.CouiTheme
import com.itos.coui.theme.LocalCouiTextStyle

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
fun Field(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    secret: Boolean = false,
    multi: Boolean = false,
    update: (String) -> Unit,
) {
    TextField(
        value = value,
        onValueChange = update,
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { contentDescription = label }
                .clip(CouiShape(18.dp))
                .background(palette.surfaceVariant),
        maxLines = if (multi) 7 else 1,
        placeholder = label,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 13.dp),
        keyboardOptions =
            if (secret) KeyboardOptions(keyboardType = KeyboardType.Password)
            else KeyboardOptions.Default,
        visualTransformation =
            if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        colors =
            CouiTextFieldDefaults.colors().copy(text = ink, placeholder = muted, cursor = accent),
    )
}

@Composable
fun Cta(label: String, enabled: Boolean = true, modifier: Modifier = Modifier, click: () -> Unit) {
    PaseoButton(
        modifier = modifier.fillMaxWidth().heightIn(min = 52.dp),
        onClick = click,
        enabled = enabled,
        style = CouiButtonStyle.Primary,
        colors = actionColors(),
    ) {
        com.itos.coui.text.Text(text = label, kind = CouiTextKind.Button)
    }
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
internal fun busyPhase(): State<Float> {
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
