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
        val info = list.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.key == spot.row } ?: return
        val before = blocks[spot.row]?.getOrNull(spot.block) ?: 0
        list.scrollToItem(item.index, item.size - before - spot.top - info.readingHeight)
    }
}

internal val LocalStreamReading = staticCompositionLocalOf<StreamReading?> { null }
