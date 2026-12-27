package com.kevinzonda.paseo

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal class RichResources(app: Application, storage: Storage) {
    val cache = RichResourceCache(File(app.cacheDir, "rich-v1"), storage.cipher)
    val readingPositions = FileReadingPositions()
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

/**
 * Capture the conversation and authenticated socket on Main before queueing. Cached bytes are only
 * a disconnected mode, never a fallback on a server denial.
 */
internal suspend fun loadRichResource(
    m: PaseoModel,
    target: RichTarget,
    allowExternal: Boolean = false,
    maxBytes: Int = RICH_MAX_BYTES,
): RichData =
    withContext(Dispatchers.Main.immediate) {
        require(maxBytes > 0)
        val link = RichLink(target, m.active?.uid, m.richCwd, m.agentId)
        validateTarget(target, link.cwd)
        if (!allowExternal && (target.external || target.outside)) throw IOException(ui("请先确认加载此资源"))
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
                hostResource &&
                    (m.rich.refused ||
                        link.uid == null ||
                        !m.hosts.any { it.uid == link.uid } ||
                        (socket != null && socket.host.uid != link.uid))
            )
                throw IOException(ui("请先连接并授权当前主机"))
        }
        loadPermit.withPermit {
            checkSource()
            val data =
                withContext(Dispatchers.IO) {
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
                        target.external -> loadPublicRich(target.path, limit)
                        else -> {
                            val uid = checkNotNull(link.uid)
                            val (base, path) = richHostPath(link.cwd, target)
                            val key = if (target.outside) target.path else path
                            if (socket == null) {
                                cache.read(uid, link.cwd, key, limit)
                                    ?: throw IOException(ui("当前离线，此文件尚未缓存或超过预览上限"))
                            } else {
                                val bytes =
                                    try {
                                        socket.richTransfers.read(base, path, limit)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: IOException) {
                                        cache.forget(uid, link.cwd, key)
                                        throw e
                                    }
                                ensureActive()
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
