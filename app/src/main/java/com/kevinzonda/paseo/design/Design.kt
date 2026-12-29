package com.kevinzonda.paseo.design

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.itos.coui.checkbox.Checkbox
import com.itos.coui.checkbox.CouiCheckboxDefaults
import com.itos.coui.motion.couiPressMotion
import com.itos.coui.motion.rememberCouiPressMotion
import com.itos.coui.radiobutton.CouiRadioButtonDefaults
import com.itos.coui.radiobutton.RadioButton
import com.itos.coui.shape.CouiShape
import com.itos.coui.text.CouiTextKind
import com.itos.coui.theme.CouiTheme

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
    enabled: Boolean = true,
): Modifier {
    if (!enabled) return then(gesture)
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
    val interaction = Modifier.tactileFeedback(source, gesture, enabled = enabled)
    // Keep the label on the hit target so accessibility tracks one node as the row moves.
    Box(
        modifier.size(44.dp).semantics { contentDescription = label }.then(interaction),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = if (enabled) tint else muted.copy(alpha = .55f))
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
    GroupTitle(title, modifier.padding(start = 6.dp, top = 19.dp, bottom = 9.dp))
}

// Match the content inside a panel. A column that already supplies the inset passes zero.
@Composable
internal fun PanelSection(title: String, modifier: Modifier = Modifier, inset: Dp = 16.dp) {
    GroupTitle(title, modifier.padding(start = inset, end = inset, top = 12.dp, bottom = 4.dp))
}

@Composable
internal fun PanelHint(text: String) {
    Hint(text, Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp))
}

@Composable
internal fun GroupTitle(title: String, modifier: Modifier) {
    com.itos.coui.text.Text(
        modifier = modifier,
        text = title,
        kind = CouiTextKind.GroupTitle,
        color = muted,
    )
}

@Composable
internal fun Modifier.panelSurface(): Modifier = clip(CouiShape(22.dp)).background(palette.surface)

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .panelSurface()
            .padding(vertical = 4.dp),
        content = content,
    )
}

internal val LineInset = 17.dp

@Composable
fun Line(
    icon: ImageVector,
    label: String,
    subtitle: String = "",
    color: Color = ink,
    end: (@Composable () -> Unit)? = null,
    unlimitedSubtitle: Boolean = false,
    modifier: Modifier = Modifier,
    dangerous: Boolean = false,
    click: (() -> Unit)? = null,
) {
    val interaction = if (click == null) Modifier else {
        val source = remember { MutableInteractionSource() }
        Modifier.tactileFeedback(
            source, Modifier.clickable(source, indication = null, onClick = click), light = true,
        )
    }
    val tint = if (dangerous) palette.error else color
    LineContent(icon, label, subtitle, tint, unlimitedSubtitle, modifier.then(interaction)) {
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
    val interaction = Modifier.tactileFeedback(source, gesture, light = true, enabled = enabled)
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
            .padding(horizontal = LineInset, vertical = 12.dp),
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
        if (dangerous) {
            Icon(I.ErrorOutline, null, Modifier.size(18.dp), tint = tint)
            if (multiple) Checkbox(
                checked = selected,
                colors = CouiCheckboxDefaults.colors(tint, CouiTheme.isDark).copy(checkmark = palette.onError),
            ) else RadioButton(
                selected = selected,
                colors = CouiRadioButtonDefaults.colors(tint, CouiTheme.isDark)
                    .copy(center = palette.onError, animatedCenter = palette.onError),
            )
        } else if (multiple) Checkbox(checked = selected)
        else RadioButton(selected = selected)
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
