package com.kevinzonda.paseo.feature.media

import android.view.animation.AnimationUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import com.kevinzonda.paseo.navigation.chatColumn
import com.kevinzonda.paseo.navigation.LocalChatWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.LocalBeforeTurnReflow
import com.kevinzonda.paseo.feature.chat.LocalStreamReading
import com.kevinzonda.paseo.feature.chat.TranscriptSelection
import com.kevinzonda.paseo.feature.chat.rememberStreamFade
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

// The gallery, text and tables resolve relative paths against the same workspace.
internal class MarkdownLinks(val cwd: String, val document: String? = null, val open: (RichTarget) -> Unit)

private data class MdInput(val text: String, val streaming: Boolean)

internal fun String.isImmediateMarkdownLiteral(): Boolean =
    length in 1..2048 && first() != ' ' && last() != ' ' && isPlainMarkdown(0)

internal fun initialMarkdownPage(
    text: String, streaming: Boolean, scrolling: Boolean,
    allowParse: () -> Boolean = { true },
): MdPage? {
    if (streaming && text.length > 256) return null
    if (text.isImmediateMarkdownLiteral()) return MdPage(listOf(MdBlock.Body(listOf(MdRun(text)))))

    // A fling can overtake prefetch. Resolve small settled replies with the same GFM
    // parser so the first frame has real line breaks and never exposes raw link targets.
    // Leave cold opens, streaming tails and dense markup to the background worker.
    if (!scrolling || streaming || text.length !in 1..256) return null
    if (text.count { it == '\n' || it == '\r' } > 8 ||
        text.count { it in "[]<>`*_~$\\#|" } > 24) return null
    return if (allowParse()) RichMarkdownParser().update(text, streaming = false) else null
}

@Composable
internal fun RichMarkdown(
    m: PaseoModel,
    text: String,
    size: Float,
    messageId: String,
    streaming: Boolean,
    modifier: Modifier = Modifier,
    fadeMs: Int = 0,
    listState: LazyListState? = null,
    beforeStreamReflow: () -> Unit = {},
) = key(messageId) {
    val cache = LocalTranscriptMarkdown.current
    var page by remember(cache) {
        val initial = if (streaming) null else cache?.get(text)
        val first = initial ?: initialMarkdownPage(
            text, streaming, scrolling = Snapshot.withoutReadObservation { listState?.isScrollInProgress == true },
        ) {
            cache?.claimImmediateParse(AnimationUtils.currentAnimationTimeMillis()) != false
        }
        mutableStateOf(first, referentialEqualityPolicy())
    }
    // Input may already be final while the worker is still resolving the last
    // chunk. Never cache an unfinished layout under the final source text.
    var settledText by remember(cache) { mutableStateOf(text.takeUnless { streaming }) }
    val settled = !streaming && text == settledText
    val rendered = page
    // Settled rows usually re-enter from the cache. Only keep a snapshot collector
    // alive while there is work to do. A replacement or a new stream re-enters below.
    if (settled && rendered != null) {
        if (cache != null && cache[text] == null) SideEffect { cache.store(text, rendered) }
    } else {
        val input by rememberUpdatedState(MdInput(text, streaming))
        val pin by rememberUpdatedState(beforeStreamReflow)
        val beforeTurnReflow by rememberUpdatedState(LocalBeforeTurnReflow.current)
        LaunchedEffect(cache) {
            var activeParser: RichMarkdownParser? = null
            snapshotFlow { input }.conflate().collect { next ->
                val wasStreaming = activeParser != null
                val canReuse = !next.streaming && !wasStreaming
                val cached = if (canReuse) cache?.get(next.text) else null
                val updated = cached ?: run {
                    val parser = activeParser ?: RichMarkdownParser { ensureActive() }
                    activeParser = parser.takeIf { next.streaming }
                    withContext(Dispatchers.Default) { parser.update(next.text, next.streaming) }
                }
                // Keep up during a burst of deltas, but never flash a discarded draft on retry.
                val latest = input.text
                if (latest === next.text || latest.startsWith(next.text)) {
                    settledText = next.text.takeUnless { next.streaming }
                    if (!next.streaming && cached == null) cache?.store(next.text, updated)
                    if (page == null) beforeTurnReflow()
                    // Include the final render, which may resolve incomplete Markdown.
                    if (page != updated) {
                        if (wasStreaming && page != null) pin()
                        page = updated
                    }
                }
                if (next.streaming) delay(if (next.text.length > 24_000) 90L else 40L)
            }
        }
    }
    val blocks = rendered?.blocks
    val density = LocalDensity.current
    val proseLimit = with(density) { LocalChatWidth.current.roundToPx() }
    val rememberHeight = settled && cache != null && text.length > 256
    // Tables and fences use the whole pane even when prose has reached its width limit.
    fun heightKey(width: Int) = MarkdownHeightKey(
        text, width, density.density, density.fontScale, size, minOf(width, proseLimit),
    )
    if (blocks == null) {
        // A nonzero first measurement prevents the LazyColumn from composing the whole history
        // while waiting for its first parse. Don't briefly expose raw markup or destination URLs.
        // Never clamp a saved deep reading position to the small first-pass placeholder.
        val restorePx = remember(messageId) { m.restoreSpot?.takeIf { it.row == messageId && it.top == null }?.offset ?: 0 }
        val estimatedLines = (1 + text.length / 45).coerceAtMost(12)
        // Compose trims leading on single lines. The distance between baselines would
        // reserve extra space and move every preceding row when the parser catches up.
        val style = TextStyle(
            fontSize = size.sp, lineHeight = (size * 1.54f).sp,
            fontWeight = FontWeight.Normal, textAlign = TextAlign.Start,
        )
        val line = with(LocalDensity.current) {
            if (estimatedLines == 1) {
                // Match the explicit size span in MarkdownLine. On scaled displays,
                // Android rounds sp differently on a span than on an unstyled string.
                val sample = remember(text, size) {
                    buildAnnotatedString { withStyle(SpanStyle(fontSize = size.sp)) { append(text) } }
                }
                rememberTextMeasurer(cacheSize = 1).measure(sample, style, maxLines = 1).size.height.toDp()
            } else style.lineHeight.toDp()
        }
        val height = maxOf(line * estimatedLines, with(LocalDensity.current) { restorePx.toDp() } + line)
        val tint = muted.copy(alpha = .10f)
        val placeholder = if (!rememberHeight) Modifier.height(height) else Modifier.layout { child, constraints ->
            val saved = cache.height(heightKey(constraints.maxWidth))
            val px = (saved ?: height.roundToPx()).coerceIn(constraints.minHeight, constraints.maxHeight)
            val placeable = child.measure(constraints)
            layout(placeable.width, px) { placeable.place(0, 0) }
        }
        Spacer(
            // Measure at the same width as TranscriptSelection. Only the bars use the prose column.
            modifier.fillMaxWidth().drawBehind {
                val step = line.toPx()
                val radius = CornerRadius(5.dp.toPx())
                val column = minOf(this.size.width, proseLimit.toFloat())
                val left = (this.size.width - column) / 2
                val lines = (this.size.height / step).toInt().coerceIn(1, 32)
                repeat(lines) { i ->
                    val width = if (i == lines - 1) .5f else if (i % 3 == 0) .87f else .96f
                    drawRoundRect(tint, Offset(left, i * step + step * .25f),
                        Size(column * width, step * .5f), radius)
                }
            }.then(placeholder)
        )
    } else {
        // First parse, reconnect and returning to the bottom all start with a visible baseline.
        val baseline = remember(fadeMs) { blocks.size }
        val cwd = m.richCwd
        val links = remember(m, cwd) { MarkdownLinks(cwd) { openRichLink(m, it) } }
        val preview: @Composable (MdPiece.Preview) -> Unit = { piece ->
            if (piece.target.kind == RichKind.IMAGE) RichImage(m, piece.target, piece.label)
            else RichMedia(m, piece.target, piece.label)
        }
        val selection = rememberSelectionState()
        val measured = if (!rememberHeight) modifier else modifier.onSizeChanged {
            cache.storeHeight(heightKey(it.width), it.height)
        }
        TranscriptSelection(measured, selection) {
            WithMarkdownGallery(cwd, blocks, messageId) {
                val reading = LocalStreamReading.current
                val starts = if (reading != null) remember(blocks.size) { IntArray(blocks.size) } else null
                if (starts != null && reading != null) DisposableEffect(reading, messageId, starts) {
                    onDispose { reading.blocks.remove(messageId) }
                }
                val position = Modifier.fillMaxWidth().onPlaced {
                    if (reading != null && starts != null) reading.blocks[messageId] = starts
                }
                val chunks = if (listState == null || (blocks.size < 24 && text.length <= 2048))
                    null else {
                        val previous = remember { object { var value: MarkdownBodyChunks? = null } }
                        remember(blocks) { splitLongMarkdownBodies(blocks, previous.value).also { previous.value = it } }
                    }
                if (chunks != null && listState != null && (chunks.blocks.size >= 24 || chunks.split)) {
                    WindowedMarkdown(position, listState, messageId, text, size, chunks, starts, selection,
                        streaming = !settled) { index ->
                        // A retry can shorten the page before an old slot is disposed.
                        val row = chunks.blocks.getOrNull(index) ?: return@WindowedMarkdown
                        val fresh = chunks.sourceIndex(index) >= baseline && !chunks.isContinuation(index)
                        MarkdownRow(links, row, size, fadeMs, fresh, preview, index, null)
                    }
                } else Column(position, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    blocks.forEachIndexed { index, block ->
                        key(index) {
                            MarkdownRow(links, block, size, fadeMs, index >= baseline, preview, index, starts)
                        }
                    }
                }
            }
        }
    }
}

// A growing tail should not rebuild the width and placement modifiers of settled rows.
// A new block count supplies a new starts array, so all reading anchors are registered again.
@Composable
internal fun MarkdownRow(
    links: MarkdownLinks,
    block: MdBlock,
    size: Float,
    fadeMs: Int,
    newBlock: Boolean,
    preview: @Composable (MdPiece.Preview) -> Unit,
    index: Int,
    starts: IntArray?,
) {
    // Only standalone wide blocks break out. Lists and quotes keep
    // their indentation and text selection within the prose column.
    val width = if (block is MdBlock.Table || block is MdBlock.Fence)
        Modifier else Modifier.chatColumn()
    Box(if (starts == null) width else width.onPlaced {
        starts[index] = it.positionInParent().y.toInt()
    }) {
        MarkdownBlock(links, block, size, fadeMs, newBlock, preview)
    }
}

@Composable
private fun QuoteCopy(body: String) {
    BlockCopyButton(rememberBlockCopy(body))
}

@Composable
private fun MarkdownBlock(
    links: MarkdownLinks,
    block: MdBlock,
    size: Float,
    fadeMs: Int,
    newBlock: Boolean,
    preview: @Composable (MdPiece.Preview) -> Unit,
) {
    when (block) {
        MdBlock.Rule -> Box(Modifier.fillMaxWidth().height(1.dp).background(muted.copy(alpha = .23f)))
        is MdBlock.Table -> RichTable(links, block.source, size)
        is MdBlock.Fence -> when (block.language) {
            "math", "latex", "mermaid", "html", "htm" -> RichSpecial(block.code, block.language, size, block.open)
            "tex" -> RichSpecial(block.code, "latex", size, block.open)
            else -> RichCodeBlock(block.code, block.language, block.open, size)
        }
        is MdBlock.Group -> {
            val edge = muted.copy(alpha = .42f)
            val inset = if (!block.quote) Modifier else Modifier.drawBehind {
                drawRoundRect(edge, size = Size(3.dp.toPx(), this.size.height), cornerRadius = CornerRadius(2.dp.toPx()))
            }.padding(start = 12.dp)
            Row(inset.fillMaxWidth()) {
                if (block.marker != null) {
                    BasicText(
                        block.marker, Modifier.widthIn(min = 20.dp).padding(end = 5.dp),
                        style = TextStyle(if (block.marker == "☑") green else muted, size.sp, lineHeight = (size * 1.54f).sp),
                    )
                }
                val body = block.quoteBody
                val simpleQuote = body != null && block.children.singleOrNull() is MdBlock.Body
                Column(
                    Modifier.weight(1f).then(if (simpleQuote) Modifier.align(Alignment.CenterVertically) else Modifier),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // A separate action row would more than double the height of a short quote.
                    // Nested code and tables still need the whole column width.
                    if (body != null && !simpleQuote) {
                        Box(Modifier.align(Alignment.End)) { QuoteCopy(body) }
                    }
                    block.children.forEach { MarkdownBlock(links, it, size, fadeMs, newBlock, preview) }
                }
                if (body != null && simpleQuote) QuoteCopy(body)
            }
        }
        is MdBlock.Body -> {
            // Ordinary paragraphs need neither an inline-content map nor a full
            // paragraph span. Keep the annotated path for links, styles and fades.
            val prose = if (fadeMs == 0) block.plainProse() else null
            if (prose != null) {
                BasicText(prose, Modifier.fillMaxWidth(), style = markdownStyle(ink, size, false, TextAlign.Start))
                return
            }
            val pieces = remember(links.cwd, block) { mdPieces(block.runs, links.cwd) }
            val font = size * when (block.heading) {
                1 -> 1.35f
                2 -> 1.22f
                3 -> 1.12f
                else -> 1f
            }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                pieces.forEach { piece ->
                    when (piece) {
                        is MdPiece.Line -> MarkdownLine(links.open, piece, font, block.heading > 0,
                            fadeMs = fadeMs, newBlock = newBlock)
                        is MdPiece.Formula -> RichSpecial(piece.tex, "math", font, false)
                        is MdPiece.Preview -> key(piece.target) { preview(piece) }
                    }
                }
            }
        }
    }
}

internal fun MdBlock.Body.plainProse(): String? {
    if (heading != 0) return null
    val run = runs.singleOrNull() ?: return null
    if (run.url != null || run.bold || run.italic || run.strike || run.mark || run.code ||
        run.image || run.math || run.display || run.text.isBlank()) return null
    return run.text
}

private fun markdownStyle(foreground: Color, size: Float, title: Boolean, alignment: TextAlign) = TextStyle(
    color = foreground,
    fontSize = size.sp,
    lineHeight = (size * if (title) 1.36f else 1.54f).sp,
    fontWeight = if (title) FontWeight.SemiBold else FontWeight.Normal,
    textAlign = alignment,
)

@Immutable
internal sealed interface MdPiece {
    data class Line(val parts: List<Pair<MdRun, RichTarget?>>) : MdPiece
    data class Formula(val tex: String) : MdPiece
    data class Preview(val target: RichTarget, val label: String) : MdPiece
}

internal fun mdPieces(runs: List<MdRun>, cwd: String, cell: Boolean = false): List<MdPiece> {
    val run = runs.singleOrNull()
    if (run != null && run.url == null && !run.display) {
        return if (run.text.isBlank()) emptyList() else listOf(MdPiece.Line(listOf(run to null)))
    }
    return resolvePieces(runs, cwd, cell)
}

private fun resolvePieces(runs: List<MdRun>, cwd: String, cell: Boolean): List<MdPiece> = buildList {
    val parts = mutableListOf<Pair<MdRun, RichTarget?>>()
    fun flush() {
        if (parts.any { it.first.text.isNotBlank() }) add(MdPiece.Line(parts.toList()))
        parts.clear()
    }
    var index = 0
    while (index < runs.size) {
        val run = runs[index++]
        val target = run.url?.let { resolveRichTarget(it, cwd, run.explicit) }
            ?.takeUnless { it.kind == RichKind.BLOCKED }
        val media = when (target?.kind) {
            RichKind.IMAGE, RichKind.VIDEO, RichKind.AUDIO, RichKind.PDF -> target
            RichKind.FILE, RichKind.WEB -> if (run.image) target.copy(kind = RichKind.IMAGE) else null
            else -> null
        }
        when {
            !cell && run.display -> {
                flush()
                add(MdPiece.Formula(run.text))
            }
            !cell && media != null && !run.code && run.explicit -> {
                flush()
                // A single link label can contain multiple emphasis spans. Render its preview once.
                val label = buildString {
                    append(run.text)
                    while (run.linkStart >= 0 && index < runs.size &&
                        runs[index].linkStart == run.linkStart && runs[index].url == run.url
                    ) append(runs[index++].text)
                }
                add(MdPiece.Preview(media, label))
            }
            else -> parts.add(run to target)
        }
    }
    flush()
}

@Composable
internal fun RichInline(links: MarkdownLinks, text: String, size: Float, alignment: TextAlign) {
    val cache = LocalTranscriptMarkdown.current?.richBlocks
    val line = remember(cache, text, links.cwd, links.document) {
        when {
            links.document != null -> mdPieces(
                markdownFileRuns(mdCell(text), links.document), links.cwd, cell = true,
            ).firstOrNull() as? MdPiece.Line
            cache == null -> markdownCellLine(text, links.cwd)
            else -> cache.cell(text, links.cwd)
        }
    }
    if (line != null) MarkdownLine(links.open, line, size, false, alignment)
}

private fun MdRun.span(size: Float, foreground: Color, linkColor: Color) = SpanStyle(
    fontWeight = if (bold) FontWeight.Bold else null,
    fontStyle = if (italic) FontStyle.Italic else null,
    fontFamily = if (code) FontFamily.Monospace else null,
    fontSize = (if (code) size * .91f else size).sp,
    textDecoration = if (strike) TextDecoration.LineThrough else null,
    background = when {
        code -> foreground.copy(alpha = .085f)
        mark -> linkColor.copy(alpha = .19f)
        else -> Color.Unspecified
    },
)

// Retain the original string instead of copying it through an AnnotatedString.Builder.
internal fun singleMarkdownText(run: MdRun, size: Float, foreground: Color, linkColor: Color) =
    AnnotatedString(run.text, spanStyles = listOf(
        AnnotatedString.Range(run.span(size, foreground, linkColor), 0, run.text.length)
    ))

@Composable
private fun MarkdownLine(
    openLink: (RichTarget) -> Unit,
    line: MdPiece.Line,
    size: Float,
    title: Boolean,
    alignment: TextAlign = TextAlign.Start,
    fadeMs: Int = 0,
    newBlock: Boolean = false,
) {
    val foreground = ink
    val linkColor = accent
    val inline: Map<String, InlineTextContent> = if (line.parts.none { it.first.math }) emptyMap() else {
        val content = mutableMapOf<String, InlineTextContent>()
        line.parts.forEachIndexed { index, (run, _) ->
            if (run.math) key(index, run.text) {
                richInlineMath(run.text, size)?.let { content[index.toString()] = it }
            }
        }
        content
    }
    val value = remember(openLink, line, size, foreground, linkColor, inline.keys) {
        val part = line.parts.singleOrNull()
        if (part != null && part.second == null && !part.first.math) {
            return@remember singleMarkdownText(part.first, size, foreground, linkColor)
        }
        buildAnnotatedString {
            line.parts.forEachIndexed { index, (run, target) ->
                withStyle(run.span(size, foreground, linkColor)) {
                    val id = if (run.math || target != null) index.toString() else ""
                    when {
                        id in inline -> appendInlineContent(id, run.text)
                        target == null -> append(run.text)
                        else -> withLink(
                            LinkAnnotation.Clickable(
                                tag = id,
                                styles = TextLinkStyles(
                                    style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
                                    pressedStyle = SpanStyle(background = linkColor.copy(alpha = .17f)),
                                ),
                                linkInteractionListener = { openLink(target) },
                            )
                        ) { append(run.text) }
                    }
                }
            }
        }
    }
    val fade = rememberStreamFade(value.text, fadeMs, newBlock)
    BasicText(
        text = value,
        modifier = Modifier.fillMaxWidth().then(if (title) Modifier.semantics { heading() } else Modifier)
            .then(fade?.modifier ?: Modifier),
        onTextLayout = fade?.onLayout,
        inlineContent = inline,
        style = markdownStyle(foreground, size, title, alignment),
    )
}
