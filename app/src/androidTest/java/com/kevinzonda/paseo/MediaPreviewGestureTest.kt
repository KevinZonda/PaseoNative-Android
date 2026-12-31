package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.kevinzonda.paseo.feature.media.PdfPageDialog
import com.kevinzonda.paseo.feature.media.ZoomableImage
import com.kevinzonda.paseo.feature.media.isImagePageVisible
import com.kevinzonda.paseo.feature.media.pdfPageSwipe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MediaPreviewGestureTest {
    @get:Rule val compose = createComposeRule()

    // Dispose COUI press springs on Main before the test scheduler shuts down.
    private var mounted by mutableStateOf(true)

    @org.junit.After fun dismissPreview() {
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
    }

    private lateinit var pager: PagerState
    private var toggles = 0
    private var dismissals = 0
    private var menus = 0

    @Test fun pdfSwipesRespectBoundsZoomAndMultiplePointers() {
        var page by mutableIntStateOf(0)
        var fit by mutableStateOf(true)
        compose.setContent {
            if (mounted) Box(
                Modifier.fillMaxSize().testTag("preview").pdfPageSwipe(page, 2, fit) { page = it },
            )
        }
        gesture { swipeRight() }
        compose.runOnIdle { assertEquals(0, page) }
        gesture { swipeLeft() }
        compose.runOnIdle { assertEquals(1, page) }
        gesture { swipeLeft() }
        compose.runOnIdle { assertEquals(1, page); fit = false }
        gesture { swipeRight() }
        compose.runOnIdle { assertEquals(1, page); fit = true }
        gesture {
            down(0, centerLeft)
            down(1, center)
            up(1)
            moveTo(0, centerRight)
            up(0)
        }
        gesture { swipeDown() }
        compose.runOnIdle { assertEquals(1, page) }
        gesture { swipeRight() }
        compose.runOnIdle { assertEquals(0, page) }
    }

    @Test fun pdfJumpRejectsOutOfRangeInputAndOpensRequestedPage() {
        var page = 0
        compose.setContent {
            if (mounted) PdfPageDialog(50, { mounted = false }) { page = it }
        }
        val input = compose.onNode(hasSetTextAction())
        val confirm = compose.onNodeWithText(ui("跳转"))
        input.performTextInput("51")
        confirm.assertIsNotEnabled()
        input.performTextReplacement("42")
        confirm.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(41, page) }
    }

    private fun showPreview(ratio: Float = 1f, pages: Int = 1) {
        compose.setContent {
            if (!mounted) return@setContent
            var chrome by remember { mutableStateOf(true) }
            pager = rememberPagerState { pages }
            HorizontalPager(pager, Modifier.fillMaxSize().testTag("preview")) {
                if (!isImagePageVisible(pager, it)) {
                    Box(Modifier.fillMaxSize())
                    return@HorizontalPager
                }
                ZoomableImage(
                    pager = pager,
                    toggle = {
                        toggles++
                        chrome = !chrome
                    },
                    onDismiss = { dismissals++ },
                    onMenu = { menus++ },
                    chromeVisible = chrome && !pager.isScrollInProgress,
                ) { modifier, onRatio ->
                    SideEffect { onRatio(ratio) }
                    Box(modifier)
                }
            }
        }
    }

    private fun gesture(input: TouchInjectionScope.() -> Unit) {
        compose.onNodeWithTag("preview").performTouchInput(input)
        // Let a pending single tap, zoom animation or cancelled drag settle before the next input.
        compose.mainClock.advanceTimeBy(750)
        compose.waitForIdle()
    }

    private fun zoomPercent(): Int =
        compose.onNodeWithContentDescription(ui("适应屏幕"))
            .fetchSemanticsNode().config[SemanticsProperties.StateDescription]
            .removeSuffix("%").toInt()

    private fun assertEvents(taps: Int = 0, exits: Int = 0, opened: Int = 0) {
        compose.runOnIdle {
            assertEquals(opened, menus)
            assertEquals(taps, toggles)
            assertEquals(exits, dismissals)
        }
    }

    @Test
    fun longPressOnlyOpensMenuOnThePicture() {
        showPreview(ratio = 12f)
        gesture { longClick(Offset(center.x, height * .15f)) }
        assertEvents()
        gesture { longClick(center) }
        assertEvents(opened = 1)
        assertEquals(100, zoomPercent())
    }

    @Test
    fun zoomedDragPansUntilDoubleTapRestoresPaging() {
        // A panorama leaves enough zoomed content for the entire first swipe.
        showPreview(ratio = 12f, pages = 2)
        gesture { doubleClick() }
        gesture { swipeLeft() }
        compose.runOnIdle { assertEquals(0, pager.settledPage) }
        gesture { doubleClick() }
        gesture { swipeLeft() }
        compose.runOnIdle { assertEquals(1, pager.settledPage) }
        assertEvents()
    }

    @Test
    fun continuousPanPastTheImageEdgeTurnsOnePageInEitherDirection() {
        showPreview(ratio = 12f, pages = 3)
        compose.onNodeWithContentDescription(ui("放大")).performClick()
        assertEquals(200, zoomPercent())
        // The first half-width pans the image. Only the excess moves the pager.
        gesture { swipe(Offset(width * .96f, center.y), Offset(width * .04f, center.y), 400) }
        compose.runOnIdle { assertEquals(1, pager.settledPage) }
        assertEquals(100, zoomPercent())
        compose.onNodeWithContentDescription(ui("放大")).performClick()
        gesture { swipe(Offset(width * .04f, center.y), Offset(width * .96f, center.y), 400) }
        compose.runOnIdle { assertEquals(0, pager.settledPage) }
        assertEvents()
    }

    @Test
    fun shortOverrunSettlesAtTheEdgeAndNextOutwardSwipePages() {
        showPreview(ratio = 12f, pages = 2)
        compose.onNodeWithContentDescription(ui("放大")).performClick()
        gesture { swipe(Offset(width * .84f, center.y), Offset(width * .18f, center.y), 400) }
        compose.runOnIdle {
            assertEquals(0, pager.settledPage)
            assertEquals(0f, pager.currentPageOffsetFraction, .001f)
        }
        assertEquals(200, zoomPercent())
        gesture { swipeLeft() }
        compose.runOnIdle { assertEquals(1, pager.settledPage) }
        assertEvents()
    }

    @Test
    fun swipeFromZoomBarPagesWithoutTriggeringTheButton() {
        showPreview(pages = 2)
        val zoom = compose.onNodeWithContentDescription(ui("放大")).fetchSemanticsNode().boundsInRoot
        val viewport = compose.onNodeWithTag("preview").fetchSemanticsNode().boundsInRoot
        val start = zoom.center - viewport.topLeft
        gesture { swipe(start, Offset(1f, start.y), 240) }
        compose.runOnIdle { assertEquals(1, pager.settledPage) }
        assertEquals(100, zoomPercent())
        assertEvents()
    }

    @Test
    fun doubleTapMakesALongScreenshotAtLeastAsWideAsTheViewport() {
        val ratio = .08f
        showPreview(ratio = ratio)
        val viewport = compose.onNodeWithTag("preview").fetchSemanticsNode().boundsInRoot
        gesture { doubleClick() }
        val displayedWidth = viewport.height * ratio * zoomPercent() / 100f
        assertTrue(displayedWidth >= viewport.width * .99f)
        gesture { doubleClick() }
        assertEquals(100, zoomPercent())
        assertEvents()
    }

    @Test
    fun pinchAndControlsChangeScaleWithoutSendingTapOrExit() {
        showPreview()
        assertEquals(100, zoomPercent())
        gesture {
            val radius = width * .12f
            down(0, center - Offset(radius, 0f))
            down(1, center + Offset(radius, 0f))
            for (step in 1..12) {
                val spread = Offset(radius * (1f + step / 8f), 0f)
                updatePointerTo(0, center - spread)
                updatePointerTo(1, center + spread)
                move()
            }
            up(1)
            up(0)
        }
        val enlarged = zoomPercent()
        assertTrue(enlarged > 100)
        compose.onNodeWithContentDescription(ui("缩小")).performClick()
        val reduced = zoomPercent()
        assertTrue(reduced < enlarged)
        compose.onNodeWithContentDescription(ui("放大")).performClick()
        assertTrue(zoomPercent() > reduced)
        compose.onNodeWithContentDescription(ui("适应屏幕")).performClick()
        assertEquals(100, zoomPercent())
        assertEvents()
    }

    @Test
    fun twoFingerJitterDoesNotZoomDismissOrToggle() {
        showPreview()
        gesture {
            val delta = Offset(width * .10f, 0f)
            down(0, center - delta)
            down(1, center + delta)
            updatePointerBy(0, Offset(-1f, 0f))
            updatePointerBy(1, Offset(1f, 0f))
            move()
            up(1)
            up(0)
        }
        assertEquals(100, zoomPercent())
        assertEvents()
    }

    @Test
    fun distantTapsAreNotADoubleTap() {
        showPreview()
        gesture {
            val delta = Offset(minOf(width, height) * .25f, 0f)
            click(center - delta)
            advanceEventTime(110)
            click(center + delta)
        }
        assertEvents(taps = 2)
        assertEquals(100, zoomPercent())
    }

    @Test
    fun centerTapTogglesChromeAndLetterboxTapDismisses() {
        showPreview(ratio = 12f)
        gesture { click(center) }
        assertEvents(taps = 1)
        compose.onNodeWithContentDescription(ui("适应屏幕")).assertDoesNotExist()
        gesture { click(center) }
        assertEvents(taps = 2)
        assertEquals(100, zoomPercent())
        gesture { click(Offset(center.x, height * .15f)) }
        assertEvents(taps = 2, exits = 1)
    }

    @Test
    fun shortPullSpringsBackAndLongPullOnlyDismissesAtFit() {
        showPreview()
        gesture { swipe(center, center + Offset(0f, height * .09f), 450) }
        assertEvents()
        gesture { doubleClick() }
        assertTrue(zoomPercent() > 100)
        gesture { swipe(center, center + Offset(0f, height * .34f), 350) }
        assertEvents()
        gesture { doubleClick() }
        assertEquals(100, zoomPercent())
        gesture { swipe(center, center + Offset(0f, height * .34f), 350) }
        assertEvents(exits = 1)
    }
}
