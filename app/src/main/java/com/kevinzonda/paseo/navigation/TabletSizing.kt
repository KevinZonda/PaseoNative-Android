package com.kevinzonda.paseo.navigation

import android.content.SharedPreferences
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import com.itos.coui.slider.Slider
import com.kevinzonda.paseo.SelectRow
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.ui
import kotlin.math.roundToInt

internal enum class TabletColumn(val range: IntRange) {
    Left(240..420), Right(280..520), Chat(640..1200);

    val label get() = when (this) {
        Left -> ui("左侧栏宽度")
        Right -> ui("右侧栏宽度")
        Chat -> ui("聊天内容最大宽度")
    }

    fun key(landscape: Boolean) = "width.${if (landscape) "land" else "port"}.$name"
}

// Clamp only the rendered size. A narrow split-screen window must not overwrite a wider preference.
internal fun navigationRange(width: Int, three: Boolean = false, extra: Int = 0): IntRange {
    val reserved = if (three) 560 + extra + TabletColumn.Right.range.first else 450 + extra
    return TabletColumn.Left.range.run { first..(width - reserved).coerceIn(this) }
}

internal fun inspectorRange(width: Int, navigation: Int, extra: Int): IntRange {
    val reserved = if (navigation > 0) 560 + extra + navigation else 450 + extra
    return TabletColumn.Right.range.run { first..(width - reserved).coerceIn(this) }
}

internal const val DEFAULT_CHAT_WIDTH = 726
private const val AUTO = 0
private const val FILL = -1
internal val LocalTabletSizing = compositionLocalOf<TabletSizing?> { null }

@Stable
internal class TabletSizing(private val prefs: SharedPreferences, val landscape: Boolean, val windowWidth: Int) {
    private val values = TabletColumn.entries.associateWith { column ->
        mutableIntStateOf(prefs.getInt(column.key(landscape), AUTO))
    }
    var dragging by mutableStateOf<TabletColumn?>(null)
    val chatLimit get() = when (val value = get(TabletColumn.Chat)) {
        FILL -> Dp.Infinity
        AUTO -> DEFAULT_CHAT_WIDTH.dp
        else -> value.dp
    }

    operator fun get(column: TabletColumn) = values.getValue(column).intValue

    fun width(column: TabletColumn, automatic: Int, range: IntRange) =
        (get(column).takeIf { it > 0 } ?: automatic).coerceIn(range)

    fun update(column: TabletColumn, value: Int, save: Boolean = true) {
        values.getValue(column).intValue = value
        if (save) prefs.edit().putInt(column.key(landscape), value).apply()
    }

    fun reset() {
        val editor = prefs.edit()
        for (column in TabletColumn.entries) {
            update(column, AUTO, save = false)
            editor.remove(column.key(landscape))
        }
        editor.apply()
    }
}

@Composable
internal fun BoxScope.PaneHandle(sizing: TabletSizing, column: TabletColumn, width: Dp, range: IntRange) {
    val left = column == TabletColumn.Left
    val direction = if (left == (LocalLayoutDirection.current == LayoutDirection.Ltr)) 1 else -1
    val currentWidth by rememberUpdatedState(width.value)
    val bounds by rememberUpdatedState(range)
    val active = sizing.dragging == column
    val opacity by animateFloatAsState(
        if (active) 1f else 0f, if (LocalMotion.current) tween(if (active) 70 else 180) else snap(),
        label = "Resize handle",
    )
    val reset = { sizing.update(column, AUTO) }
    Box(
        Modifier.align(if (left) Alignment.CenterStart else Alignment.CenterEnd)
            .offset(x = if (left) width - 10.dp else 10.dp - width)
            .width(20.dp).fillMaxHeight()
            .semantics {
                contentDescription = column.label
                onClick(ui("恢复自动宽度")) { reset(); true }
                val limits = range.first.toFloat()..range.last.toFloat()
                progressBarRangeInfo = ProgressBarRangeInfo(width.value.coerceIn(limits), limits)
                setProgress { sizing.update(column, it.roundToInt().coerceIn(range)); true }
            }
            .pointerInput(sizing, column) { detectTapGestures(onDoubleTap = { reset() }) }
            .pointerInput(sizing, column, direction) {
                var position = 0f
                var original = AUTO
                try {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            position = currentWidth
                            original = sizing[column]
                            sizing.dragging = column
                        },
                        onDragEnd = {
                            sizing.update(column, sizing[column])
                            sizing.dragging = null
                        },
                        onDragCancel = {
                            sizing.update(column, original, save = false)
                            sizing.dragging = null
                        },
                    ) { _, delta ->
                        position = (position + direction * delta.toDp().value)
                            .coerceIn(bounds.first.toFloat(), bounds.last.toFloat())
                        sizing.update(column, position.roundToInt(), save = false)
                    }
                } finally {
                    if (sizing.dragging == column) {
                        sizing.update(column, original, save = false)
                        sizing.dragging = null
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Spacer(Modifier.size(5.dp, 52.dp).alpha(opacity).background(accent, CircleShape))
    }
}

@Composable
internal fun TabletLayoutPreference() {
    val sizing = LocalTabletSizing.current ?: return
    var open by rememberSaveable { mutableStateOf(false) }
    val orientation = if (sizing.landscape) ui("横屏") else ui("竖屏")
    Line(I.ViewSidebar, ui("平板布局"), orientation) { open = true }
    if (!open) return
    val layout = LocalWorkspaceLayout.current
    PaseoSheet({ open = false }, ui("平板布局"), scrollable = true) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Hint(ui("当前为{0}，横竖屏分别保存。拖动分隔线调整宽度，双击恢复自动。空间不足时会暂时缩窄侧栏。", orientation))
            WidthControl(sizing, TabletColumn.Left, layout.navigation)
            WidthControl(sizing, TabletColumn.Right, layout.fileWidth(sizing.windowWidth, false))
            WidthControl(sizing, TabletColumn.Chat, DEFAULT_CHAT_WIDTH)
            LinkButton({ sizing.reset() }, Modifier.align(Alignment.CenterHorizontally)) {
                Text(ui("恢复默认布局"))
            }
        }
    }
}

@Composable
private fun WidthControl(sizing: TabletSizing, column: TabletColumn, automatic: Int) {
    val value = sizing[column]
    val range = column.range
    val labels = listOf(ui("自动"), ui("自定义")) + if (column == TabletColumn.Chat) listOf(ui("铺满")) else emptyList()
    val mode = when (value) {
        AUTO -> 0
        FILL -> 2
        else -> 1
    }
    // COUI treats a rounded value fed back mid-drag as an external change and cancels the gesture.
    var preview by remember(value, automatic, sizing) {
        mutableFloatStateOf((if (value == AUTO) automatic else value).toFloat())
    }
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(column.label, Modifier.weight(1f), color = ink, fontSize = 16.sp)
            if (value != FILL) Text("${preview.roundToInt()} dp", color = muted, fontSize = 14.sp)
        }
        SelectRow("", labels, mode, inset = 0.dp) { index ->
            sizing.update(column, when (index) {
                0 -> AUTO
                2 -> FILL
                else -> automatic.coerceIn(range)
            })
        }
        if (value != FILL) Slider(
            value = preview,
            onValueChange = { preview = it },
            onValueChangeFinished = { sizing.update(column, preview.roundToInt().coerceIn(range)) },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = column.label },
            valueRange = range.first.toFloat()..range.last.toFloat(),
        )
    }
}
