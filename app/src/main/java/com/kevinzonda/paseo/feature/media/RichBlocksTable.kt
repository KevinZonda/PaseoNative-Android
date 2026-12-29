package com.kevinzonda.paseo.feature.media

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.design.accent
import com.kevinzonda.paseo.design.ink
import com.kevinzonda.paseo.design.muted
import com.kevinzonda.paseo.design.palette
import com.kevinzonda.paseo.displayCount
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.keepPanelStill
import kotlinx.coroutines.*

private const val TABLE_INLINE = 20
private val cellPadding = Modifier.padding(horizontal = 11.dp, vertical = 10.dp)

@Composable
private fun rememberDisplayTable(source: String): DisplayTable? {
    val cache = LocalTranscriptMarkdown.current?.richBlocks
    // Keep the synchronous path for small tables so they have a real height on
    // their first frame. A cached large table can also be laid out immediately.
    var result by remember(source, cache) {
        val initial = cache?.table(source) ?: if (source.length <= 16384)
            DisplayTable.parse(source).also { cache?.storeTable(source, it) } else null
        mutableStateOf(initial)
    }
    if (result == null) LaunchedEffect(source, cache) {
        delay(90)
        result = cache?.table(source) ?: withContext(blockWorkers) {
            DisplayTable.parse(source)
        }.also { cache?.storeTable(source, it) }
    }
    return result
}

@Composable
internal fun RichTable(links: MarkdownLinks, source: String, size: Float) {
    val font = (size * .91f).coerceIn(12f, 24f)
    var expanded by rememberSaveable { mutableStateOf(false) }
    var pin by rememberSaveable { mutableStateOf(true) }
    var formats by remember { mutableStateOf(false) }
    val copy = rememberBlockCopy(source)
    val display = rememberDisplayTable(source)
    val table = display?.table
    if (display != null && table == null) {
        // Preserve oversized or malformed data without forcing huge rows through the UI thread.
        RichCodeBlock(source, "markdown", false, size)
        return
    }
    BlockPanel(
        ui("表格"),
        cachePreview = !expanded && !formats && table != null &&
            LocalTranscriptMarkdown.current != null,
        actions = {
            if ((table?.columns?.size ?: 0) > 1) BlockButton(BlockGlyph.Pin, pin) { pin = !pin }
            BlockCopyButton(copy, active = formats) { formats = !formats }
        },
    ) { full, open, viewport ->
        if (formats)
            Row(
                Modifier.fillMaxWidth()
                    .keepPanelStill().horizontalScroll(rememberScrollState())
                    .padding(horizontal = 4.dp)
            ) {
                for (format in BlockCopyFormat.entries) {
                    BlockLabel(
                        ui("复制 {0}", format.name),
                        Modifier.clickable(role = Role.Button) {
                                copy(format)
                                formats = false
                            }
                            .padding(horizontal = 12.dp, vertical = 14.dp),
                        accent,
                    )
                }
            }
        if (table == null) {
            BlockLabel(ui("正在排列表格…"), Modifier.padding(14.dp))
            return@BlockPanel
        }
        val shown =
            if (full) table.rowCount
            else minOf(table.rowCount, if (expanded) TABLE_INLINE else TABLE_PREVIEW)
        Box(if (full) Modifier.weight(1f).fillMaxWidth() else Modifier.fillMaxWidth()) {
            val density = LocalDensity.current
            // Limit even ultrawide spreadsheets to a safe Compose measurement range.
            val pageSize = with(density) { (12000 / 260.dp.toPx()).toInt().coerceIn(2, 12) }
            val pageCount = maxOf(1, (table.columns.size - 1 + pageSize - 2) / (pageSize - 1))
            var page by rememberSaveable { mutableIntStateOf(0) }
            val current = page.coerceIn(0, pageCount - 1)
            val indexes =
                remember(table, pageSize, current) {
                    val start = 1 + current * (pageSize - 1)
                    listOf(0) + (start until minOf(start + pageSize - 1, table.columns.size))
                }
            val widths =
                remember(table, indexes, font, viewport, density) {
                    val unit = with(density) { (font * .56f).sp.toDp() }
                    val ideal = indexes.map { col ->
                        val chars = display.columnUnits[col]
                        val cap =
                            if (col == 0 && indexes.size > 1)
                                minOf(260.dp, maxOf(76.dp, viewport * .42f))
                            else 260.dp
                        (unit * chars + 24.dp).coerceIn(72.dp, cap)
                    }
                    val extra = maxOf(0.dp, viewport - ideal.fold(0.dp, Dp::plus))
                    ideal.map { it + extra / indexes.size }
                }
            val width = widths.fold(0.dp, Dp::plus)
            val overflow = with(density) { width.roundToPx() > viewport.roundToPx() }
            val scroll = if (overflow) key(current) { rememberScrollState() } else null
            val pinned = pin && viewport >= 180.dp
            val foreground = ink
            val surface = palette.surface
            val rule = foreground.copy(alpha = .10f)
            val styles = remember(table, indexes, font, foreground) {
                indexes.map { col ->
                    TextStyle(
                        color = foreground,
                        fontSize = font.sp,
                        lineHeight = (font * 1.43f).sp,
                        textAlign = table.columns[col],
                        fontWeight = FontWeight.Normal,
                    )
                }
            }
            val columnModifiers = remember(widths) { widths.map { Modifier.width(it) } }
            @Composable
            fun TableRow(index: Int) {
                val values = remember(display, index) { display.row(index) }
                val background =
                    foreground.copy(
                            alpha =
                                when {
                                    index == 0 -> .075f
                                    index % 2 == 0 -> .026f
                                    else -> .0f
                                }
                        )
                        .compositeOver(surface)
                Row(
                    Modifier.fillMaxWidth().clipToBounds().background(background).drawBehind {
                        drawLine(
                            rule,
                            Offset(0f, this.size.height),
                            Offset(this.size.width, this.size.height),
                            2f,
                        )
                    }
                ) {
                    indexes.forEachIndexed { slot, col ->
                        // Clipped stripe covers the tallest sibling. No intrinsic measurement of
                        // subcomposed links or duplicate interactive copies of the frozen cells.
                        val freeze =
                            if (slot != 0 || !pinned || scroll == null) Modifier
                            else
                                Modifier.zIndex(1f)
                                    .graphicsLayer { translationX = scroll.value.toFloat() }
                                    .drawBehind {
                                        drawRect(background, size = Size(this.size.width, 16384f))
                                        drawRect(
                                            rule,
                                            Offset(this.size.width - 1f, 0f),
                                            Size(1f, 16384f),
                                        )
                                    }
                        BlockCell(
                            links,
                            values[col],
                            font,
                            styles[slot],
                            index == 0,
                            full,
                            columnModifiers[slot].then(freeze),
                        )
                    }
                }
            }
            Column {
                if (pageCount > 1)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        BlockLabel(
                            ui("前一组"),
                            Modifier.clickable(enabled = current > 0, role = Role.Button) {
                                    page = current - 1
                                }
                                .padding(12.dp),
                            if (current > 0) accent else muted,
                        )
                        BlockLabel(ui("列组 {0} / {1}", displayCount(current + 1), displayCount(pageCount)), Modifier.weight(1f))
                        BlockLabel(
                            ui("后一组"),
                            Modifier.clickable(
                                    enabled = current < pageCount - 1,
                                    role = Role.Button,
                                ) {
                                    page = current + 1
                                }
                                .padding(12.dp),
                            if (current < pageCount - 1) accent else muted,
                        )
                    }
                val panel = Modifier.keepPanelStill()
                val layout = if (scroll != null) panel.horizontalScroll(scroll).width(width)
                    else panel.fillMaxWidth()
                if (full)
                    LazyColumn(layout.fillMaxHeight()) {
                        if (display.row(0).any { it.length > 100 }) item { TableRow(0) }
                        else stickyHeader { TableRow(0) }
                        items(shown - 1) { TableRow(it + 1) }
                    }
                else Column(layout) { repeat(shown) { TableRow(it) } }
            }
        }
        if (!full && table.rowCount > TABLE_PREVIEW) {
            BlockFooter(
                when {
                    table.rowCount > TABLE_INLINE -> ui("全屏查看 {0} 行数据", displayCount(table.rowCount - 1))
                    expanded -> ui("收起表格")
                    else -> ui("展开全部 {0} 行数据", displayCount(table.rowCount - 1))
                }
            ) {
                if (table.rowCount > TABLE_INLINE) open() else expanded = !expanded
            }
        }
    }
}

@Composable
private fun BlockCell(
    links: MarkdownLinks,
    value: String,
    font: Float,
    style: TextStyle,
    header: Boolean,
    full: Boolean,
    modifier: Modifier,
) {
    val limit = if (full) 2048 else 320
    val short =
        if (value.length <= limit) value
        else value.take(limit).trimEnd { it.isHighSurrogate() } + "…"
    val rich = value.length <= limit &&
        (short.any { it in "*~_[\u0060]\$\\" } || short.contains("http"))
    val align = style.textAlign
    val cell = modifier.then(if (header) Modifier.semantics { heading() } else Modifier).then(cellPadding)
    if (!rich) {
        // Keep the text's natural bounds for selection and RTL alignment without
        // composing a second layout node for every plain data cell.
        val horizontal = when (align) {
            TextAlign.Right -> Alignment.End
            TextAlign.Center -> Alignment.CenterHorizontally
            else -> Alignment.Start
        }
        BasicText(
            short,
            cell.wrapContentWidth(horizontal),
            style = if (header) style.copy(fontWeight = FontWeight.SemiBold) else style,
        )
        return
    }
    Box(
        cell,
        contentAlignment = when (align) {
            TextAlign.Right -> Alignment.TopEnd
            TextAlign.Center -> Alignment.TopCenter
            else -> Alignment.TopStart
        },
    ) {
        RichInline(links, short, font, align)
    }
}
