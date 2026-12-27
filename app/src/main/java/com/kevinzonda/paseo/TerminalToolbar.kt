package com.kevinzonda.paseo

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.itos.coui.shape.CouiShape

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
    send: (String) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 5.dp)) {
        val keyWidth = ((maxWidth - 30.dp) / 10).coerceIn(32.dp, 48.dp)
        Row(
            Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Keep both modes visible when larger fonts push some keys off screen.
            KeyGroup {
                Box(
                    Modifier.widthIn(min = keyWidth).heightIn(min = 40.dp)
                        .semantics {
                            selected = commandMode
                            role = Role.Button
                        }
                        .tactile(toggleCommand)
                        .background(if (commandMode) accent else Color.Transparent, CouiShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        I.Terminal, ui("命令"), Modifier.size(19.dp),
                        tint = if (commandMode) palette.onPrimary else ink,
                    )
                }
                val locked = control == TerminalControl.Locked
                val active = control != TerminalControl.Off
                val color = if (locked) palette.onPrimary else if (active) accent else ink
                Row(
                    Modifier.widthIn(min = keyWidth + 14.dp).heightIn(min = 40.dp)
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
            Row(
                Modifier.weight(1f, fill = false).keepPanelStill().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                KeyGroup {
                    Key("Esc", keyWidth) { send("\u001b") }
                    Key("Tab", keyWidth) { send("\t") }
                }
                KeyGroup {
                    Key("←", keyWidth, ui("向左")) { send("\u001b[D") }
                    Key("↑", keyWidth, ui("向上")) { send("\u001b[A") }
                    Key("↓", keyWidth, ui("向下")) { send("\u001b[B") }
                    Key("→", keyWidth, ui("向右")) { send("\u001b[C") }
                }
                KeyGroup {
                    Key("^C", keyWidth, ui("中断"), palette.error) { send("\u0003") }
                    Key("↵", keyWidth, ui("回车")) { send("\r") }
                }
            }
        }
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
    width: Dp,
    description: String? = null,
    color: Color = ink,
    click: () -> Unit,
) {
    Box(
        Modifier.widthIn(min = width).heightIn(min = 40.dp)
            .semantics {
                role = Role.Button
                if (description != null) contentDescription = description
            }
            .tactile(click).padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, color = color, fontFamily = FontFamily.Monospace,
            fontSize = if (label.length == 1) 18.sp else 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
