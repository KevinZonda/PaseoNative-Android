package com.kevinzonda.paseo

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.button.Button
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.dialog.CouiDialogAction
import com.itos.coui.dialog.InputDialog
import com.itos.coui.effect.CouiFloatingRenderer
import com.itos.coui.effect.CouiGlassPanelDefaults
import com.itos.coui.effect.couiGlassPanel
import com.itos.coui.shape.CouiShape
import com.itos.coui.text.CouiTextKind
import com.itos.coui.textfield.CouiTextFieldDefaults
import com.itos.coui.textfield.TextField
import kotlinx.coroutines.*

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
val I = Icons.Outlined
val green
    @Composable get() = if (LocalDark.current) Color(0xff63d6a8) else Color(0xff158460)

@Composable
fun Modifier.glass(backdrop: CouiBackdrop, radius: Dp, level: Int): Modifier =
    glassOrSolid(backdrop, radius, level)

@Composable
fun Modifier.glassOrSolid(backdrop: CouiBackdrop?, radius: Dp, level: Int): Modifier {
    val shape = CouiShape(radius, cornerWeight = 2.22f)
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
                elevation = density * (if (glow) 14f else 21f),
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
    return couiGlassPanel(
            backdrop = backdrop,
            renderer = renderer,
            dark = dark,
            shape = shape,
            material = material,
            shadow = shadow,
            contourGlowEnabled = glow,
        )
        .background(solid.copy(alpha = veil), shape)
        .border(.75.dp, rim, shape)
}

@Composable
fun Modifier.tactile(click: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val held by source.collectIsPressedAsState()
    val motion = LocalMotion.current
    val amount by
        animateFloatAsState(
            targetValue = if (held) 1f else 0f,
            animationSpec =
                when {
                    !motion -> snap()
                    held -> tween(78, easing = FastOutSlowInEasing)
                    else -> spring(dampingRatio = .67f, stiffness = 640f)
                },
            label = "Press depth",
        )
    // The hit area and its neighbours are independent of the visual transform.
    return clickable(interactionSource = source, indication = null, onClick = click).graphicsLayer {
        scaleX = if (motion) 1f - .062f * amount else 1f
        scaleY = scaleX
        alpha = 1f - .18f * amount.coerceIn(0f, 1f)
    }
}

@Composable
fun Action(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    tint: Color = ink,
    click: () -> Unit,
) {
    Box(modifier.size(44.dp).tactile(click), contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(22.dp), tint = tint)
    }
}

@Composable
fun Tag(text: String, color: Color = accent) {
    Text(
        text,
        Modifier.background(color.copy(alpha = .1f), CircleShape)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        fontWeight = FontWeight.Medium,
        color = color,
        fontSize = 12.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, fontSize = 13.sp, lineHeight = 19.sp, color = muted)
}

@Composable
fun Section(title: String) {
    com.itos.coui.text.Text(
        modifier = Modifier.padding(start = 6.dp, top = 19.dp, bottom = 9.dp),
        text = title,
        kind = CouiTextKind.GroupTitle,
        color = muted,
    )
}

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(CouiShape(22.dp))
            .background(palette.surface)
            .padding(vertical = 4.dp),
        content = content,
    )
}

@Composable
fun Line(
    icon: ImageVector,
    label: String,
    subtitle: String = "",
    color: Color = ink,
    end: (@Composable () -> Unit)? = null,
    click: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (click != null) Modifier.clickable(onClick = click) else Modifier)
            .heightIn(min = 54.dp)
            .padding(horizontal = 17.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(21.dp), tint = if (color == ink) muted else color)
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(
                label,
                fontSize = 16.sp,
                color = color,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank())
                Text(
                    subtitle,
                    color = muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
        }
        if (end != null) end()
        else if (click != null) Icon(I.ChevronRight, null, Modifier.size(18.dp), tint = muted)
    }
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
    Button(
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
fun Screen(
    m: PaseoModel,
    title: String,
    buttons: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(60.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Action(I.ArrowBack, ui("返回"), click = { m.back() })
            Text(
                title,
                Modifier.weight(1f).padding(horizontal = 5.dp),
                fontSize = 21.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            buttons()
        }
        content()
    }
}

@Composable
fun Form(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 30.dp),
        content = content,
    )
}

@Composable
fun Empty(icon: ImageVector, title: String, detail: String = "") {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 42.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(40.dp), tint = muted)
        Text(title, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 14.dp))
        if (detail.isNotBlank()) Hint(detail, Modifier.padding(top = 6.dp))
    }
}

@Composable
fun Confirm(
    title: String,
    detail: String,
    close: () -> Unit,
    ok: String = ui("确认"),
    submit: () -> Unit,
) {
    com.itos.coui.dialog.Dialog(
        onDismissRequest = close,
        title = title,
        message = detail,
        confirmAction =
            CouiDialogAction(
                ok,
                {
                    close()
                    submit()
                },
                style = CouiButtonStyle.Primary,
                colors = actionColors(),
            ),
        dismissAction = CouiDialogAction(ui("取消"), close),
    )
}

@Composable
fun Prompt(
    title: String,
    initial: String = "",
    placeholder: String = "",
    close: () -> Unit,
    submit: (String) -> Unit,
) {
    val state = rememberTextFieldState(initial)
    InputDialog(
        state = state,
        onDismissRequest = close,
        title = title,
        placeholder = placeholder,
        confirmAction =
            CouiDialogAction(
                ui("确定"),
                {
                    submit(state.text.toString().trim())
                    close()
                },
                enabled = state.text.isNotBlank(),
                style = CouiButtonStyle.Primary,
                colors = actionColors(),
            ),
        dismissAction = CouiDialogAction(ui("取消"), close),
    )
}

@Composable
fun Sheet(title: String, close: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    PaseoSheet(close, title = title, scrollable = true, content = body)
}

@Composable
fun Request(
    m: PaseoModel,
    vararg keys: Any?,
    hold: Boolean = false,
    load: suspend (Daemon) -> Json,
    body: @Composable (Json) -> Unit,
) {
    var value by remember(*keys, m.active?.uid) { mutableStateOf<Json?>(null) }
    var message by remember(*keys, m.daemon) { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(m.daemon, *keys, retry) {
        if (hold && value != null) return@LaunchedEffect
        val c = m.daemon ?: return@LaunchedEffect
        message = ""
        try {
            value = load(c)
        } catch (e: Exception) {
            if (e !is CancellationException) message = e.message ?: ui("加载失败")
        }
    }
    when {
        message.isNotBlank() -> Line(I.Refresh, ui("重试"), message) { retry++ }
        value == null && m.daemon == null -> Hint(m.status, Modifier.padding(18.dp))
        value == null ->
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                Spinner(Modifier.size(26.dp), strokeWidth = 2.dp)
            }
        else -> body(value!!)
    }
}
