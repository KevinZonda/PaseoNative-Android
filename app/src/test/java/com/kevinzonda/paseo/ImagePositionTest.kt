package com.kevinzonda.paseo

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.kevinzonda.paseo.design.ImageGestureState
import com.kevinzonda.paseo.design.ImageViewport
import com.kevinzonda.paseo.feature.media.ImagePosition
import com.kevinzonda.paseo.feature.media.ImageTile
import com.kevinzonda.paseo.feature.media.resolveRichTarget
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ImagePositionTest {
    @Test fun rotationRescalesPanAndClampsNewlyFittingAxis() = runBlocking {
        val position = ImagePosition()
        val landscape = ImageGestureState(ImageViewport(IntSize(1600, 800), 2f), this, false)
        landscape.move(landscape.image.center, 3f, Offset(400f, -200f))
        position.save(landscape)
        // A fresh host can be measured before the image ratio becomes available.
        position.save(ImageGestureState(ImageViewport(IntSize.Zero, 0f), this, false))
        val portrait = ImageGestureState(ImageViewport(IntSize(800, 1600), 2f), this, false)
        position.restore(portrait)
        assertEquals(3f, portrait.zoom.scale, 0f)
        assertEquals(200f, portrait.zoom.offset.x, 0f)
        assertEquals(0f, portrait.zoom.offset.y, 0f)

        portrait.zoomTo(1f)
        position.save(portrait)
        val next = ImageGestureState(landscape.image, this, false)
        position.restore(next)
        assertEquals(1f, next.zoom.scale, 0f)
        assertEquals(Offset.Zero, next.zoom.offset)
    }

    @Test fun viewerConsentSurvivesThumbnailDisposalButDoesNotTransferToAnotherPage() {
        val tile = ImageTile(resolveRichTarget("https://example.org/photo.png", "/repo"), "Photo")
        tile.request()
        val page = tile.viewerPage()
        tile.release()
        assertTrue(page.granted)
        assertFalse(tile.granted)
        assertFalse(tile.viewerPage().granted)
        page.release()
        assertFalse(page.granted)
    }
}
