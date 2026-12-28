package com.kevinzonda.paseo

import androidx.compose.runtime.saveable.SaverScope
import com.kevinzonda.paseo.navigation.NavigationSearchState
import org.junit.Assert.*
import org.junit.Test

class NavigationSearchStateTest {
    private val scope = object : SaverScope {
        override fun canBeSaved(value: Any) = value is String
    }

    private fun save(state: NavigationSearchState) = with(NavigationSearchState.saver) {
        scope.save(state)
    }

    @Test fun browsingAndAnEmptySearchRestoreToDifferentViewports() {
        val search = NavigationSearchState()
        assertNull(save(search))
        search.start()
        val restored = NavigationSearchState.saver.restore(requireNotNull(save(search)))!!
        assertTrue(restored.searching)
        assertEquals("", restored.query)
        restored.hide()
        restored.change("late input")
        assertFalse(restored.searching)
        assertEquals("", restored.query)
        assertNull(save(restored))
    }

    @Test fun repeatShortcutRequestsFocusWithoutLosingTheCurrentQuery() {
        val search = NavigationSearchState()
        search.start()
        search.change("Repo 7")
        val first = search.focusRequest
        search.start()
        assertTrue(search.focusRequest > first)
        val restored = NavigationSearchState.saver.restore(requireNotNull(save(search)))!!
        assertEquals("Repo 7", restored.query)
        assertEquals(0, restored.focusRequest)
        restored.hide()
        restored.start()
        assertEquals("", restored.query)
    }
}
