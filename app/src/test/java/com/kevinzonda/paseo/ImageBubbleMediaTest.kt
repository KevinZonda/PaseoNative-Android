package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.feature.composer.ImageBubbleMedia
import com.kevinzonda.paseo.feature.composer.PendingFile
import org.junit.Assert.*
import org.junit.Test

class ImageBubbleMediaTest {
    @Test
    fun clearingTheEditorKeepsDistinctPhotosAndRestoredQueueFilesInOrder() {
        val remote = json("role" to "image", "fileName" to "photo.png", "path" to "uploaded/photo.png")
        val document = json("type" to "uploaded_file", "fileName" to "a.pdf", "path" to "uploaded/a.pdf")
        val files = mutableListOf(
            PendingFile.Photo("photo.png", "image/png", "AQ=="),
            PendingFile.Remote(document),
            PendingFile.Remote(remote),
            PendingFile.Photo("photo.png", "image/png", "Ag=="),
            PendingFile.Document("b.txt", "text/plain", "content://private/b", byteArrayOf()),
        )
        val bubble = ImageBubbleMedia(files)
        files.clear()

        assertEquals(listOf("AQ==", "", "Ag=="), bubble.images.map { it.str("data") })
        assertSame(remote, bubble.images[1])
        assertSame(document, bubble.documents.first())
        assertEquals(listOf("a.pdf", "b.txt"), bubble.documents.map { it.str("fileName") })
        assertFalse(bubble.documents.toString().contains("content://"))
    }
}
