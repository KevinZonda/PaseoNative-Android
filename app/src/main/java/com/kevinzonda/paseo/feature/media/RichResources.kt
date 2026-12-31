package com.kevinzonda.paseo.feature.media

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.FILE_PREVIEW_LIMIT
import com.kevinzonda.paseo.core.protocol.HostFileMissing
import com.kevinzonda.paseo.core.protocol.RICH_MAX_BYTES
import com.kevinzonda.paseo.core.protocol.workspacePath
import com.kevinzonda.paseo.core.storage.Storage
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.feature.composer.fileLimit
import com.kevinzonda.paseo.feature.composer.imageMimes
import com.kevinzonda.paseo.feature.files.FileReadingPositions
import com.kevinzonda.paseo.feature.files.isHtmlDocument
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import java.io.File
import java.io.IOException
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal class RichResources(app: Application, storage: Storage) {
    val cache = RichResourceCache(File(app.cacheDir, "rich-v1"), storage.cipher)
    val imageDecoder = RichImageDecoder(app)
    val missingImages = MissingImageHistory()
    val readingPositions = FileReadingPositions()
    var viewer by mutableStateOf<ImageViewerSession?>(null)

    fun closeViewer() {
        viewer?.expansion?.cancel()
        viewer = null
    }

    var link by mutableStateOf<RichLink?>(null)
    var refused by mutableStateOf(false)
}

internal val PaseoModel.richCwd
    get() = space?.cwd ?: agent?.cwd.orEmpty()

internal fun RichTarget.withPreviewType(mime: String, fileName: String = ""): RichTarget {
    // Metadata can only select a renderer. The original path, host and consent boundaries
    // must survive even when an uploaded file was renamed to an opaque server-side ID.
    if (kind == RichKind.BLOCKED || external || path.startsWith("data:", true)) return this
    val type = mime.substringBefore(';').trim().lowercase()
    val preview = when {
        type.startsWith("video/") -> RichKind.VIDEO
        type.startsWith("audio/") -> RichKind.AUDIO
        type.startsWith("image/") -> RichKind.IMAGE
        type == "application/pdf" -> RichKind.PDF
        kind == RichKind.FILE && isHtmlDocument(fileName, type) -> return copy(htmlAttachment = true)
        kind != RichKind.FILE || fileName.isBlank() -> return this
        else -> {
            val suffix = fileName.substringAfterLast('.', "")
            if (suffix.isEmpty() || !suffix.all { it.isLetterOrDigit() }) return this
            resolveRichTarget("file.$suffix", "").kind
        }
    }
    return copy(kind = preview)
}

// Upload receipts and directory entries carry literal paths. Preserve percent signs and
// hash characters before handing them to the same validator used for Markdown links.
private fun String.escapeFilePath() = replace("%", "%25").replace("#", "%23")

internal fun uploadedFileTarget(path: String, cwd: String, mime: String, name: String): RichTarget {
    val literal = path.length <= 8192 && (path.startsWith('/') || path.getOrNull(1) == ':' ||
        !path.substringBefore('/').contains(':'))
    return resolveRichTarget(if (literal) path.escapeFilePath() else path, cwd)
        .withPreviewType(mime, name)
}

// Directory entries are literal host paths, not Markdown. Never fetch a different path
// after resolving escapes, line references, schemes or parent segments.
internal fun workspaceMediaTarget(path: String, cwd: String, mime: String = ""): RichTarget? {
    if (cwd.isBlank()) return null
    val relative = workspacePath(path, cwd) ?: return null
    val literal = relative.escapeFilePath()
    val target = resolveRichTarget("./$literal", cwd).withPreviewType(mime)
    if (target.external || target.outside || target.path != relative) return null
    return when (target.kind) {
        RichKind.IMAGE, RichKind.VIDEO, RichKind.AUDIO, RichKind.PDF -> target
        else -> null
    }
}

internal data class RichLink(
    val target: RichTarget,
    val uid: String?,
    val cwd: String,
    val session: String,
) {
    fun matches(m: PaseoModel) = m.active?.uid == uid && m.richCwd == cwd && m.agentId == session
}

private val loadPermit = Semaphore(1)

private fun validateTarget(target: RichTarget, cwd: String) {
    fun matches(value: RichTarget): Boolean =
        value.kind != RichKind.BLOCKED &&
            value.path == target.path &&
            value.outside == target.outside &&
            value.external == target.external
    // A typed attachment may override a suffix-based kind, but never a route or boundary.
    if (
        target.kind == RichKind.BLOCKED ||
            !(matches(resolveRichTarget(target.raw, cwd)) ||
                matches(resolveRichTarget(target.raw, cwd, false)))
    )
        throw IOException(ui("不支持的链接或文件路径"))
}

internal fun openRichLink(m: PaseoModel, target: String) =
    openRichLink(m, resolveRichTarget(target, m.richCwd))

internal fun openRichLink(m: PaseoModel, target: RichTarget) {
    try {
        validateTarget(target, m.richCwd)
        m.rich.link = RichLink(target, m.active?.uid, m.richCwd, m.agentId)
    } catch (e: IOException) {
        m.report(e)
    }
}

internal fun richHostPath(cwd: String, target: RichTarget): Pair<String, String> {
    validateTarget(target, cwd)
    if (target.external || target.path.startsWith("data:", true)) throw IOException(ui("不是主机文件"))
    if (target.outside) {
        val parent = target.path.substringBeforeLast('/')
        val base = if (parent.isEmpty() || parent.endsWith(':')) parent + "/" else parent
        return base to target.path.substringAfterLast('/')
    }
    if (cwd.isBlank()) throw IOException(ui("无法确定当前工作区"))
    return cwd to target.path
}

// The upload namespace cannot shadow a host file, even if the receipt names an existing path.
private fun uploadKey(id: String, target: RichTarget): String? {
    if (id.isBlank() || id.length > 256 || '\u0000' in id || target.kind != RichKind.IMAGE ||
        target.external || target.path.startsWith("data:", true)) return null
    return "upload\u0000$id\u0000${target.path}"
}

internal fun RichResourceCache.storeUploadedImage(
    uid: String, cwd: String, receipt: Json, data: RichData, generation: Long,
) {
    val target = uploadedFileTarget(receipt.str("path"), cwd, data.mime, data.name)
    val key = uploadKey(receipt.id, target) ?: return
    if (data.mime !in imageMimes || data.bytes.size > fileLimit(data.mime)) return
    store(uid, cwd, key, data, generation)
}

internal class MessageImageRequest(
    val uploadId: String = "",
    val automatic: Boolean = false,
    val requested: Boolean = false,
    val messageId: String = "",
) {
    fun allowsFetch(target: RichTarget) = target.kind != RichKind.BLOCKED &&
        (requested || !target.external && !target.outside || automatic && target.kind == RichKind.IMAGE)

    // A generated path such as preview.png can refer to a different picture in every reply.
    // Keep the original host/workspace partition, and distinguish messages within it.
    fun cacheKey(session: String, target: RichTarget): String {
        if (messageId.isBlank() || session.isBlank() || target.external || target.outside ||
            target.path.startsWith("data:", true)) return target.path
        return "message\u0000${session.length}:$session${messageId.length}:$messageId\u0000/${target.path}"
    }

    fun cached(
        cache: RichResourceCache, uid: String, cwd: String, target: RichTarget, session: String = "",
    ): RichData? {
        if (requested || target.kind == RichKind.BLOCKED || target.path.startsWith("data:", true)) return null
        uploadKey(uploadId, target)?.let { key ->
            // Local photos can be up to 3 MiB. Host reads still obey the 2 MiB transfer limit.
            cache.read(uid, cwd, key, RICH_IMAGE_LIMIT)?.let { return it }
        }
        return cache.read(uid, cwd, cacheKey(session, target), if (target.external) RICH_IMAGE_LIMIT else FILE_PREVIEW_LIMIT)
    }
}

// Ordinary file previews remain live while connected. Only chat images prefer a local copy.
internal suspend fun loadRichResource(
    m: PaseoModel,
    target: RichTarget,
    allowExternal: Boolean = false,
    maxBytes: Int = RICH_MAX_BYTES,
): RichData = checkNotNull(readResource(m, target, allowExternal, maxBytes, null))

internal val RichTarget.retryableImage: Boolean
    get() = kind == RichKind.IMAGE && !external && !outside && !path.startsWith("data:", true)

// Lazy rows are disposed on scroll. Remember only the first miss, not the bytes,
// permissions or a coroutine. Re-entering the viewport still checks the file once.
internal class MissingImageHistory(private val clock: TimeSource = TimeSource.Monotonic) {
    private data class Key(val link: RichLink, val message: String)
    private val misses = LinkedHashMap<Key, kotlin.time.TimeMark>()

    fun elapsed(link: RichLink, message: String): Long {
        val key = Key(link, message)
        val start = misses.getOrPut(key) { clock.markNow() }
        if (misses.size > 128) misses.remove(misses.keys.first())
        return start.elapsedNow().inWholeMilliseconds
    }

    fun forget(link: RichLink, message: String) { misses.remove(Key(link, message)) }
    fun clear(uid: String) { misses.keys.removeAll { it.link.uid == uid } }
}

// Absolute offsets preserve the original backoff across lazy row disposal. Never
// hold the shared transfer permit while sleeping or retry errors other than ENOENT.
private val retryOffsetsMs = longArrayOf(2_000, 7_000, 22_000, 52_000, 112_000, 232_000, 412_000)

internal suspend fun retryMissingImage(
    target: RichTarget,
    wait: suspend (Long) -> Unit,
    elapsed: () -> Long = { 0L },
    read: suspend () -> RichData?,
): RichData? {
    if (!target.retryableImage) return read()
    var previous = 0L
    while (true) {
        try {
            return read()
        } catch (missing: HostFileMissing) {
            val age = maxOf(previous, elapsed())
            val next = retryOffsetsMs.firstOrNull { it > age } ?: throw missing
            wait(next - age)
            previous = next
        }
    }
}

// Null means a local miss that needs a tap. No remote read has taken place.
internal suspend fun MessageImageRequest.load(
    m: PaseoModel, target: RichTarget, wait: suspend (millis: Long, elapsed: Long) -> Unit,
): RichData? {
    val link = RichLink(target, m.active?.uid, m.richCwd, m.agentId)
    val socket = m.daemon
    val generation = m.rich.cache.generation
    val history = m.rich.missingImages
    val message = messageId.ifEmpty { uploadId }
    if (requested && target.retryableImage) history.forget(link, message)
    fun age() = history.elapsed(link, message)
    val result = retryMissingImage(target, { wait(it, age()) }, ::age) {
        if (!link.matches(m) || generation != m.rich.cache.generation || socket !== m.daemon)
            throw IOException(ui("会话或连接已变更，请重试"))
        readResource(m, target, allowsFetch(target), RICH_IMAGE_LIMIT, this)
    }
    if (target.retryableImage) history.forget(link, message)
    return result
}

private suspend fun readResource(
    m: PaseoModel, target: RichTarget, allowExternal: Boolean, maxBytes: Int, image: MessageImageRequest?,
): RichData? =
    withContext(Dispatchers.Main.immediate) {
        require(maxBytes > 0)
        val link = RichLink(target, m.active?.uid, m.richCwd, m.agentId)
        validateTarget(target, link.cwd)
        if (image == null && !allowExternal && (target.external || target.outside))
            throw IOException(ui("请先确认加载此资源"))
        val cache = m.rich.cache
        val generation = cache.generation
        val socket = m.daemon
        val inline = target.path.startsWith("data:", true)
        val hostResource = !inline && !target.external
        val limit = minOf(maxBytes, if (hostResource) FILE_PREVIEW_LIMIT else RICH_MAX_BYTES)
        fun checkSource() {
            if (
                !link.matches(m) ||
                    generation != cache.generation ||
                    hostResource && socket !== m.daemon
            )
                throw IOException(ui("会话或连接已变更，请重试"))
            if (
                (hostResource || image != null && target.external) &&
                    (m.rich.refused ||
                        link.uid == null ||
                        !m.hosts.any { it.uid == link.uid } ||
                        (socket != null && socket.host.uid != link.uid))
            )
                throw IOException(ui("请先连接并授权当前主机"))
        }
        // A slow remote download must not block local previews or the tap-to-load prompt.
        if (image != null && !inline) {
            checkSource()
            val cached = withContext(Dispatchers.IO) {
                image.cached(cache, checkNotNull(link.uid), link.cwd, target, link.session)
            }
            checkSource()
            if (cached != null || !allowExternal) return@withContext cached
        }
        loadPermit.withPermit {
            checkSource()
            val data =
                withContext(Dispatchers.IO) transfer@ {
                    when {
                        inline -> {
                            val mime =
                                target.path.substringBefore(';').substringAfter(':').lowercase()
                            RichData(
                                limitedBase64(target.path.substringAfter(','), limit),
                                mime,
                                "image." + mime.substringAfter('/'),
                            )
                        }
                        target.external -> {
                            val data = loadPublicRich(target.path, limit)
                            if (image != null) {
                                data.image
                                withContext(Dispatchers.Main.immediate) { checkSource() }
                                runCatching { cache.store(checkNotNull(link.uid), link.cwd, target.path, data, generation) }
                            }
                            data
                        }
                        else -> {
                            val uid = checkNotNull(link.uid)
                            val (base, path) = richHostPath(link.cwd, target)
                            val key = image?.cacheKey(link.session, target) ?: target.path
                            // Before per-message snapshots, only an unversioned copy may exist.
                            fun legacy() = if (key != target.path) cache.read(uid, link.cwd, target.path, limit) else null
                            if (socket == null) {
                                cache.read(uid, link.cwd, key, limit) ?: legacy()
                                    ?: throw IOException(ui("当前离线，此文件尚未缓存或超过预览上限"))
                            } else {
                                val bytes =
                                    try {
                                        socket.richTransfers.readPreview(base, path, limit)
                                    } catch (e: IOException) {
                                        // A failed refresh must not erase a previous chat snapshot.
                                        if (image == null) cache.forget(uid, link.cwd, key)
                                        else if (e is HostFileMissing && !image.requested)
                                            legacy()?.let { return@transfer it }
                                        throw e
                                    }
                                ensureActive()
                                if (image != null) bytes.image
                                withContext(Dispatchers.Main.immediate) { checkSource() }
                                // Unavailable Keystore or a full cache must not prevent online
                                // viewing.
                                runCatching { cache.store(uid, link.cwd, key, bytes, generation) }
                                bytes
                            }
                        }
                    }
                }
            checkSource()
            data
        }
    }
