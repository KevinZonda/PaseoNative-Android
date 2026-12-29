package com.kevinzonda.paseo.feature.media

import com.kevinzonda.paseo.core.protocol.RICH_MAX_BYTES
import com.kevinzonda.paseo.core.storage.DeviceCipher
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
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

    // Models may overlap during recreation. Share the disk lock and metadata, never the
    // cipher or plaintext. A cold read only touches mtime, so it needn't scan the cache.
    private object Disk {
        var index: Index? = null
    }

    private class Index(val root: File) {
        private val sizes = LinkedHashMap<File, Long>(16, .75f, true)
        private var bytes = 0L

        init {
            // Scan on the first write. Never retain an incomplete scan.
            fun File.children() = listFiles() ?: throw IOException("Cannot list resource cache")
            root.children().filter(File::isDirectory)
                .flatMap { it.children().filter(File::isFile) }
                .map { it to it.lastModified() }
                .sortedBy { it.second }
                .forEach { (file, _) -> touch(file, file.length()) }
        }

        fun touch(file: File, length: Long) {
            bytes += length - (sizes.put(file, length) ?: 0L)
        }

        fun remove(file: File) {
            bytes -= sizes.remove(file) ?: 0L
        }

        fun trim(budget: Long, maxEntries: Int) {
            if (bytes <= budget && sizes.size <= maxEntries) return
            val oldest = sizes.entries.iterator()
            while ((bytes > budget || sizes.size > maxEntries) && oldest.hasNext()) {
                val (file, length) = oldest.next()
                // Android may have already reclaimed this cache file independently.
                if (file.delete() || !file.exists()) {
                    bytes -= length
                    oldest.remove()
                }
            }
        }
    }

    private val index get() = Disk.index?.takeIf { it.root == root }

    fun read(uid: String, cwd: String, path: String, limit: Int): RichData? = synchronized(Disk) {
        val file = entry(uid, cwd, path)
        if (!file.isFile) {
            index?.remove(file)
            return@synchronized null
        }
        val length = file.length()
        if (length > limit + 285L) return@synchronized null
        try {
            val data = cipher.decrypt(aad(file), file.readBytes())
            val n = data[0].toInt() and 255
            check(n in 1 until data.size)
            if (data.size - n - 1 > limit) return@synchronized null
            file.setLastModified(System.currentTimeMillis())
            index?.touch(file, length)
            RichData(
                data.copyOfRange(n + 1, data.size),
                data.decodeToString(1, n + 1),
                path.substringAfterLast('/'),
            )
        } catch (_: Exception) {
            discard(file)
            null
        }
    }

    fun store(uid: String, cwd: String, path: String, data: RichData, expected: Long): Unit = synchronized(Disk) {
        if (generation != expected || data.bytes.size > RICH_MAX_BYTES) return@synchronized
        val mime = data.mime.toByteArray()
        if (mime.size !in 1..255) return@synchronized
        val file = entry(uid, cwd, path)
        val sealed = cipher.encrypt(aad(file), byteArrayOf(mime.size.toByte()) + mime + data.bytes)
        if (sealed.size > budget || generation != expected) return@synchronized
        file.parentFile!!.mkdirs()
        val lru = index ?: Index(root).also { Disk.index = it }
        val temp = File.createTempFile("res", ".tmp", file.parentFile)
        try {
            FileOutputStream(temp).use { it.write(sealed) }
            if (generation != expected) return@synchronized
            Files.move(
                temp.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (e: IOException) {
            Disk.index = null
            throw e
        } finally {
            temp.delete()
        }
        lru.touch(file, sealed.size.toLong())
        lru.trim(budget, maxEntries)
    }

    private fun discard(file: File) {
        if (file.delete() || !file.exists()) index?.remove(file)
    }

    fun forget(uid: String, cwd: String, path: String) = synchronized(Disk) {
        discard(entry(uid, cwd, path))
    }

    fun clear(uid: String): Unit = synchronized(Disk) {
        Disk.index = null
        val folder = directory(uid)
        // A pending file deletion on Windows can leave an empty host directory.
        // Only tolerate an empty directory, never an unreadable or surviving entry.
        if (folder.exists() && !folder.deleteRecursively() && folder.exists()) {
            check(folder.list()?.isEmpty() == true)
        }
    }
}
