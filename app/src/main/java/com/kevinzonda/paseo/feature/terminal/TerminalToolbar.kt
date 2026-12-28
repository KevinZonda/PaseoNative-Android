package com.kevinzonda.paseo.feature.terminal

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.keepPanelStill

internal enum class TerminalControl {
    Off, Next, Locked;

    fun tap() = if (this == Off) Next else Off

    fun afterKey() = if (this == Next) Off else this

    fun encode(text: String): String {
        // Leave xterm escape sequences, pasted commands and non-ASCII input intact.
        if (this == Off || text.length != 1) return text
        return when (val c = text[0]) {
            in 'a'..'z', in '@'..'_' -> (c.code and 31).toChar().toString()
            ' ' -> "\u0000"
            '?' -> "\u007f"
            else -> text
        }
    }
}

@Composable
internal fun TerminalToolbar(
    commandMode: Boolean,
    toggleCommand: () -> Unit,
    control: TerminalControl,
    setControl: (TerminalControl) -> Unit,
    canSubmit: Boolean = true,
    hasDraft: Boolean = false,
    send: (String) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(5.dp)) {
        // Compact phones get a dedicated navigation row. Reset its scroll when the pane
        // changes width so a previously narrow split cannot leave a half-visible arrow.
        val stacked = !commandMode && maxWidth >= 300.dp && maxWidth < 620.dp
        val pinModes = maxWidth >= (if (commandMode) 210.dp else 244.dp)
        val scroll = key(maxWidth, commandMode) { Modifier.keepPanelStill().horizontalScroll(rememberScrollState()) }
        val actions: @Composable () -> Unit = {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                KeyGroup {
                    Key("^C", ui("中断"), palette.error) { send("\u0003") }
                }
                KeyGroup {
                    Key(
                        "↵", if (commandMode) ui("发送命令") else ui("回车"),
                        enabled = !commandMode || canSubmit,
                    ) { send("\r") }
                }
            }
        }
        val modes: @Composable () -> Unit = {
            KeyGroup {
                ModeKey(I.EditNote, ui("命令"), commandMode, hasDraft && !commandMode, toggleCommand)
                ModeKey(I.Terminal, ui("终端"), !commandMode, false, toggleCommand)
                if (commandMode) return@KeyGroup
                val locked = control == TerminalControl.Locked
                val active = control != TerminalControl.Off
                val color = if (locked) palette.onPrimary else if (active) accent else ink
                Row(
                    Modifier.sizeIn(minWidth = 62.dp, minHeight = 48.dp)
                        .semantics {
                            selected = active
                            if (active) stateDescription = if (locked) ui("已锁定") else ui("仅下次按键")
                        }
                        .combinedClickable(
                            role = Role.Button,
                            onClick = { setControl(control.tap()) },
                            onLongClickLabel = ui("长按锁定"),
                            onLongClick = { setControl(TerminalControl.Locked) },
                        )
                        .background(
                            when (control) {
                                TerminalControl.Off -> Color.Transparent
                                TerminalControl.Next -> palette.primaryContainer
                                TerminalControl.Locked -> accent
                            },
                            CouiShape(12.dp),
                        )
                        .padding(horizontal = 3.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (locked) Icon(I.Lock, null, Modifier.size(12.dp), tint = color)
                    Text("Ctrl", color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
        val navigation: @Composable () -> Unit = {
            KeyGroup {
                Key("←", ui("向左")) { send("\u001b[D") }
                Key("↑", ui("向上")) { send("\u001b[A") }
                Key("↓", ui("向下")) { send("\u001b[B") }
                Key("→", ui("向右")) { send("\u001b[C") }
            }
            KeyGroup {
                Key("Esc") { send("\u001b") }
                Key("Tab") { send("\t") }
            }
        }
        val spacing = Arrangement.spacedBy(5.dp)
        if (stacked) {
            Column(Modifier.align(Alignment.Center), spacing, Alignment.CenterHorizontally) {
                Row(scroll, spacing, Alignment.CenterVertically) {
                    navigation()
                }
                Row(horizontalArrangement = spacing, verticalAlignment = Alignment.CenterVertically) {
                    modes()
                    actions()
                }
            }
        } else {
            Row(Modifier.align(Alignment.Center), spacing, Alignment.CenterVertically) {
                if (pinModes) modes()
                Row(Modifier.weight(1f, fill = false).then(scroll), spacing, Alignment.CenterVertically) {
                    if (!pinModes) modes()
                    if (!commandMode) navigation()
                    actions()
                }
            }
        }
    }
}

@Composable
private fun ModeKey(icon: ImageVector, label: String, active: Boolean, draft: Boolean, toggle: () -> Unit) {
    Box(
        Modifier.size(48.dp)
            .semantics {
                selected = active
                role = Role.Tab
                contentDescription = label
                if (draft) stateDescription = ui("草稿")
            }
            .then(if (active) Modifier else Modifier.tactile(toggle))
            .background(if (active) accent else Color.Transparent, CouiShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(19.dp), tint = if (active) palette.onPrimary else ink)
        if (draft) Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(7.dp).background(accent, CouiShape(4.dp)))
    }
}

@Composable
private fun KeyGroup(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.clip(CouiShape(13.dp)).background(palette.surface),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun Key(
    label: String,
    description: String? = null,
    color: Color = ink,
    enabled: Boolean = true,
    click: () -> Unit,
) {
    Box(
        Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .semantics {
                role = Role.Button
                if (description != null) contentDescription = description
                if (!enabled) disabled()
            }
            .then(if (enabled) Modifier.tactile(click) else Modifier)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, color = if (enabled) color else muted.copy(alpha = .45f), fontFamily = FontFamily.Monospace,
            fontSize = if (label.length == 1) 18.sp else 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
