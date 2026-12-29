package com.kevinzonda.paseo.feature.files

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.design.accent
import com.kevinzonda.paseo.design.ink
import com.kevinzonda.paseo.design.muted
import com.kevinzonda.paseo.design.palette
import com.kevinzonda.paseo.feature.media.BlockLines
import com.kevinzonda.paseo.feature.media.richCwd
import com.kevinzonda.paseo.navigation.LocalPanelEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

@Composable
internal fun rememberFileLines(text: String): BlockLines? {
    if (text.length <= 16_384) return remember(text) { BlockLines(text, splitLong = true) }
    // Never display the old file's rows or restore its position while indexing a replacement.
    return key(text) {
        produceState<BlockLines?>(null) {
            value = withContext(Dispatchers.Default) { BlockLines(text, splitLong = true) }
        }.value
    }
}

@Composable
private fun rememberEditorLines(draft: FileDraft): EditorLineIndex? = key(draft) {
    produceState<EditorLineIndex?>(null) {
        snapshotFlow { draft.field.text.toString() }.conflate().collect { text ->
            val old = value
            value = withContext(Dispatchers.Default) { EditorLineIndex(text, old) }
        }
    }.value
}

// UI thread only. Retain offsets for recently opened files, never file contents or drafts.
internal class FileReadingPositions {
    private val saved = LinkedHashMap<Pair<WorkspaceKey, String>, PanelPosition>(16, .75f, true)

    fun save(owner: WorkspaceKey, path: String, position: PanelPosition) {
        saved[owner to path] = position
        if (saved.size > 64) saved.remove(saved.keys.first())
    }

    fun start(owner: WorkspaceKey, path: String, line: Int, count: Int): PanelPosition {
        if (line > 0) return PanelPosition(if (line <= count) (line - 3).coerceAtLeast(0) else 0)
        return saved[owner to path]?.takeIf { it.index in 0 until count } ?: PanelPosition()
    }
}

internal class FileDraft(val base: Json, offset: Int, val previewRows: Int = 1) {
    private val original = base.getString("content")
    val field = TextFieldState(original, TextRange(offset))
    val dirty by derivedStateOf { !original.contentEquals(field.text) }
    var saving by mutableStateOf(false)
}

internal fun BlockLines.rowForOffset(offset: Int): Int {
    var low = 0
    var high = count
    while (low + 1 < high) {
        val mid = (low + high) / 2
        if (start(mid) <= offset) low = mid else high = mid
    }
    return low
}

@Composable
internal fun FileTextEditor(draft: FileDraft, numbers: Boolean, saving: Boolean) {
    val panel = LocalPanelEditor.current
    DisposableEffect(panel) {
        panel?.value = true
        onDispose { panel?.value = false }
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    val scroll = rememberScrollState()
    val style = TextStyle(
        color = ink, fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr,
        fontSize = 13.sp, lineHeight = 20.sp,
    )
    var layout by remember { mutableStateOf<(() -> TextLayoutResult?)?>(null) }
    Row(Modifier.fillMaxSize().background(palette.surface).padding(10.dp)) {
        if (numbers) {
            val lines = rememberEditorLines(draft)
            val digits = (lines?.count ?: draft.previewRows).toString().length
            val measure = rememberTextMeasurer()
            val tint = muted
            val active = accent
            val width = with(LocalDensity.current) {
                measure.measure("0".repeat(digits) + "  ", style).size.width.toDp()
            }
            // Indexing and layout can finish in either order. Match them once per
            // revision, not on every scroll or cursor movement.
            val matchingLayout by remember(lines) {
                derivedStateOf(referentialEqualityPolicy()) {
                    layout?.invoke()?.takeIf { lines?.text == it.layoutInput.text.text }
                }
            }
            // The text layout knows about soft wraps. Paint only visible logical line starts
            // and leave the gutter outside both the editable value and the selection.
            Canvas(Modifier.width(width).fillMaxHeight()) {
                val result = matchingLayout ?: return@Canvas
                if (lines == null) return@Canvas
                val top = scroll.value.toFloat()
                val first = result.getLineForVerticalPosition(top)
                val last = result.getLineForVerticalPosition(top + size.height)
                val current = lines.rowForOffset(draft.field.selection.start)
                for (row in first..last) {
                    val start = result.getLineStart(row)
                    if (!lines.isStart(start)) continue
                    val index = lines.rowForOffset(start)
                    drawText(
                        measure, (index + 1).toString().padStart(digits),
                        topLeft = Offset(0f, result.getLineTop(row) - top),
                        style = style.copy(color = if (current == index) active else tint),
                    )
                }
            }
        }
        BasicTextField(
            state = draft.field,
            modifier = Modifier.weight(1f).fillMaxHeight().focusRequester(focus),
            readOnly = saving,
            textStyle = style,
            scrollState = scroll,
            cursorBrush = SolidColor(accent),
            onTextLayout = { layout = it },
        )
    }
}

@Composable
internal fun rememberFilePosition(m: PaseoModel, path: String, line: Int, count: Int): LazyListState {
    val owner = WorkspaceKey(m.active?.uid.orEmpty(), m.workspaceId, m.richCwd)
    val positions = m.rich.readingPositions
    val state = remember(owner, path, line, count) {
        val start = positions.start(owner, path, line, count)
        LazyListState(start.index, start.offset)
    }
    DisposableEffect(state) {
        onDispose {
            if (line == 0)
                positions.save(owner, path, PanelPosition(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset))
        }
    }
    return state
}

@Composable
internal fun FileTextReader(
    state: LazyListState,
    count: Int,
    modifier: Modifier,
    numbers: Boolean = true,
    highlight: IntRange = IntRange.EMPTY,
    lineNumber: (Int) -> Int? = { it + 1 },
    line: (Int) -> String,
) {
    val digits = count.toString().length
    val style = TextStyle(
        color = ink, fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr,
        fontSize = 13.sp, lineHeight = 20.sp,
    )
    SelectionContainer {
        LazyColumn(modifier, state = state, contentPadding = PaddingValues(vertical = 10.dp)) {
            items(count) { index ->
                val marked = index + 1 in highlight
                Row(
                    Modifier.fillMaxWidth()
                        .background(if (marked) accent.copy(alpha = .14f) else Color.Transparent)
                        .padding(horizontal = 10.dp),
                ) {
                    if (numbers) DisableSelection {
                        BasicText(
                            lineNumber(index)?.toString().orEmpty().padStart(digits) + "  ",
                            Modifier.clearAndSetSemantics {},
                            style.copy(color = if (marked) accent else muted),
                        )
                    }
                    BasicText(line(index), Modifier.weight(1f), style)
                }
            }
        }
    }
}
