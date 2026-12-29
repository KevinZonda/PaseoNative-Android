package com.kevinzonda.paseo.feature.media

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.displayCount
import com.kevinzonda.paseo.feature.chat.TranscriptSelection
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.keepPanelStill
import kotlinx.coroutines.*

internal const val CODE_PREVIEW = 14
private const val CODE_INLINE = 60

internal fun inlineCodeLines(code: String) = BlockLines(code, CODE_INLINE, splitLong = true)

// Slice the visible prefix once, including its syntax spans. Keep separate rows when
// the source contains hard splits or CR separators that BasicText wouldn't reproduce.
internal fun codePreviewText(
    lines: BlockLines,
    shown: Int,
    highlighted: AnnotatedString?,
): AnnotatedString? {
    val last = shown - 1
    if (lines.lineNumber(last) != shown) return null
    val end = lines.end(last)
    if (lines.source.lastIndexOf('\r', end - 1) >= 0) return null
    return highlighted?.subSequence(0, end) ?: AnnotatedString(lines.source.substring(0, end))
}

@Composable
private fun rememberCodeHighlight(lines: BlockLines, id: String, dark: Boolean, streaming: Boolean): HighlightedCode? {
    val code = lines.source
    if (code.length !in 1..16384 || id.isEmpty() || !remember(id) { syntaxForBlock(id) != null }) return null
    // A growing fence would fill the cache with transient prefixes. Only retain
    // the completed block, and make a theme change invalidate the colors immediately.
    val cache = if (streaming) null else LocalTranscriptMarkdown.current?.richBlocks
    val key = remember(code, id, dark) { HighlightKey(code, id, dark) }
    var result by remember(key, cache, streaming) { mutableStateOf(cache?.highlight(key)) }
    if (result == null) LaunchedEffect(key, cache, streaming) {
        delay(if (streaming) 210 else 40)
        result = cache?.highlight(key) ?: withContext(blockWorkers) {
            val full = buildAnnotatedString {
                append(code)
                val styles = mutableMapOf<Int, SpanStyle>()
                for (span in blockHighlights(code, id, dark)) {
                    addStyle(
                        styles.getOrPut(span.rgb) { SpanStyle(color = Color(span.rgb or 0xff000000.toInt())) },
                        span.location.start,
                        span.location.end,
                    )
                }
            }
            // AnnotatedString.subSequence scans all spans. Clip on the worker once,
            // so a recycled code row can draw the colored prefix directly.
            HighlightedCode(full, codePreviewText(lines, minOf(CODE_PREVIEW, lines.count), full))
        }.also { cache?.storeHighlight(key, it) }
    }
    return result
}

@Composable
internal fun RichCodeBlock(
    code: String,
    language: String,
    streaming: Boolean,
    fontSize: Float = 16f,
    title: String? = null,
    initialWrap: Boolean = false,
    error: Boolean = false,
    copyPending: Boolean = streaming,
    inlinePreview: (@Composable () -> Unit)? = null,
) {
    val id = remember(language) { blockLanguage(language) }
    val diff = id == "diff" || id == "patch" || id == "udiff" || id == "diffs"
    val dark = LocalDark.current
    val copy = rememberBlockCopy(code)
    val canCopy = remember(code, copyPending) { !copyPending && code.isNotBlank() }
    var wrap by rememberSaveable { mutableStateOf(initialWrap) }
    var numbers by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val cache = if (streaming) null else LocalTranscriptMarkdown.current?.richBlocks
    val preview = remember(code, cache) { cache?.codePreview(code) ?: inlineCodeLines(code) }
    val size = (fontSize * .86f).coerceIn(11f, 24f)
    val highlighted = rememberCodeHighlight(preview, id, dark, streaming)
    BlockPanel(
        title ?: id.ifBlank { ui("代码") },
        // Long fences churn large textures as successive previews enter the viewport.
        cachePreview = !streaming && inlinePreview == null && cache != null &&
            !preview.more && preview.count <= CODE_PREVIEW,
        actions = { full ->
            if (full || inlinePreview == null) {
                BlockButton(BlockGlyph.Numbers, numbers) { numbers = !numbers }
                BlockButton(BlockGlyph.Wrap, wrap) { wrap = !wrap }
            }
            BlockCopyButton(copy, enabled = canCopy)
        },
    ) { full, open, viewport ->
        if (!full && inlinePreview != null) {
            inlinePreview()
            return@BlockPanel
        }
        val lines =
            if (full && preview.more) {
                val all by
                    produceState(preview, code) {
                        value = withContext(blockWorkers) { BlockLines(code, splitLong = true) }
                    }
                all
            } else preview
        val shown = if (expanded || full) lines.count else minOf(CODE_PREVIEW, lines.count)
        // One stable range across recycled lazy rows. Cap very wide text to Android Layout's safe
        // size.
        val wide = if (shown < lines.count) lines.previewWidest else lines.widest
        val digits = lines.count.toString().length
        val width =
            with(LocalDensity.current) {
                (size * (wide + if (numbers) digits + 2 else 0) * .63f)
                    .sp
                    .toDp()
                    .coerceAtMost(1400.dp) + 28.dp
            }
        val style =
            TextStyle(
                color = if (error) palette.error else ink,
                fontFamily = FontFamily.Monospace,
                fontSize = size.sp,
                lineHeight = (size * 1.55f).sp,
                textDirection = TextDirection.Ltr,
            )
        // The full-screen line index can still belong to the previous streaming
        // value while its replacement is being built on the worker.
        val source = highlighted?.full?.takeIf { it.text == lines.source }
        @Composable
        fun Line(index: Int) {
            val raw = remember(lines, index) { lines.text(index) }
            val text =
                remember(lines, index, source) {
                    val start = lines.start(index)
                    source?.subSequence(start, start + raw.length) ?: AnnotatedString(raw)
                }
            val color =
                when (if (diff) diffLine(raw) else DiffLine.Body) {
                    DiffLine.Insert -> if (dark) Color(0xff8de3b7) else Color(0xff10643c)
                    DiffLine.Delete -> if (dark) Color(0xffffaaa2) else Color(0xffab3031)
                    DiffLine.Meta -> if (dark) Color(0xff99c8ff) else Color(0xff305792)
                    DiffLine.Body -> Color.Unspecified
                }
            Row(
                Modifier.fillMaxWidth()
                    .then(
                        if (color.isSpecified) Modifier.background(color.copy(alpha = .105f))
                        else Modifier
                    )
                    .padding(horizontal = 12.dp)
            ) {
                if (numbers)
                    BasicText(
                        (lines.lineNumber(index)?.toString() ?: "").padStart(digits) + "  ",
                        Modifier.clearAndSetSemantics {},
                        style.copy(color = muted),
                    )
                BasicText(
                    text,
                    Modifier.weight(1f),
                    if (color.isSpecified) style.copy(color = color) else style,
                )
            }
        }
        TranscriptSelection(
            if (full) Modifier.weight(1f).fillMaxWidth() else Modifier.fillMaxWidth()
        ) {
            // A fitting code block has no scroll action. Avoid its scroll semantics,
            // clipping layer and gesture detector until there is actual overflow.
            val overflow = with(LocalDensity.current) { width.roundToPx() > viewport.roundToPx() }
            val scroll = if (overflow) rememberScrollState() else null
            val layout = if (!wrap && scroll != null) {
                Modifier.fillMaxWidth().keepPanelStill().horizontalScroll(scroll).width(width)
            } else Modifier.fillMaxWidth()
            if (full) {
                LazyColumn(
                    layout.fillMaxHeight(),
                    contentPadding = PaddingValues(vertical = 12.dp),
                ) {
                    items(shown) { Line(it) }
                }
            } else {
                val text = if (!diff && !numbers && !wrap && !expanded && title == null) {
                    if (highlighted != null) highlighted.preview
                    else remember(lines, shown) { codePreviewText(lines, shown, null) }
                } else null
                if (text != null) {
                    // Individual rows trim the extra leading above and below each line.
                    // Keep that compact spacing when drawing the same rows as one paragraph.
                    BasicText(text, layout.padding(horizontal = 12.dp, vertical = 10.dp),
                        style.copy(lineHeight = TextUnit.Unspecified))
                } else {
                    Column(layout.padding(vertical = 10.dp)) {
                        repeat(shown) { Line(it) }
                    }
                }
            }
        }
        if (!full && (lines.count > CODE_PREVIEW || lines.more)) {
            BlockFooter(
                when {
                    lines.more -> if (title == null) ui("全屏查看完整代码") else ui("全屏阅读")
                    expanded -> if (title == null) ui("收起代码") else ui("收起")
                    else -> ui("展开全部 {0} 行", displayCount(lines.count))
                }
            ) {
                if (lines.more) open() else expanded = !expanded
            }
        }
    }
}
