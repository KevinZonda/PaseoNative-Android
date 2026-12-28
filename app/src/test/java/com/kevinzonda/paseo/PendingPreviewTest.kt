package com.kevinzonda.paseo

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.feature.composer.PendingFile
import com.kevinzonda.paseo.feature.composer.PendingPreview
import com.kevinzonda.paseo.feature.composer.previewKind
import com.kevinzonda.paseo.feature.media.RichZoom
import org.junit.Assert.assertEquals
import org.junit.Test

class PendingPreviewTest {
    private fun document(mime: String, uri: String = "content://source/42") =
        PendingFile.Document("clip.mp4", mime, uri, byteArrayOf())

    @Test
    fun previewsUseStagedTypeAndLocalContentOnly() {
        val photo = PendingFile.Photo("snapshot", "image/png", "")
        assertEquals(PendingPreview.Image, photo.previewKind)
        assertEquals(PendingPreview.Image, document("image/heic").previewKind)
        assertEquals(PendingPreview.Video, document("video/mp4").previewKind)
        assertEquals(PendingPreview.File, document("application/pdf").previewKind)
        for (uri in listOf("https://example.invalid/clip.mp4", "file:///clip.mp4"))
            assertEquals(PendingPreview.File, document("video/mp4", uri).previewKind)
    }

    @Test
    fun hostAttachmentsNeverProvideLocalPreviewData() {
        for (mime in listOf("video/mp4", "image/png")) {
            val remote = PendingFile.Remote(
                json("mimeType" to mime, "fileName" to "clip", "uri" to "content://source/42")
            )
            assertEquals(PendingPreview.File, remote.previewKind)
        }
    }

    @Test
    fun invalidGestureSamplesPreserveLastValidTransform() {
        val viewport = IntSize(1080, 1920)
        val current = RichZoom(2f, Offset(10f, -20f))
        assertEquals(current, current.move(viewport, 1f, Offset.Unspecified, 2f, Offset.Zero))
        assertEquals(current, current.move(viewport, 1f, Offset.Zero, 2f, Offset.Infinite))
        assertEquals(current, current.move(viewport, Float.NaN, Offset.Zero, 2f, Offset.Zero))
    }
}
