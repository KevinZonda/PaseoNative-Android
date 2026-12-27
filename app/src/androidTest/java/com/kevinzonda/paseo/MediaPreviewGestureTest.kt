package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MediaPreviewGestureTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun zoomedDragPansUntilDoubleTapRestoresPaging() {
        lateinit var pager: PagerState
        compose.setContent {
            pager = rememberPagerState { 2 }
            HorizontalPager(pager, Modifier.fillMaxSize().testTag("preview")) {
                ZoomableImage(toggle = {}) { modifier, onRatio ->
                    SideEffect { onRatio(1f) }
                    Box(modifier)
                }
            }
        }
        val preview = compose.onNodeWithTag("preview")
        preview.performTouchInput { doubleClick() }
        preview.performTouchInput { swipeLeft() }
        compose.runOnIdle { assertEquals(0, pager.settledPage) }
        preview.performTouchInput { doubleClick() }
        preview.performTouchInput { swipeLeft() }
        compose.runOnIdle { assertEquals(1, pager.settledPage) }
    }
}
