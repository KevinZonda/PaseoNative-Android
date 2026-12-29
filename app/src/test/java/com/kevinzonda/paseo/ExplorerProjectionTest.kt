package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.protocol.ExplorerEntry
import com.kevinzonda.paseo.feature.files.*
import org.junit.Assert.*
import org.junit.Test

class ExplorerProjectionTest {
    private val snapshot = ExplorerSnapshot()
    private val tree = WorkspaceTree(null, "/repo", snapshot)
    private val position = ExplorerPosition()

    private fun file(path: String, size: Long = 1) = ExplorerEntry(path, false, size, "")

    @Test
    fun expandingAndReplacingASiblingKeepsUnchangedRows() {
        snapshot.folders["."] = FolderResult(listOf("a", "b").map { ExplorerEntry(it, true, 0, "") })
        snapshot.folders["a"] = FolderResult(listOf(file("a/file")))
        snapshot.folders["b"] = FolderResult(listOf(file("b/file")))
        position.toggle("a")
        val initial = tree.visibleRows(position)
        position.toggle("b")
        val expanded = tree.visibleRows(position)
        assertEquals(listOf("a", "a/file", "b", "b/file"), expanded.map { it.key })
        assertEquals(listOf(0, 1, 0, 1), expanded.map { it.depth })
        initial.forEachIndexed { i, row -> assertSame(row, expanded[i]) }

        snapshot.folders["b"] = FolderResult(listOf(file("b/file", 10)))
        val updated = tree.visibleRows(position)
        assertSame(expanded[1], updated[1])
        assertEquals(10L, (updated.last() as TreeRow.Item).entry.size)
        position.toggle("b")
        assertEquals(initial, tree.visibleRows(position))
        position.toggle("b")
        assertSame(updated.last(), tree.visibleRows(position).last())
    }

    @Test
    fun changingOrderOrVisibilityInvalidatesTheProjection() {
        snapshot.folders["."] = FolderResult(listOf(file("a", 3), file(".hidden", 2), file("b")))
        fun keys() = tree.visibleRows(position).map { it.key }
        assertEquals(listOf("a", "b"), keys())
        position.sort = ExplorerSort.Size
        assertEquals(listOf("b", "a"), keys())
        position.hidden = true
        assertEquals(listOf("b", ".hidden", "a"), keys())
        position.descending = true
        assertEquals(listOf("a", ".hidden", "b"), keys())
        snapshot.folders["."] = FolderResult(error = "unavailable")
        val status = tree.visibleRows(position).single() as TreeRow.Status
        assertTrue(status.retry)
        assertEquals("unavailable", status.message)
    }
}
