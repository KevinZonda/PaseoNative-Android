package com.kevinzonda.paseo

import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MessageImagePreviewTest {
    @get:Rule val temp = TemporaryFolder()
    private val cache by lazy {
        RichResourceCache(temp.root, DeviceCipher { SecretKeySpec(ByteArray(32), "AES") })
    }

    private val web = resolveRichTarget("https://example.org/file.png?version=1", "/repo")
    private val outside = resolveRichTarget("/other/file.png", "/repo")
    private val workspace = resolveRichTarget("file.png", "/repo")

    @Test fun onlyRemoteAndOutsideImagesNeedOptInOnCacheMiss() {
        val default = MessageImageRequest()
        val auto = MessageImageRequest(automatic = true)
        val tap = MessageImageRequest(requested = true)
        for (target in listOf(web, outside)) {
            assertFalse(default.allowsFetch(target))
            assertTrue(auto.allowsFetch(target))
            assertTrue(tap.allowsFetch(target))
            assertFalse(auto.allowsFetch(target.copy(kind = RichKind.PDF)))
            assertFalse(auto.allowsFetch(target.copy(kind = RichKind.BLOCKED)))
        }
        assertTrue(default.allowsFetch(workspace))
        assertTrue(default.allowsFetch(resolveRichTarget("data:image/png;base64,YQ==", "/repo")))
    }

    @Test fun cachedImagesNeedNoNewRequestAndExplicitRetriesBypassCache() {
        val data = RichData(byteArrayOf(42), "image/png", "file.png")
        for (target in listOf(web, outside, workspace)) {
            cache.store("host", "/repo", target.path, data, cache.generation)
            for (automatic in listOf(false, true)) {
                val request = MessageImageRequest(automatic = automatic)
                assertArrayEquals(data.bytes, request.cached(cache, "host", "/repo", target)!!.bytes)
                assertNull(request.cached(cache, "other", "/repo", target))
                assertNull(request.cached(cache, "host", "/other", target))
            }
            assertNull(MessageImageRequest(requested = true).cached(cache, "host", "/repo", target))
        }
        assertNull(MessageImageRequest().cached(cache, "host", "/repo", web.copy(path = web.path + "2")))
    }

    @Test fun uploadedPhotoMatchesOnlyItsOwnReceiptAndNeverGrantsHostAccess() {
        val path = """C:\Users\test\.paseo\uploads\upload_1\a#1%20.jpg"""
        val receipt = json("id" to "upload_1", "path" to path)
        val data = RichData(ByteArray(FILE_PREVIEW_LIMIT + 1) { 42 }, "image/jpeg", "a#1%20.jpg")
        val target = uploadedFileTarget(path, "C:/repo", data.mime, data.name)
        assertTrue(target.outside)
        val request = MessageImageRequest(receipt.id)
        val generation = cache.generation
        cache.storeUploadedImage("host", "C:/repo", receipt, data, generation)
        assertArrayEquals(data.bytes, request.cached(cache, "host", "C:/repo", target)!!.bytes)
        assertFalse(request.allowsFetch(target))
        assertNull(MessageImageRequest().cached(cache, "host", "C:/repo", target))
        assertNull(MessageImageRequest("upload_2").cached(cache, "host", "C:/repo", target))
        assertNull(request.cached(cache, "host", "C:/repo", outside))
        assertNull(request.cached(cache, "host", "C:/other", target))
        assertNull(request.cached(cache, "other", "C:/repo", target))
        cache.invalidate()
        cache.clear("host")
        cache.storeUploadedImage("host", "C:/repo", receipt, data, generation)
        assertNull(request.cached(cache, "host", "C:/repo", target))
    }
}
