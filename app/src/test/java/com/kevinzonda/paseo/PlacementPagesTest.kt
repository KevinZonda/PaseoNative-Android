package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.workspace.PlacementPages
import org.junit.Assert.*
import org.junit.Test

class PlacementPagesTest {
    @Test fun nestedPickersReturnToTheirActualParent() {
        val pages = PlacementPages("options")
        for (child in listOf("branch", "pr", "trees", "mode", "browse")) {
            pages.open(child)
            assertTrue(pages.nested)
            pages.back()
            assertEquals("options", pages.current)
            assertFalse(pages.nested)
        }
        pages.open("work")
        for (child in listOf("project", "create", "browse", "clone")) {
            pages.open(child)
            pages.back()
            assertEquals("work", pages.current)
        }
        pages.back()
        assertEquals("options", pages.current)
        assertFalse(pages.nested)
    }

    @Test fun modeCanBeAnEntryPointOrAChildOfOptions() {
        val pages = PlacementPages("mode")
        pages.modeSelected()
        pages.open("mode")
        assertTrue(pages.nested)
        pages.modeSelected()
        assertEquals("options", pages.current)
        pages.open("branch")
        pages.back()
        assertEquals("options", pages.current)
        pages.back()
        assertEquals("mode", pages.current)
        assertFalse(pages.nested)
    }
}
