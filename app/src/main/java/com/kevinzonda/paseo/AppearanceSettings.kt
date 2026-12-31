package com.kevinzonda.paseo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.itos.coui.slider.Slider
import com.kevinzonda.paseo.core.preference.ActivityFrameRate
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.UserMessageBubble
import com.kevinzonda.paseo.feature.chat.UserMessageText
import com.kevinzonda.paseo.ui.Screen

private val messageSizes = 13f..22f

@Composable
internal fun AppearanceSettings(m: PaseoModel) {
    Screen(m, ui("外观与显示")) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Keep the sample visible while adjusting the slider. In short windows or
            // with large system text, let it scroll away so all controls stay reachable.
            val pin = maxHeight >= 560.dp && maxWidth >= 320.dp && LocalDensity.current.fontScale <= 1.3f
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (pin) AppearancePreview(
                    m,
                    Modifier.widthIn(max = FormMaxWidth).padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                )
                Form {
                    if (!pin) AppearancePreview(m)
                    Section(ui("色彩"))
                    Panel {
                        SelectRow(ui("主题"), listOf(ui("系统"), ui("浅色"), ui("深色")), m.theme) {
                            m.theme = it
                            m.prefs.edit().putInt("theme", it).apply()
                        }
                        SelectRow(ui("深色风格"), listOf(ui("暖灰"), ui("冷灰"), "OLED"), m.darkTone) {
                            m.darkTone = it
                            m.prefs.edit().putInt("darkTone", it).apply()
                        }
                    }
                    Section(ui("材质与动效"))
                    Panel {
                        SelectRow(ui("玻璃"), listOf(ui("关"), ui("柔和"), ui("凝光")), m.glass) {
                            m.glass = it
                            m.prefs.edit().putInt("glass", it).apply()
                        }
                        SwitchLine(I.Animation, ui("按压与切换动效"), m.motion) {
                            m.motion = it
                            m.prefs.edit().putBoolean("motion", it).apply()
                        }
                        SelectRow(
                            ui("持续动效帧率（FPS）"),
                            ActivityFrameRate.entries.map {
                                if (it == ActivityFrameRate.Highest) ui("最高") else it.fps.toString()
                            },
                            m.activityFrameRate.ordinal,
                        ) { m.activityFrameRate = ActivityFrameRate.entries[it] }
                        Hint(ui("控制圆环和文字扫光。最高档跟随屏幕刷新率。"),
                            Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                        StreamFadeRow(m)
                    }
                    Section(ui("消息与侧栏"))
                    Panel {
                        Line(I.FormatSize, ui("消息字号"), end = { Text("${m.font.toInt()} sp") })
                        Slider(
                            value = m.font,
                            onValueChange = { m.font = it },
                            showTickMarks = true,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                                .semantics { contentDescription = ui("消息字号") },
                            valueRange = messageSizes,
                            steps = 8,
                            onValueChangeFinished = { m.prefs.edit().putFloat("font", m.font).apply() },
                        )
                        ChatDisplayRow(m)
                        SidebarIconSetting(m)
                    }
                }
            }
        }
    }
}

@Composable
private fun AppearancePreview(m: PaseoModel, modifier: Modifier = Modifier) {
    val backdrop = rememberCouiBackdrop()
    val preview = ui("预览")
    Box(
        modifier.fillMaxWidth().padding(top = 8.dp).panelSurface()
            .clearAndSetSemantics { contentDescription = preview },
    ) {
        // Only the backdrop is sampled. The example contains no active editor or host data.
        val base = if (LocalDark.current) palette.background else palette.surface
        Box(
            Modifier.matchParentSize().glassBackdrop(backdrop, m.glass).background(base)
                .background(Brush.linearGradient(listOf(accent.copy(alpha = .22f), base, accent.copy(alpha = .12f)))),
        )
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.fillMaxWidth().glass(backdrop, 20.dp, m.glass).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Icon(I.Menu, null, Modifier.size(17.dp))
                Text(preview, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                Icon(I.MoreHoriz, null, Modifier.size(17.dp))
            }
            // Reserve both lines at the largest selectable size so dragging the font
            // slider doesn't move it under the user's finger.
            val line = with(LocalDensity.current) { (messageSizes.endInclusive * 1.54f).sp.toDp() }
            Column(
                Modifier.fillMaxWidth().heightIn(min = line * 2 + 14.dp).padding(horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.End,
            ) {
                UserMessageBubble(compact = true) { UserMessageText(m, ui("今天改了什么？")) }
                Box(Modifier.fillMaxWidth()) { UserMessageText(m, ui("新增了外观预览。")) }
            }
            Row(
                Modifier.fillMaxWidth().glass(backdrop, 20.dp, m.glass)
                    .padding(start = 11.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(I.Add, null, Modifier.size(18.dp))
                Text(ui("输入消息，@文件，/命令"), Modifier.weight(1f), color = muted, fontSize = 13.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(I.ArrowUpward, null, Modifier.size(27.dp).background(accent, CircleShape).padding(5.dp),
                    tint = palette.onPrimary)
            }
        }
    }
}
