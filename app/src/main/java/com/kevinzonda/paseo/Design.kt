package com.kevinzonda.paseo

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.motion.couiPressMotion
import com.itos.coui.motion.rememberCouiPressMotion
import com.itos.coui.button.CouiButtonDefaults
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.dialog.CouiDialogAction
import com.itos.coui.dialog.InputDialog
import com.itos.coui.effect.CouiFloatingRenderer
import com.itos.coui.effect.CouiFloatingSurface
import com.itos.coui.effect.couiFloatingSurface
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
val green
    @Composable get() = if (LocalDark.current) Color(0xff63d6a8) else Color(0xff158460)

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

@Composable
fun Modifier.tactile(click: () -> Unit): Modifier =
    tactile(remember { MutableInteractionSource() }, click)

@Composable
internal fun Modifier.tactile(source: MutableInteractionSource, click: () -> Unit): Modifier =
    tactileFeedback(source, Modifier.clickable(interactionSource = source, indication = null, onClick = click))

@Composable
internal fun Modifier.tactile(click: () -> Unit, longClickLabel: String, longClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    return tactileFeedback(source, Modifier.combinedClickable(
        interactionSource = source, indication = null, onClick = click,
        onLongClick = longClick, onLongClickLabel = longClickLabel,
    ))
}

@Composable
private fun Modifier.tactileFeedback(
    source: MutableInteractionSource,
    gesture: Modifier,
    light: Boolean = false,
): Modifier {
    val held by source.collectIsPressedAsState()
    val motion = LocalMotion.current
    val press = rememberCouiPressMotion()
    // Keep the hit target stable and cancel the press when a scroll consumes the gesture.
    return couiPressMotion(press, enabled = motion, cancelOnConsumedMove = true)
        .then(gesture)
        .graphicsLayer {
            scaleX = when {
                !motion -> 1f
                light -> 1f + (press.scale.value - 1f) * .35f
                else -> press.scale.value
            }
            scaleY = scaleX
            alpha = if (!held) 1f else if (light) .90f else .84f
        }
}

@Composable
fun Action(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    tint: Color = ink,
    click: () -> Unit,
) = Action(icon, label, modifier, tint, enabled = true, click = click)

@Composable
fun Action(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    tint: Color = ink,
    enabled: Boolean,
    click: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val gesture = Modifier.clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = click)
    val interaction = if (enabled) Modifier.tactileFeedback(source, gesture) else gesture
    Box(modifier.size(44.dp).then(interaction), contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(22.dp), tint = if (enabled) tint else muted.copy(alpha = .55f))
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
fun Hint(text: String, modifier: Modifier = Modifier, textAlign: TextAlign = TextAlign.Unspecified) {
    Text(text, modifier, fontSize = 13.sp, lineHeight = 19.sp, color = muted, textAlign = textAlign)
}

@Composable
fun Section(title: String, modifier: Modifier = Modifier) {
    com.itos.coui.text.Text(
        modifier = modifier.padding(start = 6.dp, top = 19.dp, bottom = 9.dp),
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
    unlimitedSubtitle: Boolean = false,
    modifier: Modifier = Modifier,
    click: (() -> Unit)? = null,
) {
    val interaction = if (click == null) Modifier else {
        val source = remember { MutableInteractionSource() }
        Modifier.tactileFeedback(
            source, Modifier.clickable(source, indication = null, onClick = click), light = true,
        )
    }
    LineContent(icon, label, subtitle, color, unlimitedSubtitle, modifier.then(interaction)) {
        if (end != null) end()
        else if (click != null) Icon(I.ChevronRight, null, Modifier.size(18.dp), tint = muted)
    }
}

@Composable
internal fun SwitchLine(
    icon: ImageVector,
    label: String,
    checked: Boolean,
    subtitle: String = "",
    enabled: Boolean = true,
    unlimitedSubtitle: Boolean = false,
    change: (Boolean) -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val gesture = Modifier.toggleable(
        value = checked, interactionSource = source, indication = null, enabled = enabled,
        role = Role.Switch, onValueChange = change,
    ).cancelClickOnDrag()
    val interaction = if (enabled) Modifier.tactileFeedback(source, gesture, light = true) else gesture
    LineContent(icon, label, subtitle, if (enabled) ink else muted, unlimitedSubtitle, interaction) {
        // One row owns taps and accessibility. COUI handles thumb tracking and drag direction.
        com.itos.coui.switch.Switch(
            modifier = Modifier.clearAndSetSemantics {},
            checked = checked, enabled = enabled, onCheckedChange = null,
            onDragCheckedChange = change,
        )
    }
}

@Composable
private fun LineContent(
    icon: ImageVector,
    label: String,
    subtitle: String,
    color: Color,
    unlimitedSubtitle: Boolean,
    interaction: Modifier,
    end: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .then(interaction)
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
                    maxLines = if (unlimitedSubtitle) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                )
        }
        end()
    }
}

@Composable
internal fun ChoiceGroup(multiple: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Column(if (multiple) Modifier else Modifier.selectableGroup(), content = content)
}

@Composable
internal fun ChoiceRow(
    label: String,
    selected: Boolean,
    subtitle: String = "",
    multiple: Boolean = false,
    dangerous: Boolean = false,
    icon: ImageVector? = null,
    select: () -> Unit,
) {
    val interaction =
        if (multiple) Modifier.toggleable(selected, role = Role.Checkbox) { select() }
        else Modifier.selectable(selected, role = Role.RadioButton, onClick = select)
    val tint = if (dangerous) palette.error else accent
    Row(
        Modifier.fillMaxWidth()
            .background(if (selected) tint.copy(alpha = .08f) else Color.Transparent)
            .then(interaction)
            .heightIn(min = 54.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = if (selected || dangerous) tint else muted)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                label,
                color = if (selected || dangerous) tint else ink,
                fontSize = 16.sp,
                lineHeight = 22.sp,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            )
            if (subtitle.isNotBlank()) Hint(subtitle)
        }
        if (dangerous) Icon(I.ErrorOutline, null, Modifier.size(18.dp), tint = tint)
        if (multiple) com.itos.coui.checkbox.Checkbox(checked = selected)
        else com.itos.coui.radiobutton.RadioButton(selected = selected)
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
fun Screen(
    m: PaseoModel,
    title: String,
    buttons: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        ControlSurface(Modifier) { backdrop ->
            com.itos.coui.topappbar.TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { Action(I.ArrowBack, ui("返回"), click = { m.back() }) },
                actions = buttons,
                windowInsets = WindowInsets(0, 0, 0, 0),
                backdrop = backdrop,
            )
        }
        content()
    }
}

internal val FormMaxWidth = 760.dp

@Composable
fun Form(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize()
            .wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = FormMaxWidth)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 30.dp),
        content = content,
    )
}

@Composable
fun Empty(icon: ImageVector, title: String, detail: String = "") {
    EmptyContent(title, detail, Modifier.padding(vertical = 42.dp)) {
        Icon(icon, null, Modifier.size(40.dp), tint = muted)
    }
}

@Composable
internal fun EmptyContent(
    title: String, detail: String = "", modifier: Modifier = Modifier, icon: @Composable () -> Unit,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        icon()
        Text(title, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 14.dp),
            textAlign = TextAlign.Center)
        if (detail.isNotBlank()) Hint(detail, Modifier.padding(top = 6.dp), textAlign = TextAlign.Center)
    }
}

@Composable
fun Confirm(
    title: String,
    detail: String,
    close: () -> Unit,
    ok: String = ui("确认"),
    submit: () -> Unit,
) = Confirm(title, detail, close, ok, dangerous = false, submit = submit)

@Composable
fun Confirm(
    title: String,
    detail: String,
    close: () -> Unit,
    ok: String = ui("确认"),
    dangerous: Boolean,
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
                colors =
                    if (dangerous) actionColors().copy(surface = palette.error, content = palette.onError)
                    else actionColors(),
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
fun Sheet(
    title: String,
    close: () -> Unit,
    dismissEnabled: Boolean = true,
    body: @Composable ColumnScope.() -> Unit,
) {
    PaseoSheet(close, title = title, scrollable = true, dismissEnabled = dismissEnabled, content = body)
}

@Composable
fun Request(
    m: PaseoModel,
    vararg keys: Any?,
    hold: Boolean = false,
    resultSpacing: Dp = 0.dp,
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
        else -> LoadedResult(resultSpacing) { body(value!!) }
    }
}
