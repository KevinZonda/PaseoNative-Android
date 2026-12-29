package com.kevinzonda.paseo.core.storage

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.uuid
import com.kevinzonda.paseo.id
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray

internal class DeviceCipher(private val key: () -> SecretKey) {
    fun encrypt(name: String, data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        c.updateAAD(name.toByteArray())
        return c.iv + c.doFinal(data)
    }

    fun decrypt(name: String, data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        c.updateAAD(name.toByteArray())
        return c.doFinal(data, 12, data.size - 12)
    }
}

internal data class Conversation(val host: String, val workspace: String, val agent: String)

internal data class Directory(
    val work: List<Json>,
    val agents: List<Json>,
    val time: Long = System.currentTimeMillis(),
)

// Legacy spots only have a reverse list offset. New ones also record how far the
// first unobscured line is from the start of its row (or Markdown block).
internal data class ReadingSpot(
    val row: String,
    val offset: Int,
    val top: Int? = null,
    val block: Int = -1,
)

/**
 * One encrypted index per paired host, plus one atomic document per visited conversation. Serial
 * disk access is owned by PaseoModel. Never derive a file path from a server string. Every file,
 * including the temporary file, contains only authenticated ciphertext.
 */
internal class OfflineStore(
    private val base: File,
    private val cipher: DeviceCipher,
    private val budget: Long = 64L * 1024 * 1024,
) {
    // During streaming only this chat's ciphertext changes. Remember the size of
    // everything else, not an index of every file on every host.
    private class ActiveChat(val file: File, val otherBytes: Long) {
        var revision = diskRevision
        var prefix: History.Prefix? = null
        var agents: WeakReference<List<Json>>? = null
        var ids: Set<String> = emptySet()

        fun remember(directory: List<Json>, cached: Set<String>) {
            agents = WeakReference(directory)
            ids = cached
        }
    }

    private var active: ActiveChat? = null

    private fun activeIn(dir: File) =
        active?.takeIf { it.revision == diskRevision && it.file.parentFile == dir }

    private fun invalidate() {
        diskRevision++
        active = null
    }

    private fun digest(vararg fields: String) =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                MessageDigest.getInstance("SHA-256")
                    .digest(JSONArray(fields.toList()).toString().toByteArray())
            )

    private fun root(host: String) = File(base, digest(host))

    private fun file(key: Conversation, suffix: String = "chat") =
        File(root(key.host), digest(key.workspace, key.agent) + "." + suffix)

    private fun label(f: File) = "offline/1/" + f.parentFile!!.name + "/" + f.name

    private fun save(f: File, j: Json) = save(f, arrayOf(j.toString().toByteArray()))

    private fun save(f: File, parts: Array<ByteArray>): Long {
        val parent = f.parentFile!!
        if (!parent.isDirectory) check(parent.mkdirs())
        require(parts.sumOf { it.size.toLong() } <= MAX_CLEAR)
        val compressed =
            ByteArrayOutputStream()
                .also { out -> GZIPOutputStream(out).use { gzip -> parts.forEach { gzip.write(it) } } }
                .toByteArray()
        val sealed = cipher.encrypt(label(f), compressed)
        val tmp = File(parent, f.name + ".tmp")
        try {
            FileOutputStream(tmp).use { stream ->
                stream.write(sealed)
                stream.fd.sync()
            }
            Files.move(
                tmp.toPath(),
                f.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } finally {
            tmp.delete()
        }
        return sealed.size.toLong()
    }

    private fun load(f: File): Json? {
        if (!f.isFile) return null
        require(f.length() in 28..MAX_CLEAR + 65536L)
        val compressed = cipher.decrypt(label(f), f.readBytes())
        val bytes = GZIPInputStream(compressed.inputStream()).use { it.readNBytes(MAX_CLEAR + 1) }
        require(bytes.size <= MAX_CLEAR)
        return Json(bytes.decodeToString())
    }

    private class Checkpoint(val delta: DirectoryDelta, var ids: Set<String>, var revision: Long)
    private val checkpoints = LinkedHashMap<String, Checkpoint>(4, .75f, true)
    private val writer = Any()

    fun loadDirectory(host: String): Directory? {
        val dir = root(host)
        val j = load(File(dir, "index")) ?: return null
        val base = Directory(j.rows("work"), j.rows("agents"), j.getLong("time"))
        val checkpoint = j.str("checkpoint")
        if (checkpoint.isEmpty()) return base // Original v1 index.
        val patch = load(File(dir, "updates")) ?: return base
        // A crash after committing a new index can leave the old update behind.
        return if (patch.str("checkpoint") == checkpoint) base.updated(patch) else base
    }

    fun saveDirectory(host: String, data: Directory): Set<String> {
        val dir = root(host)
        // Another model can own the serial dispatcher between two of our writes.
        if (directoryWriter !== writer) {
            checkpoints.clear()
            directoryWriter = writer
        }
        val previous = checkpoints[host]
        if (previous != null) {
            val update = previous.delta.encode(data)
            if (update != null) {
                save(File(dir, "updates"), arrayOf(update))
                if (previous.revision != diskRevision) {
                    // A history write (including from an older model) may have
                    // added a chat that isn't part of this directory.
                    previous.ids = prune(dir, data.agents)
                    previous.revision = diskRevision
                }
                activeIn(dir)?.remember(data.agents, previous.ids)
                return previous.ids
            }
        }

        checkpoints.remove(host)
        val id = uuid()
        val bytes = data.checkpoint(id).toString().toByteArray()
        save(File(dir, "index"), arrayOf(bytes))
        Files.deleteIfExists(File(dir, "updates").toPath())
        val cached = prune(dir, data.agents)
        if (bytes.size <= MAX_CLEAR / 2) {
            checkpoints[host] = Checkpoint(DirectoryDelta(id, data), cached, diskRevision)
            if (checkpoints.size > 3) checkpoints.remove(checkpoints.keys.first())
        }
        activeIn(dir)?.remember(data.agents, cached)
        return cached
    }

    private fun prune(dir: File, agents: List<Json>): Set<String> {
        val keep = agents.associate { digest(it.str("workspaceId"), it.id) to it.id }
        val cached = mutableSetOf<String>()
        val files = dir.listFiles() ?: return emptySet()
        files.forEach { f ->
            if (f.name == "index" || f.name == "updates") return@forEach
            val id = keep[f.nameWithoutExtension]
            if (id == null) {
                if (f.extension == "chat") invalidate()
                Files.deleteIfExists(f.toPath())
            } else if (f.extension == "chat") cached.add(id)
        }
        return cached
    }

    fun cached(host: String, agents: List<Json>): Set<String> {
        val dir = root(host)
        val chat = activeIn(dir)
        // HostSession publishes a new list on directory changes. Don't keep old payloads alive.
        if (chat != null && chat.agents?.get() === agents) return chat.ids
        val names = dir.list()?.toHashSet() ?: return emptySet()
        val ids = agents
            .filter { digest(it.str("workspaceId"), it.id) + ".chat" in names }
            .map { it.id }
            .toSet()
        chat?.remember(agents, ids)
        return ids
    }

    fun loadHistory(key: Conversation) = load(file(key))?.let(History::decode)

    fun saveHistory(key: Conversation, history: History): Boolean {
        val f = file(key)
        val previous = active?.takeIf { it.revision == diskRevision && it.file == f }
        // Invalidate before writing. A failed write or partial eviction must force a rescan.
        invalidate()
        val prefix = history.prefix(previous?.prefix)
        val bytes = if (prefix == null) save(f, history.encode()) else save(f, history.encodeParts(prefix))
        // Large windows are still saved intact, but don't pin a second large copy in memory.
        val retained = prefix?.takeIf { it.bytes.size <= 2 * 1024 * 1024 }
        if (previous != null && (previous.otherBytes == 0L || previous.otherBytes + bytes <= budget)) {
            // Replacing the current document without eviction preserves membership.
            for (checkpoint in checkpoints.values) {
                if (checkpoint.revision == previous.revision) checkpoint.revision = diskRevision
            }
            previous.revision = diskRevision
            previous.prefix = retained
            active = previous
            return false
        }
        // Bound each host independently. Keep the active conversation when evicting older ones.
        val others =
            f.parentFile!!.listFiles()?.filter { it.extension == "chat" && it != f } ?: return false
        var otherBytes = others.sumOf { it.length() }
        val over = otherBytes + bytes > budget
        if (over) {
            // Read each timestamp once, outside the sort comparator.
            val oldestFirst = others.map { it to it.lastModified() }.sortedBy { it.second }
            for ((old, _) in oldestFirst) {
                if (otherBytes + bytes <= budget) break
                otherBytes -= old.length()
                Files.deleteIfExists(old.toPath())
                Files.deleteIfExists(File(old.parentFile, old.nameWithoutExtension + ".pos").toPath())
            }
        }
        active = ActiveChat(f, otherBytes).also { it.prefix = retained }
        return over && others.isNotEmpty()
    }

    fun saveSpot(key: Conversation, spot: ReadingSpot?) {
        val f = file(key, "pos")
        if (spot == null) Files.deleteIfExists(f.toPath())
        else if (file(key).isFile) save(f, json(
            "row" to spot.row, "offset" to spot.offset, "top" to spot.top, "block" to spot.block,
        ))
    }

    fun loadSpot(key: Conversation) =
        load(file(key, "pos"))?.let {
            ReadingSpot(
                it.getString("row"), it.getInt("offset").coerceAtLeast(0),
                if (it.isNull("top")) null else it.getInt("top"), it.optInt("block", -1),
            )
        }

    fun clear(host: String) {
        checkpoints.remove(host)
        directoryWriter = null
        invalidate()
        val dir = root(host)
        dir.listFiles()?.forEach { Files.deleteIfExists(it.toPath()) }
        try {
            Files.deleteIfExists(dir.toPath())
        } catch (e: java.nio.file.DirectoryNotEmptyException) {
            // On Windows a file can be pending deletion after it left the directory listing.
            // An empty host folder contains no cache. Never hide a surviving entry.
            if (dir.list()?.isEmpty() != true) throw e
        }
    }

    private companion object {
        const val MAX_CLEAR = 16 * 1024 * 1024
        // All stores share the same serial disk dispatcher, including across model recreation.
        private var diskRevision = 0L
        private var directoryWriter: Any? = null
    }
}
