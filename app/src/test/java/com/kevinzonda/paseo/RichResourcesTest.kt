package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.FILE_PREVIEW_LIMIT
import com.kevinzonda.paseo.core.protocol.RICH_MAX_BYTES
import com.kevinzonda.paseo.core.protocol.RichTransfers
import com.kevinzonda.paseo.core.protocol.exceedsPreview
import com.kevinzonda.paseo.core.storage.DeviceCipher
import com.kevinzonda.paseo.feature.files.PreviewTooLarge
import com.kevinzonda.paseo.feature.media.*
import java.io.File
import java.io.IOException
import java.net.InetAddress
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RichResourcesTest {
    @get:Rule val temp = TemporaryFolder()
    private val cipher = DeviceCipher { SecretKeySpec(ByteArray(32) { it.toByte() }, "AES") }

    @Test
    fun windowsAndPosixAnchors() {
        val root = "c:\\dev\\repo"
        val file = resolveRichTarget("file:///C:/dev/Repo/src/%E6%B5%8B%20a+b.kt#L2C3-L8", root)
        assertEquals("src/测 a+b.kt", file.path)
        assertEquals(2, file.lineStart)
        assertEquals(8, file.lineEnd)
        assertFalse(file.outside)
        assertEquals(root to "src/测 a+b.kt", richHostPath(root, file))
        assertEquals("x.ts", resolveRichTarget("C:\\dev\\repo\\x.ts:25:12", root).path)
        assertEquals("x.ts", resolveRichTarget("file://localhost/src/x.ts", "/src").path)
        for (suffix in listOf(":2-8", ":2:4-8:3", "(2,4-8,3)", " lines 2-8", "#L2-8")) {
            val value = resolveRichTarget("lib/main.kt" + suffix, "/src", false)
            assertEquals(2, value.lineStart)
            assertEquals(8, value.lineEnd)
        }
    }

    @Test
    fun filesAreNeverLocal() {
        val target = resolveRichTarget("sandbox:/tmp/demo.pdf", "/tmp/project")
        assertTrue(target.outside)
        assertFalse(target.external)
        assertEquals(RichKind.PDF, target.kind)
        assertEquals("/tmp" to "demo.pdf", richHostPath("/tmp/project", target))
        val uploaded =
            resolveRichTarget("file:///C:/Users/me/.paseo/paseo-attachments/A.PNG", "C:/repo")
        assertTrue(uploaded.outside)
        assertEquals(
            "C:/Users/me/.paseo/paseo-attachments" to "A.PNG",
            richHostPath("C:/repo", uploaded),
        )
        assertThrows(IOException::class.java) {
            richHostPath("/tmp/project", target.copy(outside = false))
        }
        assertTrue(resolveRichTarget("/tmp/project2/avatar.png", "/tmp/project").outside)
        assertTrue(resolveRichTarget("/TMP/project/avatar.png", "/tmp/project").outside)
        assertEquals("a.md", resolveRichTarget("/a.md", "/").path)
        assertEquals("lib/a.md", resolveRichTarget("./src/../lib/a.md", "/project").path)
        assertEquals("a%20b.kt", resolveRichTarget("a%20b.kt", "/project", false).path)
        assertEquals(RichKind.BLOCKED, resolveRichTarget("not.a.path", "/project", false).kind)
    }

    @Test
    fun unsafePathsBlocked() {
        for (path in
            listOf(
                "javascript:alert(1)",
                "javascript:123",
                "tel:123",
                "content://downloads/path",
                "intent://camera",
                "data:text/html;base64,AA==",
                "http://user@foo.com",
                "https:///foo",
                "https://a.com\\@b.com",
                "//server/share/file.png",
                "\\\\evil\\a.png",
                "file://hostname/etc/passwd",
                "sandbox://foo",
                "%2e%2e%2fprivate.txt",
                "../a",
                "a/../../b",
                "a\\..\\..\\b",
                "%00file",
                "%5C%5Cserver%5Cfile",
                "a.kt#L0",
                "a.kt#L81-6",
                "a.kt#L9999999999999",
                "foo.txt:3-1",
                "C:temp",
                "NUL.txt",
                "C:/repo/.. /x",
                "C:/repo/a.txt:stream",
            )) assertEquals(path, RichKind.BLOCKED, resolveRichTarget(path, "C:/repo").kind)
    }

    @Test
    fun urlsAndEmbeddedImages() {
        val remote = resolveRichTarget("https://example.org/video.MP4?size=1#L23", "/dev")
        assertTrue(remote.external)
        assertEquals(RichKind.VIDEO, remote.kind)
        assertNull(remote.lineStart)
        assertEquals(RichKind.WEB, resolveRichTarget("www.example.com/src.ts#L2", "/").kind)
        val image = resolveRichTarget("data:image/png;base64,AAAA", "")
        assertEquals(RichKind.IMAGE, image.kind)
        assertFalse(image.external || image.outside)
        assertThrows(IOException::class.java) { limitedBase64("AAAA", 2) }
        assertThrows(IOException::class.java) { limitedBase64("!!!!", 8) }
        assertEquals(3, limitedBase64("AAAA", 3).size)
    }

    @Test
    fun privateLiteralsFailBeforeNetwork() = runBlocking {
        val cause = runCatching { loadPublicRich("http://127.0.0.1/test", 1024) }.exceptionOrNull()
        assertTrue(cause is IOException && cause.message == "禁止加载本地或专用地址")
    }

    @Test
    fun publicAddressesOnly() {
        for (host in
            listOf(
                "127.0.0.1",
                "172.16.4.55",
                "192.168.1.1",
                "169.254.169.254",
                "100.75.1.4",
                "0.0.0.0",
                "::1",
                "fd01::abc",
                "::ffff:127.0.0.1",
            )) assertFalse(richPublicAddress(InetAddress.getByName(host)))
        assertTrue(richPublicAddress(InetAddress.getByName("1.1.1.1")))
    }

    @Test
    fun ciphertextIsScopedAuthenticatedAndCanBeCleared() {
        val cache = RichResourceCache(temp.root, cipher)
        val value = RichData("private photo bytes".toByteArray(), "image/png", "secret.png")
        val generation = cache.generation
        cache.store("my-host", "/work", "secret.png", value, generation)
        val original = temp.root.walk().single { it.isFile }
        assertFalse(original.name.contains("secret"))
        assertFalse(original.readText(Charsets.ISO_8859_1).contains("private photo bytes"))
        assertArrayEquals(value.bytes, cache.read("my-host", "/work", "secret.png", 1024)!!.bytes)
        assertNull(cache.read("my-host", "/other", "secret.png", 1024))
        assertNull(cache.read("other-host", "/work", "secret.png", 1024))
        cache.store("other-host", "/work", "secret.png", value, generation)
        val other = temp.root.walk().single { it.isFile && it != original }
        original.copyTo(other, overwrite = true)
        assertNull(cache.read("other-host", "/work", "secret.png", 1024))
        cache.invalidate()
        cache.clear("my-host")
        cache.store("my-host", "/work", "secret.png", value, generation)
        assertNull(cache.read("my-host", "/work", "secret.png", 1024))
    }

    @Test
    fun boundedCache() {
        val cache = RichResourceCache(temp.root, cipher, budget = 137, maxEntries = 3)
        repeat(9) { i ->
            val value = RichData(ByteArray(14), "image/png", "x")
            cache.store("host", "cwd", i.toString(), value, cache.generation)
        }
        val files = temp.root.walk().filter { it.isFile }.toList()
        assertTrue(files.size in 1..3)
        assertTrue(files.sumOf { it.length() } <= 137)
    }

    private class CacheRoot(folder: File) : File(folder.path) {
        var scans = 0
        var unavailable = false
        override fun listFiles(): Array<File>? {
            scans++
            return if (unavailable) null else super.listFiles()
        }
    }

    private fun RichResourceCache.put(path: String, size: Int = 12, host: String = "host") {
        store(host, "cwd", path, RichData(ByteArray(size), "image/png", path), generation)
    }

    @Test
    fun storesScanOnceAndEvictInAccessOrderAcrossModels() {
        val root = CacheRoot(temp.root)
        val cache = RichResourceCache(root, cipher, maxEntries = 2)
        val other = RichResourceCache(root, cipher, maxEntries = 2)
        cache.put("a")
        other.put("b")
        assertNotNull(cache.read("host", "cwd", "a", 12))
        // A read rejected by the caller's byte limit must not refresh recency.
        assertNull(cache.read("host", "cwd", "b", 1))
        other.put("c")
        assertNull(cache.read("host", "cwd", "b", 12))
        assertNotNull(cache.read("host", "cwd", "a", 12))
        repeat(12) { cache.put("c") }
        assertEquals(1, root.scans)
    }

    @Test
    fun coldIndexRespectsExistingFilesAndRetriesAfterScanFailure() {
        val root = CacheRoot(temp.root)
        val cache = RichResourceCache(root, cipher, maxEntries = 2)
        cache.put("a")
        val first = temp.root.walk().single { it.isFile }
        cache.put("b")
        assertTrue(first.setLastModified(1_600_000_000_000))
        cache.clear("unused")
        root.unavailable = true
        assertNotNull(cache.read("host", "cwd", "b", 12))
        assertThrows(IOException::class.java) { cache.put("c") }
        root.unavailable = false
        cache.put("c")
        assertNull(cache.read("host", "cwd", "a", 12))
        assertNotNull(cache.read("host", "cwd", "b", 12))
        assertNotNull(cache.read("host", "cwd", "c", 12))
        assertEquals(3, root.scans)
    }

    @Test
    fun overwriteAndRemovalAccountForCiphertextExactlyOnce() {
        // One-byte MIME length, nine MIME bytes and 28 encryption bytes per entry.
        val cache = RichResourceCache(temp.root, cipher, budget = 100)
        cache.put("a", size = 40)
        cache.put("a")
        cache.put("b")
        assertEquals(2, temp.root.walk().count { it.isFile })
        cache.forget("host", "cwd", "b")
        cache.put("c", host = "other")
        assertNotNull(cache.read("host", "cwd", "a", 12))
        cache.clear("other")
        cache.put("d")
        assertNotNull(cache.read("host", "cwd", "a", 12))
        cache.put("a", size = 13)
        assertNull(cache.read("host", "cwd", "d", 12))
        assertEquals(13, cache.read("host", "cwd", "a", 13)!!.bytes.size)
    }

    @Test
    fun corruptOrReclaimedFilesDoNotEvictLiveEntries() {
        val cache = RichResourceCache(temp.root, cipher, maxEntries = 2)
        cache.put("a")
        val first = temp.root.walk().single { it.isFile }
        cache.put("b")
        val second = temp.root.walk().single { it.isFile && it != first }
        second.writeBytes(byteArrayOf(1))
        assertNull(cache.read("host", "cwd", "b", 12))
        cache.put("c")
        assertNotNull(cache.read("host", "cwd", "a", 12))
        assertTrue(first.delete())
        assertNull(cache.read("host", "cwd", "a", 12))
        cache.put("d")
        assertNotNull(cache.read("host", "cwd", "c", 12))
        assertNotNull(cache.read("host", "cwd", "d", 12))
    }

    private fun frame(id: String, op: Int, body: ByteArray = byteArrayOf()) =
        byteArrayOf(op.toByte(), id.length.toByte()) + id.toByteArray() + body

    private fun begin(id: String, size: Int): ByteArray {
        val header =
            json("mime" to "application/pdf", "encoding" to "binary", "size" to size)
                .toString()
                .toByteArray()
        return frame(id, 16, byteArrayOf(0, header.size.toByte()) + header)
    }

    @Test
    fun interleavedStreamsWithCancellation() = runBlocking {
        val ids = mutableListOf<String>()
        val reads = RichTransfers { type, fields ->
            assertEquals("file_explorer_request", type)
            assertTrue(fields.getBoolean("acceptBinary"))
            assertEquals(5, fields.getInt("maxBytes"))
            ids.add(fields.getString("requestId"))
        }
        val a = async(start = CoroutineStart.UNDISPATCHED) { reads.read("/repo", "a.pdf", 5) }
        val b = async(start = CoroutineStart.UNDISPATCHED) { reads.read("/repo", "b.pdf", 5) }
        reads.frame(begin(ids[0], 3))
        reads.frame(begin(ids[1], 4))
        reads.frame(frame(ids[1], 17, byteArrayOf(5, 8)))
        a.cancelAndJoin()
        reads.frame(frame(ids[0], 17, byteArrayOf(7, 8, 9)))
        reads.frame(frame(ids[1], 17, byteArrayOf(6, 4)))
        reads.frame(frame(ids[1], 18))
        assertArrayEquals(byteArrayOf(5, 8, 6, 4), b.await().bytes)
        assertEquals("b.pdf", b.await().name)
    }

    @Test
    fun malformedAndTruncatedFilesAreNotDelivered() = runBlocking {
        for (variant in 0..6) {
            lateinit var reads: RichTransfers
            reads = RichTransfers { _, fields ->
                val id = fields.getString("requestId")
                when (variant) {
                    0 -> reads.frame(begin(id, 9))
                    1 -> reads.frame(frame(id, 17, byteArrayOf(1)))
                    2 -> {
                        reads.frame(begin(id, 3))
                        reads.frame(frame(id, 18))
                    }
                    3 -> {
                        reads.frame(begin(id, 2))
                        reads.frame(frame(id, 17, byteArrayOf(1, 2, 3)))
                    }
                    4 -> reads.response(id, json("error" to "Permission denied"))
                    5 -> reads.close()
                    else ->
                        reads.response(id, json("file" to json("size" to 1, "encoding" to "none")))
                }
            }
            val err = runCatching {
                withTimeout(900) { reads.read("/repo", "a.pdf", 4) }
            }.exceptionOrNull()
            assertTrue(err is IOException)
        }
    }

    @Test
    fun filePreviewBoundaryAndRemoteRejection() = runBlocking {
        assertFalse(exceedsPreview(2L * 1024 * 1024))
        assertTrue(exceedsPreview(2L * 1024 * 1024 + 1))
        lateinit var reads: RichTransfers
        reads = RichTransfers { _, request ->
            assertEquals(FILE_PREVIEW_LIMIT, request.getInt("maxBytes"))
            val id = request.getString("requestId")
            if (request.str("path") == "known") reads.frame(begin(id, FILE_PREVIEW_LIMIT + 1))
            else reads.response(id, json("error" to "File is too large to display"))
        }
        for (path in listOf("known", "unknown")) {
            val result = runCatching { reads.readPreview("cwd", path, FILE_PREVIEW_LIMIT) }
            assertTrue(result.exceptionOrNull() is PreviewTooLarge)
        }
    }

    @Test
    fun downloadsStreamPastMemoryLimitAndCheckFinalSize() = runBlocking {
        val chunk = ByteArray(65536) { it.toByte() }
        val count = RICH_MAX_BYTES / chunk.size + 1
        lateinit var reads: RichTransfers
        reads = RichTransfers { _, request ->
            assertFalse(request.has("maxBytes"))
            assertTrue(request.getBoolean("acceptBinary"))
            val id = request.getString("requestId")
            val size = request.getString("path").toInt()
            reads.frame(begin(id, size))
            if (size > 0) repeat(count) { reads.frame(frame(id, 17, chunk)) }
            reads.frame(frame(id, 18))
        }
        val output = temp.newFile()
        suspend fun download(size: Int) {
            output.outputStream().use { reads.download("cwd", size.toString(), it) { _, _ -> } }
        }
        download(0)
        assertEquals(0L, output.length())
        val size = chunk.size * count
        download(size)
        assertEquals(size.toLong(), output.length())
        output.inputStream().use { input ->
            repeat(count) { assertArrayEquals(chunk, input.readNBytes(chunk.size)) }
        }
        assertTrue(runCatching { download(size + 1) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { download(size - 1) }.exceptionOrNull() is IOException)
    }

    @Test
    fun cancellingDownloadStopsWritesAndIgnoresLateFrames() = runBlocking {
        var id = ""
        val reads = RichTransfers { _, request -> id = request.getString("requestId") }
        val output = java.io.ByteArrayOutputStream()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            reads.download("cwd", "file", output) { _, _ -> }
        }
        reads.frame(begin(id, 2))
        reads.frame(frame(id, 17, byteArrayOf(4)))
        job.cancelAndJoin()
        reads.frame(frame(id, 17, byteArrayOf(5)))
        reads.frame(frame(id, 18))
        assertArrayEquals(byteArrayOf(4), output.toByteArray())
    }

    @Test
    fun legacyFileFallback() = runBlocking {
        lateinit var reads: RichTransfers
        reads = RichTransfers { _, fields ->
            val id = fields.getString("requestId")
            reads.response(
                id,
                json(
                    "file" to
                        json(
                            "mimeType" to "image/png",
                            "encoding" to "base64",
                            "content" to "QUJD",
                            "size" to 3,
                        )
                ),
            )
        }
        assertEquals("ABC", reads.read("cwd", "a.png", 4).bytes.decodeToString())
        val output = java.io.ByteArrayOutputStream()
        reads.download("cwd", "a.png", output) { _, _ -> }
        assertEquals("ABC", output.toByteArray().decodeToString())
    }

    @Test
    fun binaryAndOversizedLines() {
        assertThrows(IOException::class.java) {
            richTextLines(RichData(byteArrayOf(0), "binary", "a"))
        }
        val text =
            richTextLines(
                RichData(("line 1\r\n" + "a".repeat(9999)).toByteArray(), "text/plain", "a")
            )
        assertEquals(2, text.size)
        assertTrue(text.last().length < 8300)
    }

    @Test
    fun readOnlyFixtureFile() {
        assumeTrue(System.getenv("PN_FIXTURE") == "1")
        runBlocking {
            val host =
                Host.create(
                    "fixture",
                    parseEndpoint("127.0.0.1:" + (System.getenv("PN_PORT") ?: "7864")),
                )
            val daemon = Daemon(host, { _, _ -> })
            try {
                daemon.connect()
                daemon.subscribeSession()
                val cwd =
                    daemon
                        .rpc("fetch_workspaces_request", json("subscribe" to Json()))
                        .rows("entries")
                        .first()
                        .getString("workspaceDirectory")
                assertTrue(cwd.contains("paseo-native-test-"))
                val text =
                    daemon
                        .rpc(
                            "file_explorer_request",
                            json(
                                "cwd" to cwd,
                                "path" to "README.md",
                                "mode" to "file",
                                "acceptBinary" to false,
                            ),
                        )
                        .obj("file")
                        .getString("content")
                val data = daemon.richTransfers.read(cwd, "README.md", 1024 * 1024)
                assertTrue(data.bytes.isNotEmpty())
                assertEquals(text, data.bytes.decodeToString())
                val output = java.io.ByteArrayOutputStream()
                daemon.richTransfers.download(cwd, "README.md", output) { _, _ -> }
                assertArrayEquals(data.bytes, output.toByteArray())
            } finally {
                daemon.close()
            }
        }
    }
}
