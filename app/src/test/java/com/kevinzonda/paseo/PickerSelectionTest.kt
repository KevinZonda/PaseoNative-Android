package com.kevinzonda.paseo

import androidx.compose.runtime.saveable.SaverScope
import com.kevinzonda.paseo.feature.composer.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PickerSelectionTest {
    @Test fun restoredSelectionHonorsOptOutAndReselectsInOrder() {
        val selection = PickerSelection()
        selection.add(listOf("a", "b"), 2)
        selection.deselect("a")
        val saved = with(PickerSelection.Saver) { SaverScope { true }.save(selection) }
        val restored = checkNotNull(PickerSelection.Saver.restore(checkNotNull(saved)))
        assertEquals(listOf("b"), restored.confirmation("a", 2))
        assertEquals(listOf("b", "c"), restored.confirmation("c", 2))
        restored.add(listOf("a"), 2)
        assertTrue(restored.deselected.isEmpty())
        assertEquals(listOf("b", "a"), restored.confirmation("a", 2))
    }

    @Test fun overLimitPreviewAndExternalBatchLeaveSelectionIntact() {
        val selection = PickerSelection()
        selection.add(listOf("a", "b"), 2)
        selection.deselect("b")
        assertThrows(IllegalArgumentException::class.java) { selection.confirmation("c", 1) }
        assertThrows(IllegalArgumentException::class.java) { selection.add(listOf("b", "c"), 2) }
        assertEquals(listOf("a"), selection.selected)
        assertEquals(listOf("b"), selection.deselected)
    }

    @Test fun lostEditCannotFallBackToOriginalPixels() {
        val selection = PickerSelection()
        selection.add(listOf("a", "b"), 2)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { loadPickerEdits(selection.selected, listOf("a"), emptyMap(), emptyList()) }
        }
        selection.removeLostEdits(listOf("a"))
        assertEquals(listOf("b"), selection.confirmation(null, 2))
    }

    @Test fun cancellingBeforeDispatchReleasesThePicker() = runBlocking {
        val importer = PickerImport()
        importer.start(this, {}) { fail("Cancelled before dispatch") }
        importer.cancel()
        yield()
        assertFalse(importer.working)
    }

    @Test fun importIsExclusiveAndCancellationAllowsRetry() = runBlocking {
        val importer = PickerImport()
        val notices = mutableListOf<String?>()
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        importer.start(this, { notices.add(it) }) {
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }
        started.await()
        assertTrue(importer.working)
        importer.start(this, { notices.add(it) }) { fail("Duplicate import") }
        importer.cancel()
        stopped.await()
        assertFalse(importer.working)
        assertEquals(listOf<String?>(null), notices)
        importer.start(this, { notices.add(it) }) { throw IllegalArgumentException("retry") }
        yield()
        assertFalse(importer.working)
        assertEquals("retry", notices.last())
    }
}
