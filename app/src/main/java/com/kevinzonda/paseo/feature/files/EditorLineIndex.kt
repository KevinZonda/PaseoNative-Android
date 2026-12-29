package com.kevinzonda.paseo.feature.files

// UTF-16 offsets match TextFieldState and TextLayoutResult. Pages describe logical
// lines, independent of the reader's 1024-character splits and the editor's soft wraps.
internal class EditorLineIndex(val text: String, previous: EditorLineIndex? = null) {
    internal class Page(val offset: Int, val firstRow: Int, val starts: IntArray)

    internal val pages: List<Page>
    val count: Int

    init {
        val old = previous?.pages.orEmpty()
        val before = previous?.text.orEmpty()
        val shift = text.length - before.length
        val next = ArrayList<Page>(old.size + 1)
        var start = 0
        var rows = 0
        var end = text.length
        var tail = old.size
        // Reuse complete prefix/suffix pages, including after insertions. Check the
        // preceding character because a CRLF can straddle a page boundary.
        while (next.size < tail && start + PAGE <= text.length) {
            val page = old[next.size]
            val limit = old.getOrNull(next.size + 1)?.offset ?: before.length
            if (limit - start != PAGE || !text.regionMatches(start, before, start, PAGE)) break
            next.add(page)
            start = limit
            rows += page.starts.size
        }
        while (tail > next.size) {
            val offset = old[tail - 1].offset
            val moved = offset + shift
            if (moved < start || moved <= 0 || offset == 0 ||
                (tail != old.size && end - moved < PAGE / 2) ||
                !text.regionMatches(moved - 1, before, offset - 1, end - moved + 1)) break
            tail--
            end = moved
        }
        // Only the edited region needs line scans. Merge small remnants on the
        // next edit so repeated insertions cannot accumulate tiny pages.
        if (text.isEmpty()) {
            next.add(Page(0, 0, intArrayOf(0)))
            rows++
        }
        while (start < end) {
            val limit = minOf(end, start + PAGE)
            var offsets = IntArray(32)
            var size = 0
            for (i in start until limit) {
                if (isStart(i)) {
                    if (size == offsets.size) offsets = offsets.copyOf(size * 2)
                    offsets[size++] = i - start
                }
            }
            next.add(Page(start, rows, offsets.copyOf(size)))
            rows += size
            start = limit
        }
        for (i in tail until old.size) {
            val page = old[i]
            next.add(Page(page.offset + shift, rows, page.starts))
            rows += page.starts.size
        }
        pages = next
        count = rows
    }

    fun rowForOffset(offset: Int): Int {
        val found = pages.binarySearch { it.offset.compareTo(offset) }
        val page = pages[if (found >= 0) found else (-found - 2).coerceAtLeast(0)]
        val line = page.starts.binarySearch(offset - page.offset)
        return (page.firstRow + if (line >= 0) line else -line - 2).coerceAtLeast(0)
    }

    fun isStart(offset: Int) = offset == 0 || offset in 1 until text.length &&
        (text[offset - 1] == '\n' || text[offset - 1] == '\r' && text[offset] != '\n')

    private companion object {
        const val PAGE = 4096
    }
}
