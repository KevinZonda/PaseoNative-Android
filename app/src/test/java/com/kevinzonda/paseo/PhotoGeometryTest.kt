package com.kevinzonda.paseo

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.*
import org.junit.Test

class PhotoGeometryTest {
    private val full = Rect(0f, 0f, 640f, 480f)

    @Test fun cornersStayInBoundsAndPresetKeepsItsRatio() {
        val cropped = dragCrop(full, full, full.topLeft, Offset(120f, 160f), 25f, 0f)
        assertEquals(Rect(120f, 160f, 640f, 480f), cropped)
        val moved = dragCrop(full, cropped, cropped.center, Offset(-100f, -100f), 25f, 0f)
        assertEquals(Rect(0f, 0f, 520f, 320f), moved)
        val wide = dragCrop(full, moved, moved.bottomRight, Offset(800f, 420f), 25f, 16/9f)
        assertEquals(Rect(0f, 0f, 640f, 360f), wide)
        assertEquals(wide, dragCrop(full, wide, wide.bottomRight, Offset.Zero, 25f, 0f))
    }

    @Test fun inverseRotationMapsBackToTheSameImagePoint() {
        val point = Offset(64f, -162f)
        assertEquals(Offset(162f, 64f), point.quarter(1))
        for (turn in 0..3) assertEquals(point, point.quarter(turn).quarter(-turn))
        assertEquals(480f, PhotoFrame(full, turns = 1).displaySize().width, .01f)
    }

    @Test fun newMarkAfterUndoDiscardsOnlyTheRedoBranch() {
        val history = PhotoHistory(PhotoFrame(full))
        val turned = PhotoFrame(full, turns = 1)
        history.apply(turned)
        history.apply(PhotoFrame(full, turns = 2))
        history.undo()
        history.apply(turned.copy(crop = Rect(0f, 0f, 200f, 200f)))
        assertFalse(history.canRedo)
        assertEquals(3, history.snapshot().size)
        history.undo()
        assertEquals(turned, history.frame)
    }

    @Test fun changesAreRelativeToTheOpenedFrameEvenAfterBranching() {
        val original = PhotoFrame(full)
        val saved = original.copy(turns = 1)
        val history = PhotoHistory(original, listOf(original, saved))
        assertFalse(history.hasChanges)
        history.undo()
        assertTrue(history.hasChanges)
        history.redo()
        assertFalse(history.hasChanges)
        history.undo()
        history.apply(original.copy(turns = 2))
        assertTrue(history.hasChanges)
        history.apply(saved.copy())
        assertFalse(history.hasChanges)
    }

    @Test fun erasingTargetsOnlyTheLastMatchingMarkEvenForIdenticalLayers() {
        val mask = PhotoMark(PhotoTool.Cover, listOf(full.topLeft, full.bottomRight), 0, 1f)
        val dot = PhotoMark(PhotoTool.Pen, listOf(full.center), 0, 2f)
        val other = dot.copy(points = listOf(full.topLeft))
        val frame = PhotoFrame(full, marks = listOf(mask, dot, dot, other))
        val erased = checkNotNull(frame.eraseTopAt(full.center, 3f))
        assertEquals(listOf(mask, dot, other), erased.marks)
        assertEquals(4, frame.marks.size)
        assertNull(frame.eraseTopAt(Offset(-20f, -20f), 3f))
    }

    @Test fun replacementBudgetExcludesTheImageBeingEdited() {
        val encoded = "A".repeat(4 * FILE_MIB)
        val first = PendingFile.Photo("same", "image/jpeg", encoded)
        val second = PendingFile.Photo("same", "image/jpeg", encoded)
        assertEquals(3 * FILE_MIB, photoBudget(listOf(first, second), second))
        assertEquals(3 * FILE_MIB / 2, photoBudget(listOf(first, second)))
    }
}
