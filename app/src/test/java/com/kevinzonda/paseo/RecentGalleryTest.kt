package com.kevinzonda.paseo

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class RecentGalleryTest {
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
