package com.kevinzonda.paseo.feature.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.design.PaseoMotion
import com.kevinzonda.paseo.feature.media.LocalTranscriptMarkdown
import com.kevinzonda.paseo.feature.media.TranscriptMarkdownCache
import com.kevinzonda.paseo.feature.subagent.Subagents
import com.kevinzonda.paseo.id
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal val LocalBeforeTurnReflow = staticCompositionLocalOf<() -> Unit> { {} }
internal val LocalSubagents = staticCompositionLocalOf<Subagents?> { null }

// Only the part of a turn that can appear on screen needs a height animation.
// A zero-height child in a lazy list would otherwise eagerly mount the whole turn.
internal class TurnReveal(val key: String, val height: Int, limit: Int, expanded: Boolean) {
    val progress = Animatable(if (expanded) 1f else 0f)
    val sizes = IntArray(limit)

    fun visibleHeight(index: Int, full: Int): Int {
        if (index >= sizes.size) return full
        sizes[index] = full
        val fraction = progress.value
        if (fraction >= 1f) return full
        // Reveal a single continuous window, rather than squashing individual rows.
        var above = 0
        var total = 0
        for (i in sizes.indices) {
            if (i < index) above += sizes[i]
            total += sizes[i]
        }
        return ((minOf(total, height) * fraction).roundToInt() - above).coerceIn(0, full)
    }
}

internal class TurnExpansion(initial: Set<String> = emptySet()) {
    var keys by mutableStateOf(initial)
        private set
    var reveal by mutableStateOf<TurnReveal?>(null)
        private set
    var closing by mutableStateOf<String?>(null)
        private set
    var beforeReflow: () -> Unit = {}

    fun reveal(row: StreamRow, target: String): Boolean {
        val summary = row.turnSummary ?: return false
        if ((summary.expanded && closing != summary.key) || target == row.id) return false
        finish()
        keys = keys + summary.key
        return true
    }

    fun start(key: String, expanded: Boolean, animation: TurnReveal?) {
        if (reveal?.key != key) finish()
        reveal = animation
        closing = if (expanded) null else key
        if (expanded) keys = keys + key
        if (animation == null) finish()
    }

    fun finish() {
        closing?.let { keys = keys - it }
        closing = null
        reveal = null
    }

    @Composable
    fun visibleRows(rows: List<StreamRow>): List<StreamRow> {
        val window = reveal ?: return rows
        return remember(rows, window) {
            rows.filterNot { it.parentTurn == window.key && it.turnIndex >= window.sizes.size }
        }
    }
}

@Composable
internal fun rememberTurnExpansion(owner: String, initial: Set<String> = emptySet()) = rememberSaveable(
    owner,
    saver = listSaver<TurnExpansion, String>(
        save = { state -> state.keys.filterNot { it == state.closing } },
        restore = { TurnExpansion(it.toSet()) },
    ),
) { TurnExpansion(initial) }

private class TurnAnchor(
    val id: String,
    val offset: Int,
    val tail: String?,
    val leading: Int,
    layout: LazyListLayoutInfo,
) {
    var index = -1
    var active = true
    private val viewport = layout.viewportSize
    private val before = layout.beforeContentPadding
    private val after = layout.afterContentPadding

    fun sameViewport(info: LazyListLayoutInfo) = viewport == info.viewportSize &&
        before == info.beforeContentPadding && after == info.afterContentPadding
}

@Composable
internal fun rememberTurnToggle(
    list: LazyListState,
    turns: TurnExpansion,
    rows: List<StreamRow>,
    leadingItems: Int = 0,
    onPlaced: () -> Unit,
): (StreamRow) -> Unit {
    val motion = LocalMotion.current
    val minRow = with(LocalDensity.current) { 24.dp.roundToPx().coerceAtLeast(1) }
    val scope = rememberCoroutineScope()
    val placed by rememberUpdatedState(onPlaced)
    val tail = rows.firstOrNull()?.id
    var current by remember(list, turns) { mutableStateOf<TurnAnchor?>(null) }
    val anchor = current
    val window = turns.reveal
    val closing = turns.closing != null
    if (anchor != null) {
        val index = remember(rows, anchor) { rows.indexOfFirst { it.id == anchor.id } }
        val position = if (index < 0) -1 else index + leadingItems
        // Use the original offset for every remeasure, including the last frame when
        // the window is replaced by the full list. Never add frame-to-frame rounding.
        fun pin() {
            if (list.isScrollInProgress || !anchor.sameViewport(list.layoutInfo)) anchor.active = false
            if (anchor.active && anchor === current && anchor.index >= 0)
                list.requestScrollToItem(anchor.index, -anchor.offset)
        }
        SideEffect {
            if (position != anchor.index || leadingItems != anchor.leading || tail != anchor.tail)
                anchor.active = false
        }
        DisposableEffect(anchor, window, motion) {
            anchor.index = position
            val layout = list.layoutInfo
            pin()
            // A late parser result may resize a row after the last animation frame.
            // Keep the pin only while the user is still reading the same position.
            turns.beforeReflow = {
                if (anchor.active && list.layoutInfo.visibleItemsInfo.any {
                        it.key == anchor.id && it.index == anchor.index && it.offset == anchor.offset
                    }) pin()
            }
            val pending = if (window == null && anchor.index >= 0 && anchor.active) scope.launch {
                snapshotFlow { list.layoutInfo }.first { it !== layout }
                if (anchor.active && !list.isScrollInProgress) placed()
            } else null
            onDispose {
                pending?.cancel()
                turns.beforeReflow = {}
            }
        }
        LaunchedEffect(anchor) {
            snapshotFlow { list.isScrollInProgress }.first { it }
            anchor.active = false
        }
        if (window != null) LaunchedEffect(anchor, window, motion) {
            if (motion) window.progress.animateTo(
                if (closing) 0f else 1f,
                tween(if (closing) 200 else PaseoMotion.Resize),
            ) { pin() }
            if (current === anchor && turns.reveal === window) turns.finish()
        }
    }
    return remember(list, turns, motion, minRow, tail, leadingItems) {
        toggle@{ row ->
            val summary = row.turnSummary ?: return@toggle
            val info = list.layoutInfo
            val item = info.visibleItemsInfo.firstOrNull { it.key == row.id } ?: return@toggle
            val expanded = summary.key in turns.keys && summary.key != turns.closing
            val previous = turns.reveal?.takeIf { it.key == summary.key }
            val height = (item.offset - info.viewportStartOffset).coerceAtLeast(minRow)
            val animation = if (motion) previous ?: TurnReveal(
                summary.key, height, minOf(row.entries.size, height / minRow + 2), expanded,
            ) else null
            current = TurnAnchor(row.id, item.offset, tail, leadingItems, info)
            turns.start(summary.key, !expanded, animation)
        }
    }
}

internal fun LazyListScope.turnItems(
    rows: List<StreamRow>,
    turns: TurnExpansion,
    spacing: Dp,
    content: @Composable (StreamRow) -> Unit,
) {
    itemsIndexed(rows, key = { _, row -> row.listKey }, contentType = { _, row -> row.type }) { index, row ->
        val window = turns.reveal?.takeIf { it.key == row.parentTurn }
        val modifier = if (window == null) Modifier else Modifier.clipToBounds()
            .graphicsLayer { alpha = window.progress.value }
            .layout { measurable, constraints ->
                val body = measurable.measure(constraints)
                val height = window.visibleHeight(row.turnIndex, body.height)
                layout(body.width, height) { body.placeRelative(0, 0) }
            }
        // Include spacing in the animated height. Arrangement.spacedBy would still
        // insert a gap for each collapsed row, even at zero height.
        // Both transcripts are newest first. Keep adjacent launches in the same
        // turn visually together without merging their individual click targets.
        val compact = index > 0 && row.footer == null &&
            row.entries.singleOrNull()?.isLaunch == true &&
            rows[index - 1].entries.singleOrNull()?.isLaunch == true
        Column(modifier.padding(bottom = if (index == 0 || compact) 0.dp else spacing)) {
            CompositionLocalProvider(LocalBeforeTurnReflow provides remember(turns) { { turns.beforeReflow() } }) {
                val summary = row.turnSummary
                content(if (summary != null && turns.closing == summary.key)
                    row.copy(turnSummary = summary.copy(expanded = false)) else row)
            }
        }
    }
}

@Composable
internal fun ToolTranscriptBox(
    modifier: Modifier,
    rows: List<StreamRow>,
    connected: Boolean,
    inspector: ToolInspector,
    onSubagent: (Entry) -> Unit,
    subagents: Subagents,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit,
) {
    CompositionLocalProvider(
        LocalSubagents provides subagents,
        LocalTranscriptMarkdown provides remember(inspector) { TranscriptMarkdownCache() },
    ) {
        ToolInspectorHost(rows, connected, onSubagent, inspector) {
            TranscriptBox(modifier, contentAlignment, content)
        }
    }
}
