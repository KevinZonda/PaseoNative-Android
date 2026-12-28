package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.FILE_PREVIEW_LIMIT
import com.kevinzonda.paseo.core.protocol.HostFileMissing
import com.kevinzonda.paseo.core.protocol.RichTransfers
import com.kevinzonda.paseo.core.storage.DeviceCipher
import com.kevinzonda.paseo.feature.files.PreviewTooLarge
import com.kevinzonda.paseo.feature.media.*
import java.io.IOException
import javax.crypto.spec.SecretKeySpec
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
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

    @Test fun scrollingBackUsesRemainingBackoffAndStillReadsARecoveredFile() = runBlocking {
        val clock = TestTimeSource()
        val history = MissingImageHistory(clock)
        val link = RichLink(workspace, "host", "/repo", "session")
        fun age() = history.elapsed(link, "message")
        assertEquals(0L, age())
        clock += 16_000.milliseconds
        assertEquals(0L, history.elapsed(link.copy(uid = "second"), "message"))
        assertEquals(0L, history.elapsed(link.copy(session = "other"), "message"))
        assertEquals(0L, history.elapsed(link, "another"))
        val waits = mutableListOf<Long>()
        val failure = runCatching {
            retryMissingImage(workspace, { waits.add(it); clock += it.milliseconds }, ::age) {
                throw HostFileMissing()
            }
        }.exceptionOrNull()
        assertTrue(failure is HostFileMissing)
        assertEquals(listOf(6000L, 30000L, 60000L, 120000L, 180000L), waits)
        assertEquals(412_000L, age())
        val exhausted = runCatching {
            retryMissingImage(workspace, { fail("Must not restart on scroll") }, ::age) { throw HostFileMissing() }
        }.exceptionOrNull()
        assertTrue(exhausted is HostFileMissing)
        val file = RichData(byteArrayOf(42), "image/png", "file.png")
        assertSame(file, retryMissingImage(workspace, { fail("No wait") }, ::age) { file })
        history.forget(link, "message")
        assertEquals(0L, age())
        clock += 1_000.milliseconds
        history.clear("host")
        assertEquals(0L, age())
        assertTrue(history.elapsed(link.copy(uid = "second"), "message") > 0)
    }

    @Test fun lateWindowsScreenshotRecoversWithoutLeakingPaths() = runBlocking {
        val cwd = "C:/Users/test/BetterPaseo"
        val target = resolveRichTarget("$cwd/preview/native-320/normal.png", cwd)
        var elapsed = 0L
        var attempts = 0
        lateinit var transfers: RichTransfers
        transfers = RichTransfers { _, request ->
            attempts++
            assertEquals("preview/native-320/normal.png", request.str("path"))
            val reply = if (elapsed < 396_000L) {
                json("error" to "ENOENT: no such file or directory, open '$cwd/preview/native-320/normal.png'")
            } else json("file" to json("size" to 1, "encoding" to "base64", "content" to "YQ=="))
            transfers.response(request.str("requestId"), reply)
        }
        val data = retryMissingImage(target, { elapsed += it }) {
            transfers.readPreview(cwd, target.path, FILE_PREVIEW_LIMIT)
        }
        assertArrayEquals(byteArrayOf(97), data!!.bytes)
        assertTrue(attempts in 2..8)
        assertTrue(elapsed in 396_000L..450_000L)
    }

    @Test fun retriesStopWhenExhaustedCancelledOrNotAMissingWorkspaceFile() = runBlocking {
        var attempts = 0
        val failure = runCatching {
            retryMissingImage(workspace, {}) { attempts++; throw HostFileMissing() }
        }.exceptionOrNull()
        assertTrue(failure is HostFileMissing)
        assertEquals(8, attempts)
        attempts = 0
        val cancelled = runCatching {
            retryMissingImage(workspace, { throw CancellationException() }) { attempts++; throw HostFileMissing() }
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        assertEquals(1, attempts)
        for (target in listOf(web, outside, resolveRichTarget("data:image/png;base64,YQ==", "/repo"))) {
            val error = runCatching {
                retryMissingImage(target, { fail("Unexpected retry") }) { throw HostFileMissing() }
            }.exceptionOrNull()
            assertTrue(error is HostFileMissing)
        }
        for (error in listOf(IOException("EACCES"), PreviewTooLarge(), IOException("network failure"))) {
            assertSame(error, runCatching {
                retryMissingImage(workspace, { fail("Unexpected retry") }) { throw error }
            }.exceptionOrNull())
        }
    }

    @Test fun fileErrorsAreSpecificAndNeverEchoPrivatePaths() = runBlocking {
        for (problem in listOf(json("code" to "ENOENT", "message" to "private path"), "EACCES: /private/ENOENT.png")) {
            lateinit var transfers: RichTransfers
            transfers = RichTransfers { _, request ->
                transfers.response(request.str("requestId"), json("error" to problem))
            }
            val cause = runCatching { transfers.read("/repo", "file.png", FILE_PREVIEW_LIMIT) }.exceptionOrNull()
            assertEquals(problem is Json, cause is HostFileMissing)
            assertFalse(imageFailureMessage(cause as IOException, workspace, false).contains("private"))
        }
        assertEquals(ui("图片传输中断，请检查连接"), imageFailureMessage(IOException("secret"), workspace, false))
        assertEquals(ui("离线，未缓存此图片"), imageFailureMessage(IOException(), workspace, true))
        assertEquals(ui("文件超过 2 MB，不支持预览"), imageFailureMessage(PreviewTooLarge(), workspace, false))
        assertEquals(tooLarge(RICH_IMAGE_LIMIT).message, imageFailureMessage(tooLarge(RICH_IMAGE_LIMIT), web, false))
        assertTrue(imageFailureMessage(PublicResourceUnavailable(404), web, false).contains("404"))
    }

    @Test fun twoRepliesReusingTheSamePathKeepTheirOwnEncryptedSnapshots() {
        val first = MessageImageRequest(messageId = "one")
        val second = MessageImageRequest(messageId = "two")
        fun snapshot(request: MessageImageRequest, byte: Byte) {
            cache.store("host", "/repo", request.cacheKey("chat", workspace),
                RichData(byteArrayOf(byte), "image/png", "file.png"), cache.generation)
        }
        snapshot(first, 1)
        snapshot(second, 2)
        val original = first.cached(cache, "host", "/repo", workspace, "chat")!!
        assertEquals("file.png", original.name)
        assertArrayEquals(byteArrayOf(1), original.bytes)
        assertArrayEquals(byteArrayOf(2), second.cached(cache, "host", "/repo", workspace, "chat")!!.bytes)
        assertNull(first.cached(cache, "host", "/repo", workspace, "other"))
        assertNull(first.cached(cache, "host", "/other", workspace, "chat"))
        assertNull(first.cached(cache, "other", "/repo", workspace, "chat"))
        assertNull(cache.read("host", "/repo", workspace.path, FILE_PREVIEW_LIMIT))
        cache.clear("host")
        assertNull(first.cached(cache, "host", "/repo", workspace, "chat"))
    }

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
