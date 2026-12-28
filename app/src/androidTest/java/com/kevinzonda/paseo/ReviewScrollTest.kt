package com.kevinzonda.paseo

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.design.LocalMotion
import com.kevinzonda.paseo.feature.git.ReviewComment
import com.kevinzonda.paseo.feature.git.ReviewDiff
import com.kevinzonda.paseo.feature.git.ReviewLine
import com.kevinzonda.paseo.feature.git.reviewRows
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ReviewScrollTest {
    @get:Rule val compose = createComposeRule()

    @Test fun scrollingOneRowMovesOnlyTheCodeInItsFile() {
        val first = ReviewLine("a", "add", "left".repeat(40), null, 1)
        val second = ReviewLine("a", "remove", "right".repeat(30), 1001, null)
        val short = ReviewLine("a", "context", "x", 1002, 2)
        val other = ReviewLine("b", "add", "other".repeat(30), null, 1)
        val a = ReviewDiff(listOf(first, second, short))
        val b = ReviewDiff(listOf(other))
        val comment = ReviewComment(second, "fixed comment")
        var edited: ReviewLine? = null
        compose.setContent {
            CompositionLocalProvider(LocalMotion provides false) {
                LazyColumn(Modifier.width(300.dp)) {
                    reviewRows(a, mapOf(second to comment), true) { edited = it }
                    reviewRows(b, emptyMap(), true) { edited = it }
                }
            }
        }
        fun node(text: String) = compose.onNodeWithText(text, useUnmergedTree = true)
        fun left(text: String) = node(text).getUnclippedBoundsInRoot().left
        val gutter = "1001 − "
        val note = ui("评论 {0}", comment.body)
        val fixed = listOf(gutter, note, other.content)
        val before = fixed.map(::left)
        val start = left(second.content)
        node(first.content).performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertTrue(left(second.content) < start)
        assertEquals(left(first.content), left(second.content))
        assertEquals(before, fixed.map(::left))
        assertNull(edited)
        node(gutter).performTouchInput { click() }
        compose.runOnIdle { assertEquals(second, edited) }
    }
}
