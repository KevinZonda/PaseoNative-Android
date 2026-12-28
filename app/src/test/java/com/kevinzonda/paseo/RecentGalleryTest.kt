package com.kevinzonda.paseo

import com.kevinzonda.paseo.feature.composer.*
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class RecentGalleryTest {
    private val photo = GalleryItem("content://media/images/1", "a.jpg", "image/jpeg", 20)
    private val video = GalleryItem("content://media/video/2", "v.mp4", "video/mp4", 20)
    private val other = GalleryItem("content://media/file/3", "info.txt", "text/plain", 20)

    @Test
    fun previewKeepsTheAnchorUriAcrossReordersAndRejectsMissingOrRevokedItems() {
        val initial = listOf(photo, other, video, photo)
        assertEquals(listOf(photo, video), galleryPreviewPages(initial, video.uri, false))
        val refreshed = listOf(video, photo)
        assertEquals(refreshed, galleryPreviewPages(refreshed, video.uri, false))
        assertTrue(galleryPreviewPages(listOf(photo), video.uri, false).isEmpty())
        assertTrue(galleryPreviewPages(listOf(video.copy(mime = "")), video.uri, false).isEmpty())
        assertTrue(galleryPreviewPages(emptyList(), video.uri, false).isEmpty())
        assertEquals(listOf(photo), galleryPreviewPages(initial, photo.uri, true))
    }

    @Test
    fun onlyIdleMatchingPagesAreActionable() {
        val media = listOf(photo, video)
        assertTrue(galleryPageMatches(media, photo.uri, 0, 0, false))
        assertTrue(galleryPageMatches(media, video.uri, 1, 1, false))
        assertFalse(galleryPageMatches(media, photo.uri, 0, 0, true))
        assertFalse(galleryPageMatches(media, video.uri, 1, 0, false))
        assertFalse(galleryPageMatches(media, photo.uri, 1, 1, false))
        assertFalse(galleryPageMatches(media, photo.uri, 2, 2, false))
        assertFalse(galleryPageMatches(emptyList(), photo.uri, 0, 0, false))
    }

    @Test
    fun newestAdditionsFirstWithStableOrderForTheSameSecond() {
        assertEquals("date_added DESC, _id DESC", RECENT_SORT_ORDER)
        assertEquals(180, RECENT_LIMIT)
    }

    @Test
    fun scopeReflectsTheGrantedMediaTypesAndSelectedItems() {
        assertEquals(GalleryAccess.None, galleryAccess(false, false, false))
        assertEquals(GalleryAccess.Photos, galleryAccess(true, false, false))
        assertEquals(GalleryAccess.Videos, galleryAccess(false, true, false))
        assertEquals(GalleryAccess.Selected, galleryAccess(false, false, true))
        assertEquals(GalleryAccess.Selected, galleryAccess(true, false, true))
        assertEquals(GalleryAccess.Selected, galleryAccess(false, true, true))
        assertEquals(GalleryAccess.Full, galleryAccess(true, true, false))
        assertEquals(GalleryAccess.Full, galleryAccess(true, true, true))
    }

    @Test
    fun systemPickerSubtractsTheSelectionFromTheRemainingDraftCapacity() {
        assertEquals(FILE_LIMIT, pickerSlots(FILE_LIMIT, 0))
        assertEquals(3, pickerSlots(5, 2))
        assertEquals(1, pickerSlots(3, 2))
        assertEquals(0, pickerSlots(3, 3))
        assertEquals(0, pickerSlots(2, 3))
    }

    @Test
    fun retryDistinguishesProviderFailureFromAnEmptyGallery() {
        assertTrue(loadRecentGallery { null }.isFailure)
        assertTrue(loadRecentGallery { throw SecurityException() }.isFailure)
        assertTrue(loadRecentGallery { emptyList() }.getOrThrow().isEmpty())
        val items = listOf(GalleryItem("content://media/1", "photo.jpg", "image/jpeg", 123))
        assertEquals(items, loadRecentGallery { items }.getOrThrow())
        assertThrows(CancellationException::class.java) {
            loadRecentGallery { throw CancellationException() }
        }
    }
}
