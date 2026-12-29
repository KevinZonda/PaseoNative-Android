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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.itos.coui.shape.CouiShape
import com.itos.coui.slider.Slider
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.SelectRow
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.Screen
import com.kevinzonda.paseo.ui.keepPanelStill
import kotlin.math.roundToInt

internal enum class TabletColumn(val range: IntRange) {
    Left(240..420), Right(280..520), Chat(640..1200), Composer(480..1200);

    val label get() = when (this) {
        Left -> ui("左侧栏宽度")
        Right -> ui("右侧栏宽度")
        Chat -> ui("聊天内容最大宽度")
        Composer -> ui("输入框最大宽度")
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
internal const val DEFAULT_COMPOSER_WIDTH = 880
private const val AUTO = 0
private const val FILL = -1
internal val LocalTabletSizing = compositionLocalOf<TabletSizing?> { null }

@Stable
internal class TabletSizing(private val prefs: SharedPreferences, val landscape: Boolean, val windowWidth: Int) {
    private val values = TabletColumn.entries.associateWith { column ->
        mutableIntStateOf(prefs.getInt(column.key(landscape), AUTO))
    }
    private var activeDrag by mutableStateOf<TabletColumn?>(null)
    private var preview by mutableIntStateOf(AUTO)
    var dragging: TabletColumn?
        get() = activeDrag
        set(column) {
            preview = AUTO
            activeDrag = column
        }
    val chatLimit get() = limit(TabletColumn.Chat, DEFAULT_CHAT_WIDTH)
    val composerLimit get() = limit(TabletColumn.Composer, DEFAULT_COMPOSER_WIDTH)

    fun rotated(windowHeight: Int) = TabletSizing(prefs, !landscape, windowHeight)

    private fun limit(column: TabletColumn, automatic: Int) = when (val value = get(column)) {
        FILL -> Dp.Infinity
        AUTO -> automatic.dp
        else -> value.dp
    }

    operator fun get(column: TabletColumn) = values.getValue(column).intValue

    fun width(column: TabletColumn, automatic: Int, range: IntRange) =
        (get(column).takeIf { it > 0 } ?: automatic).coerceIn(range)

    // Only the divider's placement and accessibility range read intermediate
    // widths. The workspace keeps measuring at the committed size until release.
    fun handleWidth(column: TabletColumn, width: Dp): Dp =
        if (column == dragging && preview > 0) preview.dp else width

    fun customWidth(column: TabletColumn, automatic: Int): Int =
        (get(column).takeIf { it > 0 } ?: prefs.getInt("${column.key(landscape)}.custom", automatic))
            .coerceIn(column.range)

    fun update(column: TabletColumn, value: Int, save: Boolean = true) {
        if (!save && dragging == column) {
            preview = value
            return
        }
        val previous = get(column)
        values.getValue(column).intValue = value
        if (!save) return
        val key = column.key(landscape)
        val editor = prefs.edit().putInt(key, value)
        // Save the last custom width when leaving that mode, including pre-existing preferences.
        if (value <= 0 && previous > 0) editor.putInt("$key.custom", previous)
        editor.apply()
    }

    fun reset() {
        dragging = null
        val editor = prefs.edit()
        for (column in TabletColumn.entries) {
            update(column, AUTO, save = false)
            val key = column.key(landscape)
            editor.remove(key).remove("$key.custom")
        }
        editor.apply()
    }
}

@Composable
internal fun BoxScope.PaneHandle(sizing: TabletSizing, column: TabletColumn, width: Dp, range: IntRange) {
    if (range.first >= range.last) return
    val left = column == TabletColumn.Left
    val direction = if (left == (LocalLayoutDirection.current == LayoutDirection.Ltr)) 1 else -1
    val currentWidth by rememberUpdatedState(width.value)
    val bounds by rememberUpdatedState(range)
    val active = sizing.dragging == column
    val highlight by animateFloatAsState(
        if (active) 1f else 0f, if (LocalMotion.current) tween(if (active) 70 else 180) else snap(),
        label = "Resize handle",
    )
    val reset = { sizing.update(column, AUTO) }
    Box(
        Modifier.align(if (left) Alignment.CenterStart else Alignment.CenterEnd)
            .offset {
                val distance = sizing.handleWidth(column, width) - 10.dp
                IntOffset(if (left) distance.roundToPx() else -distance.roundToPx(), 0)
            }
            .width(20.dp).fillMaxHeight()
            .keepPanelStill()
            .pointerHoverIcon(PointerIcon(android.view.PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW))
            .semantics {
                contentDescription = column.label
                onClick(ui("恢复自动宽度")) { reset(); true }
                val limits = range.first.toFloat()..range.last.toFloat()
                progressBarRangeInfo = ProgressBarRangeInfo(sizing.handleWidth(column, width).value.coerceIn(limits), limits)
                setProgress {
                    val target = it.roundToInt().coerceIn(range)
                    if (target == width.value.roundToInt()) false
                    else { sizing.update(column, target); true }
                }
            }
            .pointerInput(sizing, column) { detectTapGestures(onDoubleTap = { reset() }) }
            .pointerInput(sizing, column, direction) {
                var position = 0f
                var initialWidth = 0
                try {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            position = currentWidth
                            initialWidth = position.roundToInt()
                            sizing.dragging = column
                        },
                        onDragEnd = {
                            // A clamped pane can start narrower than its saved width.
                            if (sizing.dragging == column) {
                                val target = position.roundToInt().coerceIn(bounds)
                                if (target != initialWidth) sizing.update(column, target)
                                sizing.dragging = null
                            }
                        },
                        onDragCancel = { if (sizing.dragging == column) sizing.dragging = null },
                    ) { _, delta ->
                        if (sizing.dragging != column) return@detectHorizontalDragGestures
                        position = (position + direction * delta.toDp().value)
                            .coerceIn(bounds.first.toFloat(), bounds.last.toFloat())
                        sizing.update(column, position.roundToInt(), save = false)
                    }
                } finally {
                    if (sizing.dragging == column) sizing.dragging = null
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (active) Spacer(Modifier.fillMaxHeight().width(1.dp).background(accent.copy(alpha = .7f)))
        Spacer(Modifier.size(4.dp, 36.dp).background(lerp(muted.copy(alpha = .52f), accent, highlight), CircleShape))
    }
}

@Composable
internal fun TabletLayoutPreference(onClick: () -> Unit) {
    val sizing = LocalTabletSizing.current ?: return
    val orientation = if (sizing.landscape) ui("横屏") else ui("竖屏")
    Line(I.ViewSidebar, ui("平板布局"), orientation, click = onClick)
}

@Composable
internal fun TabletLayoutSettings(m: PaseoModel) {
    // Measure the workspace before Screen consumes the system bars and the title.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val windowHeight = maxHeight.value.toInt()
        Screen(m, ui("平板布局")) { TabletLayoutForm(windowHeight) }
    }
}

@Composable
internal fun TabletLayoutForm(windowHeight: Int) {
    val current = LocalTabletSizing.current
    if (current == null) {
        // A fold or a freeform window resize can remove tablet mode while this page is open.
        Empty(I.ViewSidebar, ui("请放大窗口以调整平板布局。"))
        return
    }
    val rotated = workspaceLayout(windowHeight, current.windowWidth, LocalDensity.current.fontScale)
    val canRotate = windowHeight != current.windowWidth &&
        wideWorkspace(windowHeight, current.windowWidth, rotated.split)
    var selection by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val alternate = canRotate && (selection ?: current.landscape) != current.landscape
    val sizing = if (alternate) remember(current, windowHeight) { current.rotated(windowHeight) } else current
    val layout = if (alternate) rotated else LocalWorkspaceLayout.current
    val orientations = listOf(ui("横屏"), ui("竖屏"))
    val index = if (sizing.landscape) 0 else 1
    Form {
        if (canRotate) SelectRow("", orientations, index, inset = 0.dp) { selection = it == 0 }
        key(sizing) {
            val chat = rememberWidth(sizing, TabletColumn.Chat, DEFAULT_CHAT_WIDTH)
            val composer = rememberWidth(sizing, TabletColumn.Composer, DEFAULT_COMPOSER_WIDTH)
            if (layout.split) {
                val fileWidth = layout.fileWidth(sizing.windowWidth, false)
                val left = rememberWidth(sizing, TabletColumn.Left, layout.navigation)
                val right = rememberWidth(sizing, TabletColumn.Right, fileWidth)
                Panel {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        PanePreview(sizing.windowWidth, layout.inspector > 0, left, right, chat, composer)
                        Hint(ui("当前为{0}，横竖屏分别保存。拖动分隔线调整宽度，双击恢复自动。空间不足时会暂时缩窄侧栏。", orientations[index]))
                    }
                }
                Section(ui("分栏宽度"))
                Panel {
                    WidthControl(sizing, TabletColumn.Left, layout.navigation, left)
                    WidthControl(sizing, TabletColumn.Right, fileWidth, right)
                }
            } else Hint(ui("当前为{0}，横竖屏分别保存。", orientations[index]), Modifier.padding(6.dp))
            Section(ui("内容宽度"))
            Panel {
                WidthControl(sizing, TabletColumn.Chat, DEFAULT_CHAT_WIDTH, chat)
                WidthControl(sizing, TabletColumn.Composer, DEFAULT_COMPOSER_WIDTH, composer)
            }
            LinkButton({ sizing.reset() }, Modifier.align(Alignment.CenterHorizontally).padding(top = 12.dp)) {
                Text(ui("恢复默认布局"))
            }
        }
    }
}

@Composable
private fun PanePreview(
    width: Int, three: Boolean, left: FloatState, right: FloatState, chat: FloatState, composer: FloatState,
) {
    val extra = fontAllowance(LocalDensity.current.fontScale)
    val start = left.floatValue.roundToInt().coerceIn(navigationRange(width, three, extra))
    val end = right.floatValue.roundToInt().coerceIn(inspectorRange(width, if (three) start else 0, extra))
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Hint(ui("分栏预览（dp）"))
        // Below the three-pane breakpoint, opening Files replaces the session list.
        if (!three) PaneStrip(start, width - start, 0, chat.floatValue, composer.floatValue)
        val navigation = if (three) start else 0
        PaneStrip(navigation, width - navigation - end, end, chat.floatValue, composer.floatValue)
    }
}

@Composable
private fun PaneStrip(left: Int, center: Int, right: Int, chat: Float, composer: Float) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (left > 0) PreviewPane(ui("会话"), left)
        PreviewPane(ui("消息"), center, chat, composer)
        if (right > 0) PreviewPane(ui("文件"), right)
    }
}

@Composable
private fun RowScope.PreviewPane(label: String, width: Int, chat: Float? = null, composer: Float? = null) {
    val color = if (chat != null) accent else muted
    Column(
        Modifier.weight(width.toFloat()).heightIn(min = 42.dp)
            .background(color.copy(alpha = .11f), CouiShape(10.dp))
            .clearAndSetSemantics { contentDescription = "$label $width dp" }
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f, fill = false), color = ink, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(" $width", color = ink, fontSize = 12.sp, maxLines = 1)
        }
        if (chat != null && composer != null) {
            for (limit in listOf(chat, composer)) {
                val fraction = if (limit < 0f) 1f else (limit / width).coerceAtMost(1f)
                Spacer(Modifier.padding(top = 3.dp).fillMaxWidth(fraction).height(3.dp)
                    .background(accent.copy(alpha = .65f), CircleShape))
            }
        }
    }
}

@Composable
private fun rememberWidth(sizing: TabletSizing, column: TabletColumn, automatic: Int): MutableFloatState {
    val value = sizing[column]
    // COUI treats a rounded value fed back mid-drag as an external change and cancels the gesture.
    return remember(value, automatic, sizing) {
        mutableFloatStateOf((if (value == AUTO) automatic else value).toFloat())
    }
}

@Composable
private fun WidthControl(sizing: TabletSizing, column: TabletColumn, automatic: Int, preview: MutableFloatState) {
    val value = sizing[column]
    val range = column.range
    val fill = column == TabletColumn.Chat || column == TabletColumn.Composer
    val labels = listOf(ui("自动"), ui("自定义")) + if (fill) listOf(ui("铺满")) else emptyList()
    val mode = when (value) {
        AUTO -> 0
        FILL -> 2
        else -> 1
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(column.label, Modifier.weight(1f), color = ink, fontSize = 16.sp)
            if (value != FILL) Text("${preview.floatValue.roundToInt()} dp", color = muted, fontSize = 14.sp)
        }
        SelectRow("", labels, mode, inset = 0.dp) { index ->
            sizing.update(column, when (index) {
                0 -> AUTO
                2 -> FILL
                else -> sizing.customWidth(column, automatic)
            })
        }
        if (value != FILL) Slider(
            value = preview.floatValue,
            onValueChange = { preview.floatValue = it },
            onValueChangeFinished = {
                val target = preview.floatValue.roundToInt().coerceIn(range)
                if (target != sizing.width(column, automatic, range)) sizing.update(column, target)
            },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = column.label },
            valueRange = range.first.toFloat()..range.last.toFloat(),
        )
    }
}
