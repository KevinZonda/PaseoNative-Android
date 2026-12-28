package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.b64
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.core.storage.History
import com.kevinzonda.paseo.feature.composer.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AttachmentTest {
    @Test
    fun orderedSelectionSkipsDuplicatesAndNeverTruncatesExternalResult() {
        val prior = listOf("one", "two")
        assertEquals(
            listOf("one", "two", "three"),
            addSelections(prior, listOf("three", "two", "three"), 3),
        )
        assertThrows(IllegalArgumentException::class.java) {
            addSelections(prior, listOf("three", "four"), 3)
        }
        assertEquals(listOf("one", "two"), prior)
        assertEquals(listOf("one", "three"), addSelections(prior - "two", listOf("three"), 2))
    }

    @Test
    fun rejectsEmptyAndOversizedInputsEvenIfProviderLiesAboutSize() {
        assertThrows(IllegalArgumentException::class.java) {
            readAttachment(byteArrayOf().inputStream(), "text/plain")
        }
        val exact = ByteArray(3 * FILE_MIB)
        assertEquals(exact.size, readAttachment(exact.inputStream(), "image/png").size)
        assertThrows(IllegalArgumentException::class.java) {
            readAttachment((exact + 1.toByte()).inputStream(), "image/png")
        }
        assertEquals(16 * FILE_MIB, fileLimit("video/mp4"))
        assertEquals(
            exact.size,
            readAttachment(exact.inputStream(), "video/mp4", 10 * FILE_MIB).size,
        )
        assertThrows(IllegalArgumentException::class.java) {
            readAttachment(exact.inputStream(), "image/jpeg", 6 * FILE_MIB + 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            readAttachment(byteArrayOf(1).inputStream(), "image/webp", 10 * FILE_MIB - 3)
        }
    }

    @Test
    fun sanitizeProviderNames() {
        assertEquals("img.jpg", "../Downloads\\img\u202e.jpg".safeAttachmentName())
        assertEquals("attachment", "../../..".safeAttachmentName())
        assertEquals("附件.txt", "附件\n.txt".safeAttachmentName())
    }

    private val photo = PendingFile.Photo("A.png", "image/png", byteArrayOf(1, 2).b64())
    private val video =
        PendingFile.Document(
            "B.mp4",
            "video/mp4",
            "content://example/private",
            attachmentDigest(byteArrayOf(4, 5)),
        )

    @Test
    fun modernHostOnlyMarksRasterImagesAsImagesAndNeverGetsContentUris() = runBlocking {
        val calls = mutableListOf<String>()
        val (inline, files) =
            packageAttachments(listOf(video, photo), true, { byteArrayOf(4, 5) }) { name, mime, data
                ->
                calls += name
                assertArrayEquals(
                    if (mime == "video/mp4") byteArrayOf(4, 5) else byteArrayOf(1, 2),
                    data,
                )
                json("type" to "uploaded_file", "id" to calls.size)
            }
        assertEquals(listOf("B.mp4", "A.png"), calls)
        assertEquals(0, inline.length())
        assertEquals(2, files.length())
        assertFalse(files.getJSONObject(0).has("role"))
        assertEquals("image", files.getJSONObject(1).getString("role"))
        assertFalse(files.toString().contains("content://"))
    }

    @Test
    fun legacyHostGetsInlinePhotosAndUploadedDocuments() = runBlocking {
        val (inline, files) =
            packageAttachments(listOf(photo, video), false, { byteArrayOf(4, 5) }) { name, _, _ ->
                assertEquals("B.mp4", name)
                json("type" to "uploaded_file")
            }
        assertEquals(1, inline.length())
        assertEquals(photo.data, inline.getJSONObject(0).getString("data"))
        assertEquals(1, files.length())
        assertFalse(files.getJSONObject(0).has("role"))
    }

    @Test
    fun revokedOrModifiedDocumentsNeverReachUpload() {
        var uploads = 0
        listOf<() -> ByteArray>({ byteArrayOf(4, 6) }, { throw SecurityException() }).forEach { read
            ->
            assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    packageAttachments(listOf(video), true, { read() }) { _, _, _ ->
                        uploads++
                        json()
                    }
                }
            }
        }
        assertEquals(0, uploads)
    }

    @Test
    fun acknowledgedDocumentLabelsAreScopedToTheExactClientMessage() {
        val tracked = SentDocuments()
        val video = json("type" to "uploaded_file", "fileName" to "clip.mp4")
        val image = json("type" to "uploaded_file", "role" to "image", "fileName" to "a.jpg")
        tracked.accept("msg_42", listOf(video, image))
        val media = json("data" to "image data")
        val item = json("type" to "user_message", "text" to "", "clientMessageId" to "msg_42", "media" to media)
        assertEquals(listOf(video), tracked.forItem(item))
        assertTrue(tracked.forItem(json("text" to "", "messageId" to "msg_43")).isEmpty())
        val history = History("a", 1, 1, null, listOf(Entry("1", item, "turn", 1)))
        val patched = tracked.cached(history)
        assertSame(media, patched.entries.single().item.getJSONObject("media"))
        assertSame(patched, tracked.cached(patched))
        val cached = History.decode(patched.encode())
        assertFalse(item.has("attachments"))
        tracked.clear()
        assertTrue(tracked.forItem(item).isEmpty())
        tracked.restore(cached)
        assertEquals("clip.mp4", tracked.forItem(item).single().str("fileName"))
    }
}
