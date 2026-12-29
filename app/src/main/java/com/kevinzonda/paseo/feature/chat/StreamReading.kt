package com.kevinzonda.paseo.feature.chat

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import com.kevinzonda.paseo.core.storage.ReadingSpot
import kotlinx.coroutines.flow.first

// In a reverse list, offset zero is at the composer. Keep the first unobscured
// paragraph stable even if the window height or the preceding line wraps change.
private val LazyListLayoutInfo.readingHeight get() = viewportEndOffset - afterContentPadding

internal class StreamReading {
    // Only mounted Markdown rows register their laid-out block positions.
    val blocks = mutableStateMapOf<String, IntArray>()
    val windows = mutableStateMapOf<String, () -> Boolean>()

    fun capture(list: LazyListState, isMessage: (String) -> Boolean): ReadingSpot? {
        val info = list.layoutInfo
        val row = info.visibleItemsInfo.lastOrNull {
            it.offset < info.readingHeight && (it.key as? String)?.let(isMessage) == true
        } ?: return null
        val id = row.key as String
        val top = row.size + row.offset - info.readingHeight
        val starts = blocks[id]
        val block = starts?.indexOfLast { it <= top } ?: -1
        return ReadingSpot(id, (-row.offset).coerceAtLeast(0), top - (starts?.getOrNull(block) ?: 0), block)
    }

    suspend fun restore(list: LazyListState, index: Int, spot: ReadingSpot, markdown: Boolean) {
        if (spot.top == null) {
            list.scrollToItem(index, spot.offset)
            return
        }
        // Compose the target first. Applying a deep offset to the skeleton clamps
        // it before Markdown is measured, losing up to a full viewport on return.
        if (list.layoutInfo.visibleItemsInfo.none { it.key == spot.row }) list.scrollToItem(index)
        if (markdown) snapshotFlow {
            blocks.containsKey(spot.row) || list.isScrollInProgress ||
                list.layoutInfo.visibleItemsInfo.none { it.key == spot.row }
        }.first { it }
        if (list.isScrollInProgress) return
        // A deep jump into a windowed reply first uses estimates. Once the target
        // paragraphs are measured, correct their offset against the new width.
        // Stop on a real gesture, a clamped list edge, or a disappearing row.
        repeat(3) {
            val info = list.layoutInfo
            val item = info.visibleItemsInfo.firstOrNull { it.key == spot.row } ?: return
            val before = blocks[spot.row]?.getOrNull(spot.block) ?: 0
            val offset = item.size - before - spot.top - info.readingHeight
            if (item.offset == -offset) return
            list.scrollToItem(item.index, offset)
            if (windows[spot.row] == null) return
            snapshotFlow {
                windows[spot.row]?.invoke() != false || list.isScrollInProgress ||
                    list.layoutInfo.visibleItemsInfo.none { it.key == spot.row }
            }.first { it }
            if (list.isScrollInProgress) return
        }
    }
}

internal val LocalStreamReading = staticCompositionLocalOf<StreamReading?> { null }
