package com.kevinzonda.paseo

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.kevinzonda.paseo.feature.media.BlockPanelShape
import com.kevinzonda.paseo.feature.media.cacheBlockPixels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockPanelShapeTest {
    @Test fun onlyBoundedPreviewLayersAreCached() {
        assertTrue(cacheBlockPixels(907f, 394f))
        assertTrue(cacheBlockPixels(1024f, 512f))
        assertFalse(cacheBlockPixels(907f, 681f))
        assertFalse(cacheBlockPixels(907f, 66f))
        assertFalse(cacheBlockPixels(0f, 0f))
        assertFalse(cacheBlockPixels(1024f, 513f))
        assertFalse(cacheBlockPixels(80f, 2049f))
        assertFalse(cacheBlockPixels(2049f, 80f))
    }

    @Test fun inlineBlocksUseUniformRoundRectsAtTabletAndPhoneDensities() {
        for (scale in listOf(1.75f, 2.625f, 3.5f)) {
            val density = Density(scale)
            for (size in listOf(Size(907f, 681f), Size(907f, 66f), Size(32f, 300f))) {
                val outline = BlockPanelShape.createOutline(size, LayoutDirection.Ltr, density)
                val rect = (outline as Outline.Rounded).roundRect
                val expected = minOf(17f * scale, size.minDimension / 2f)
                assertEquals(size.width, rect.width, 0f)
                assertEquals(size.height, rect.height, 0f)
                for (corner in listOf(
                    rect.topLeftCornerRadius, rect.topRightCornerRadius,
                    rect.bottomLeftCornerRadius, rect.bottomRightCornerRadius,
                )) {
                    assertEquals(expected, corner.x, .001f)
                    assertEquals(expected, corner.y, .001f)
                }
            }
        }
    }
}
