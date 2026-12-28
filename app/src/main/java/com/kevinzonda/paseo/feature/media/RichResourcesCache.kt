package com.kevinzonda.paseo.feature.media

import com.kevinzonda.paseo.core.protocol.RICH_MAX_BYTES
import com.kevinzonda.paseo.core.storage.DeviceCipher
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

/**
 * Stored only under cacheDir. The daemon supplies no local path components. Both MIME and content
 * are authenticated against host, workspace and requested path.
 */
internal class RichResourceCache(
    private val root: File,
    private val cipher: DeviceCipher,
    private val budget: Long = 64L * 1024 * 1024,
    private val maxEntries: Int = 256,
) {
    private val epoch = AtomicLong()
    val generation
        get() = epoch.get()

    // A synchronous fence before queuing the IO purge. Never wait on a disk lock from Compose.
    fun invalidate() {
        epoch.incrementAndGet()
    }

    private fun digest(value: String) =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))

    private fun directory(uid: String) = File(root, digest(uid))

    private fun entry(uid: String, cwd: String, path: String) =
        File(directory(uid), digest(cwd + "\u0000" + path))

    private fun aad(file: File) = "rich.v1/" + file.parentFile!!.name + "/" + file.name

    @Synchronized
    fun read(uid: String, cwd: String, path: String, limit: Int): RichData? {
        val file = entry(uid, cwd, path)
        if (!file.isFile) return null
        if (file.length() > limit + 285L) return null
        return try {
            val data = cipher.decrypt(aad(file), file.readBytes())
            val n = data[0].toInt() and 255
            check(n in 1 until data.size)
            if (data.size - n - 1 > limit) return null
            file.setLastModified(System.currentTimeMillis())
            RichData(
                data.copyOfRange(n + 1, data.size),
                data.decodeToString(1, n + 1),
                path.substringAfterLast('/'),
            )
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    @Synchronized
    fun store(uid: String, cwd: String, path: String, data: RichData, expected: Long) {
        if (generation != expected || data.bytes.size > RICH_MAX_BYTES) return
        val mime = data.mime.toByteArray()
        if (mime.size !in 1..255) return
        val file = entry(uid, cwd, path)
        val sealed = cipher.encrypt(aad(file), byteArrayOf(mime.size.toByte()) + mime + data.bytes)
        if (sealed.size > budget || generation != expected) return
        file.parentFile!!.mkdirs()
        val temp = File.createTempFile("res", ".tmp", file.parentFile)
        try {
            FileOutputStream(temp).use { it.write(sealed) }
            if (generation != expected) return
            Files.move(
                temp.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } finally {
            temp.delete()
        }
        val all =
            root
                .listFiles()
                .orEmpty()
                .flatMap { it.listFiles().orEmpty().filter(File::isFile) }
                .sortedBy { it.lastModified() }
        var count = all.size
        var size = all.sumOf { it.length() }
        for (old in all) {
            if (size <= budget && count <= maxEntries) break
            val length = old.length()
            if (old.delete()) {
                size -= length
                count--
            }
        }
    }

    @Synchronized
    fun forget(uid: String, cwd: String, path: String) {
        entry(uid, cwd, path).delete()
    }

    @Synchronized
    fun clear(uid: String) {
        val folder = directory(uid)
        if (folder.exists()) check(folder.deleteRecursively())
    }
}
