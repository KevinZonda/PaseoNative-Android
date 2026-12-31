package com.kevinzonda.paseo

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.kevinzonda.paseo.design.ImageGestureState
import com.kevinzonda.paseo.design.ImageViewport
import com.kevinzonda.paseo.feature.media.RichZoom
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ImageGesturesTest {
    private val portrait = IntSize(1080, 2160)

    @Test
    fun doubleTapFillsLongScreenshotsAndBoundsPanoramas() {
        val tall = ImageViewport(portrait, 800f / 16000f)
        assertEquals(108f, tall.width)
        assertEquals(10f, tall.doubleTapZoom)
        val enlarged = RichZoom().move(portrait, tall.ratio, tall.center, 10f, Offset.Zero)
        val end = enlarged.move(portrait, tall.ratio, tall.center, 1f, Offset(9000f, -30000f))
        assertEquals(Offset(0f, -9720f), end.offset)
        val wide = ImageViewport(IntSize(2160, 1080), 20f)
        assertEquals(1080f, wide.height * wide.doubleTapZoom)
        assertEquals(64f, ImageViewport(portrait, 16000f).maxZoom)
        assertEquals(8f, ImageViewport(portrait, 1f).maxZoom)
    }

    @Test
    fun outwardEdgeDependsOnZoomedContentAndPanDirection() {
        val image = ImageViewport(portrait, 1f)
        val zoom = RichZoom(2f)
        assertFalse(image.atEdge(zoom, -10f))
        val left = zoom.move(portrait, image.ratio, image.center, 1f, Offset(-900f, 0f))
        assertTrue(image.atEdge(left, -10f))
        assertFalse(image.atEdge(left, 10f))
        val right = zoom.move(portrait, image.ratio, image.center, 1f, Offset(900f, 0f))
        assertTrue(image.atEdge(right, 10f))
        assertFalse(image.atEdge(right, -10f))
        val tall = ImageViewport(portrait, .08f)
        assertTrue(tall.atEdge(zoom, 10f))
        assertTrue(tall.atEdge(zoom, -10f))
    }

    @Test
    fun hitTestingExcludesOnlyTheMargins() {
        val image = ImageViewport(portrait, 1f)
        assertTrue(image.contains(image.center, RichZoom()))
        assertTrue(image.contains(Offset(10f, 540f), RichZoom()))
        assertFalse(image.contains(Offset(10f, 539f), RichZoom()))
        assertTrue(image.contains(Offset(10f, 539f), RichZoom(2f)))
        assertFalse(ImageViewport(IntSize.Zero, 1f).ready)
        assertFalse(ImageViewport(portrait, Float.NaN).ready)
    }

    @Test
    fun aShortSlowPullAndAnAccidentalFlickReturnToTheImage() {
        val image = ImageViewport(portrait, 1f)
        assertFalse(image.dismissPull(180f, 140f, 96f))
        assertFalse(image.dismissPull(60f, 4000f, 96f))
        assertTrue(image.dismissPull(150f, 2400f, 96f))
        assertTrue(image.dismissPull(440f, 0f, 96f))
    }

    @Test
    fun controlsClampAndSmallPinchesSnapBackWithMotionDisabled() = runBlocking {
        val image = ImageViewport(portrait, 1f)
        val state = ImageGestureState(image, this, motion = false)
        state.move(image.center, 1.03f, Offset(8f, -8f))
        state.settlePan(Offset.Zero)
        assertEquals(RichZoom(), state.zoom)
        repeat(5) { state.step(true) }
        assertEquals(8f, state.zoom.scale)
        state.step(false)
        assertEquals(4f, state.zoom.scale)
        state.zoomTo(1f)
        assertEquals(RichZoom(), state.zoom)
    }
}
