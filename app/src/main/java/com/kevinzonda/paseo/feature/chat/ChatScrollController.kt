package com.kevinzonda.paseo.feature.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.Page
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.design.PaseoMotion
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.navigation.LocalPageActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

// Restoring a position or inserting a row can change canScrollBackward without a scroll.
// Only a real scroll, an explicit jump or a settled pin changes follow mode.
internal class ChatFollowState(initial: Boolean) {
    var following by mutableStateOf(initial)
        private set
    private var moved = false

    fun placed(atEnd: Boolean) {
        following = atEnd
    }

    fun onScroll(moving: Boolean, atEnd: Boolean, active: Boolean): Boolean {
        if (moving) moved = true
        if (!moved) return false
        following = atEnd
        if (moving || !active) return false
        moved = false
        return true
    }

    fun followEcho(moving: Boolean, restoring: Boolean, jumping: Boolean): Boolean {
        if (following || moving || restoring || jumping) return false
        following = true
        return true
    }

    companion object {
        val saver = Saver<ChatFollowState, Boolean>(save = { it.following }, restore = { ChatFollowState(it) })
    }
}

// In the reversed list, higher indices are older. Wait for the new page to be
// measured before checking the edge again, especially after a fast response.
@Composable
internal fun PrefetchOlderMessages(
    list: LazyListState,
    itemCount: Int,
    before: Long,
    load: () -> Unit,
) {
    val request by rememberUpdatedState(load)
    LaunchedEffect(list, itemCount, before) {
        snapshotFlow {
            val layout = list.layoutInfo
            if (layout.totalItemsCount != itemCount || layout.viewportSize.height == 0) return@snapshotFlow false
            // A page of filtered tool calls may not produce any visible rows.
            val oldest = layout.visibleItemsInfo.lastOrNull()?.index ?: return@snapshotFlow itemCount == 0
            itemCount - 1 - oldest <= 3 &&
                // Don't page at the newest message unless the viewport still needs filling.
                (list.canScrollBackward || !list.canScrollForward)
        }.first { it }
        request()
    }
}

// A controller belongs to the mounted conversation, including across socket reconnects.
// Remember only follow mode across recreation. Paragraph offsets live in the model.
internal class ChatScrollController(
    val list: LazyListState,
    private val model: PaseoModel,
    private val agentId: String,
    private val follow: ChatFollowState,
) {
    private val origin = model.active?.uid
    private val current get() = origin == model.active?.uid && agentId == model.agentId
    private var resume by mutableStateOf(model.readingSpot(agentId))
    private val pendingSpot get() = model.restoreSpot ?: resume
    private val restoring get() = pendingSpot != null
    private val jumping get() = model.jumpTo.isNotEmpty()

    val reading = StreamReading()
    private var imageAnchors = emptyMap<String, String>()
    val bottom by derivedStateOf { !list.canScrollBackward }
    var highlight by mutableStateOf("")
        private set

    fun dispose() {
        if (current) model.chatPosition = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
    }

    private fun save(atEnd: Boolean) {
        if (!current || model.page != Page.Chat || restoring) return
        if (atEnd) model.savePosition(agentId, null)
        else reading.capture(list) { id ->
            id in imageAnchors || id.startsWith("turn-summary:") || model.entries.any { it.id == id }
        }?.let { model.savePosition(agentId, it.copy(row = imageAnchors[it.row] ?: it.row)) }
    }

    fun imageStarted() {
        if (follow.followEcho(list.isScrollInProgress, restoring, jumping)) {
            save(true)
            list.requestScrollToItem(0)
        }
    }

    fun onPlaced() {
        follow.placed(bottom)
        save(bottom)
    }

    suspend fun jumpToBottom(motion: Boolean) {
        if (motion) list.animateScrollToItem(0) else list.scrollToItem(0)
        follow.placed(true)
        save(true)
    }

    suspend fun observeScrolling() {
        snapshotFlow { list.isScrollInProgress to bottom }.collect { (moving, atEnd) ->
            if (!current || restoring) return@collect
            if (follow.onScroll(moving, atEnd, model.page == Page.Chat)) save(atEnd)
        }
    }

    suspend fun observeWidth() {
        var width = 0
        snapshotFlow { list.layoutInfo.viewportSize.width }.collectLatest { next ->
            val previousWidth = width
            width = next
            if (previousWidth == 0 || next == 0) return@collectLatest
            // Let an animated drawer finish resizing before measuring the anchor.
            delay(100)
            if (current && !follow.following && !restoring && !list.isScrollInProgress && !jumping)
                resume = model.readingSpot(agentId)
        }
    }

    @Composable
    fun TrackPosition(rows: List<StreamRow>, turns: TurnExpansion, leadingItems: Int, running: Boolean) {
        val anchors = remember(rows) {
            rows.filter { it.imageKey != null && it.imageSend?.echoed != false }.associate { it.listKey to it.id }
        }
        SideEffect { imageAnchors = anchors }
        val spot = pendingSpot
        if (LocalPageActive.current && current && model.page == Page.Chat && model.daemon != null &&
            model.older && !model.loading && !model.paging && !model.pagingFailed &&
            (!restoring || rows.isEmpty()) && !jumping
        ) {
            model.timelineBefore?.let { cursor ->
                PrefetchOlderMessages(list, rows.size + leadingItems, cursor) {
                    if (current && model.page == Page.Chat && model.timelineBefore == cursor)
                        model.more(inlineErrors = true)
                }
            }
        }
        LaunchedEffect(spot, rows.size, leadingItems, turns.keys) {
            if (!current || spot == null || rows.isEmpty()) return@LaunchedEffect
            val index = rows.indexOfFirst { it.containsId(spot.row) }
            if (index >= 0 && !jumping) {
                follow.placed(false)
                val row = rows[index]
                if (turns.reveal(row, spot.row)) return@LaunchedEffect
                // A freshly composed list may still have the empty placeholder's item count.
                snapshotFlow { list.layoutInfo.totalItemsCount }.first { it >= rows.size + leadingItems }
                reading.restore(list, index + leadingItems, spot.copy(row = row.listKey), row.type == "assistant_message")
                follow.placed(false)
            }
            resume = null
            if (current && model.restoreSpot == spot) model.restoreSpot = null
        }

        LaunchedEffect(rows.firstOrNull()?.listKey, running, leadingItems) {
            if (follow.following && !restoring && !list.isScrollInProgress && rows.isNotEmpty())
                list.requestScrollToItem(0)
        }
    }

    @Composable
    fun rememberSearchHit(
        rows: List<StreamRow>,
        turns: TurnExpansion,
        inspector: ToolInspector,
        leadingItems: Int,
    ): ReasoningHit? {
        var match by remember(model.page) { mutableStateOf<ReasoningHit?>(null) }
        val target = model.jumpTo
        LaunchedEffect(target, turns.keys) {
            if (!current || target.isEmpty() || model.jumpTo != target) return@LaunchedEffect
            highlight = target
            val index = rows.indexOfFirst { it.containsId(target) }
            if (index >= 0) {
                follow.placed(false)
                if (turns.reveal(rows[index], target)) return@LaunchedEffect
                list.scrollToItem(index + leadingItems)
                if (!current || model.jumpTo != target) return@LaunchedEffect
                match = model.jumpMatch?.let(::ReasoningHit)
                inspector.reveal(rows, target)
            }
            model.jumpMatch = null
            model.jumpTo = ""
        }
        return match
    }

    // One tail insertion after hydration. Never animate history, lazy-item reentry,
    // streamed updates to an existing row or replay after a socket change.
    @Composable
    fun rememberArrival(rows: List<StreamRow>): Animatable<Float, AnimationVector1D>? {
        val ready = model.daemon != null && !model.loading && !restoring && LocalPageActive.current
        val previous = remember(model.daemon) { object { var tail: String? = null } }
        val motion = LocalMotion.current
        val tail = rows.firstOrNull()?.listKey.orEmpty()
        var arrival by remember(tail, previous, ready, motion) {
            val appended = previous.tail != null && rows.getOrNull(1)?.listKey.orEmpty() == previous.tail
            mutableStateOf(
                if (motion && ready && follow.following && appended && tail.isNotEmpty() &&
                    !list.isScrollInProgress && !jumping) Animatable(0f)
                else null
            )
        }
        SideEffect { previous.tail = if (ready) tail else null }
        LaunchedEffect(arrival) {
            arrival?.animateTo(1f, tween(PaseoMotion.Move))
            arrival = null
        }
        return arrival
    }

    @Composable
    fun rememberHeaderProgress(): State<Float> {
        val distance = with(LocalDensity.current) { 40.dp.toPx() }
        return remember(list, distance) {
            derivedStateOf {
                val layout = list.layoutInfo
                val first = layout.visibleItemsInfo.lastOrNull()
                when {
                    first == null || !list.canScrollForward -> 0f
                    first.index < layout.totalItemsCount - 1 -> 1f
                    else -> ((first.offset + first.size -
                        (layout.viewportEndOffset - layout.afterContentPadding)) / distance).coerceIn(0f, 1f)
                }
            }
        }
    }

    @Composable
    fun rememberPendingSend(entries: List<Entry>, pending: MutableState<SentMessage?>): SentMessage? {
        val sent = pending.value
        val received = sent?.visibleIn(entries) == true
        LaunchedEffect(sent, received) {
            if (sent == null) return@LaunchedEffect
            if (received) {
                pending.value = null
                if (follow.followEcho(list.isScrollInProgress, restoring, jumping)) {
                    save(true)
                    list.requestScrollToItem(0)
                }
                return@LaunchedEffect
            }
            // A lost echo or an intervening drag must not pull a reader back.
            withTimeoutOrNull(1000) { list.interactionSource.interactions.first { it is DragInteraction.Start } }
            if (pending.value === sent) pending.value = null
        }
        return if (received) null else sent
    }
}

@Composable
internal fun rememberChatScrollController(model: PaseoModel, agentId: String): ChatScrollController {
    val list = rememberLazyListState(model.chatPosition.first, model.chatPosition.second)
    val follow = rememberSaveable(saver = ChatFollowState.saver) {
        ChatFollowState(list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0)
    }
    val scroll = remember(list, model, agentId) { ChatScrollController(list, model, agentId, follow) }
    DisposableEffect(scroll) { onDispose { scroll.dispose() } }
    LaunchedEffect(scroll) { scroll.observeWidth() }
    LaunchedEffect(scroll) { scroll.observeScrolling() }
    return scroll
}
