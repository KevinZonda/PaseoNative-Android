package com.kevinzonda.paseo

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.kevinzonda.paseo.feature.media.*
import org.junit.Assert.*
import org.junit.Test

class RichImagesTest {
    @Test
    fun networkAndOutsidePathsRequireFreshConsent() {
        val local = RichTarget("photo.png", "/workspace/photo.png", RichKind.IMAGE)
        assertFalse(ImageTile(local, "").pending)
        assertTrue(ImageTile(local.copy(kind = RichKind.BLOCKED), "").blocked)
        for (target in listOf(local.copy(external = true), local.copy(outside = true))) {
            val tile = ImageTile(target, "photo")
            assertTrue(tile.pending)
            tile.request()
            assertFalse(tile.pending)
            tile.release()
            assertTrue(tile.pending)
        }
    }

    @Test
    fun fileNamesCannotChooseExportTypeOrPath() {
        assertEquals("logo.png", richImageName("""..\..\logo.html?token=secret""", "image/png"))
        assertEquals("paseo.svg", richImageName("../../", "image/svg+xml"))
        assertEquals("照片.webp", richImageName("/my/照片.jpg", "image/webp"))
        assertEquals(68, richImageName("a".repeat(1024), "image/jpeg").length)
        assertThrows(IllegalArgumentException::class.java) { richImageName("foo.jpg", "text/html") }
    }

    @Test
    fun limitsApplyBeforeFullDecode() {
        assertTrue(richImageDimensionsAllowed(4096, 4096))
        assertTrue(richImageDimensionsAllowed(8000, 4000))
        assertFalse(richImageDimensionsAllowed(8001, 4000))
        assertFalse(richImageDimensionsAllowed(0, 100))
        assertFalse(richImageDimensionsAllowed(1, 16385))
        assertFalse(richImageDimensionsAllowed(Int.MAX_VALUE, Int.MAX_VALUE))
    }

    @Test
    fun acceptsStaticSvg() {
        assertTrue(
            isRichStaticSvg(
                """<?xml version="1.0"?><!-- hi --><svg viewBox="0 0 8 8"><circle r="4"/></svg>"""
                    .toByteArray()
            )
        )
        assertTrue(isRichStaticSvg("""<svg><use href="#local"/></svg>""".toByteArray()))
    }

    @Test
    fun refusesRemoteOrActiveSvg() {
        for (bad in
            listOf(
                """<svg><image href="https://invalid.test"/></svg>""",
                """<svg><script/></svg>""",
                """<svg><use href="file:///hidden"/></svg>""",
                """<svg ONLOAD='run()'/>""",
                """<svg><foreignObject/></svg>""",
                """<html><svg/></html>""",
                """<!DOCTYPE svg><svg/>""",
                "<svg/>" + " ".repeat(1024 * 1024),
            )) assertFalse(isRichStaticSvg(bad.toByteArray()))
    }

    @Test
    fun zoomKeepsFocusOnSubject() {
        val zoom = RichZoom().move(IntSize(400, 400), 1f, Offset(300f, 200f), 2f, Offset.Zero)
        assertEquals(2f, zoom.scale)
        assertEquals(Offset(-100f, 0f), zoom.offset)
        assertEquals(RichZoom(), zoom.move(IntSize(400, 400), 1f, Offset.Zero, .4f, Offset.Zero))
    }

    @Test
    fun panClampsToScaledContentNotLetterbox() {
        val zoom =
            RichZoom().move(IntSize(400, 800), 2f, Offset(200f, 400f), 2f, Offset(600f, 600f))
        assertEquals(Offset(200f, 0f), zoom.offset)
        val max = zoom.move(IntSize(400, 800), 2f, Offset.Zero, 20f, Offset(-9999f, -9999f))
        assertEquals(8f, max.scale)
        assertEquals(Offset(-1400f, -400f), max.offset)
    }

    @Test
    fun unknownViewportAndBadGesturesIgnored() {
        val initial = RichZoom()
        assertEquals(initial, initial.move(IntSize.Zero, 1f, Offset.Zero, 3f, Offset.Zero))
        assertEquals(
            initial,
            initial.move(IntSize(20, 20), 1f, Offset.Zero, Float.NaN, Offset.Zero),
        )
    }
}
