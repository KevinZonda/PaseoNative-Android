package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.TailSnapshot
import org.junit.Assert.*
import org.junit.Test

class TailSnapshotTest {
    @Test fun comparingStreamingSnapshotsNeverReadsTheSharedPrefix() {
        val prefix = object : AbstractList<Int>() {
            override val size = 5000
            override fun get(index: Int): Int = error("Read prefix at $index")
        }
        val initial = TailSnapshot(prefix, listOf(1))
        val next = TailSnapshot.replacingLast(initial, 2)
        assertTrue(next.sharesAllButLast(initial))
        assertNotEquals(initial, next)
        assertEquals(next, TailSnapshot(prefix, listOf(2)))
        assertFalse(TailSnapshot(prefix, listOf(1, 2)).sharesAllButLast(initial))
    }

    @Test fun snapshotsHaveListSemanticsAcrossDifferentSplitsAndCopyMutableSources() {
        val source = mutableListOf(1, 2, 3)
        val original = TailSnapshot.replacingLast(source, 4)
        source.clear()
        val split = TailSnapshot(listOf(1), listOf(2, 4))
        val plain = listOf(1, 2, 4)
        assertEquals(plain, original)
        assertEquals(original, plain)
        assertEquals(original, split)
        assertEquals(plain.hashCode(), original.hashCode())
        assertEquals(listOf(1, 2, 5), TailSnapshot.replacingLast(split, 5))
        assertEquals(listOf(4, 2, 1), split.asReversed())
        assertEquals(listOf(2, 4), original.subList(1, 3))
    }
}
