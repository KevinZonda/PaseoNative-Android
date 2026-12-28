package com.kevinzonda.paseo.feature.composer

import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.media.RichData
import com.kevinzonda.paseo.feature.media.richCwd
import com.kevinzonda.paseo.feature.media.storeUploadedImage
import com.kevinzonda.paseo.ui
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray

internal const val FILE_LIMIT = 6
internal const val FILE_MIB = 1024 * 1024
internal val imageMimes = setOf("image/jpeg", "image/png", "image/webp", "image/gif")
internal const val RECENT_LIMIT = 180
// A single structured sort direction only applies to the last column on Android.
internal const val RECENT_SORT_ORDER = "date_added DESC, _id DESC"

internal enum class GalleryAccess { None, Selected, Photos, Videos, Full }

internal fun galleryAccess(images: Boolean, videos: Boolean, selected: Boolean) =
    when {
        images && videos -> GalleryAccess.Full
        selected -> GalleryAccess.Selected
        images -> GalleryAccess.Photos
        videos -> GalleryAccess.Videos
        else -> GalleryAccess.None
    }

internal fun pickerSlots(remaining: Int, selected: Int) =
    (remaining - selected).coerceIn(0, FILE_LIMIT)

internal fun String.safeAttachmentName(): String {
    val name = substringAfterLast('/')
        .substringAfterLast('\\')
        .filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
        .trim()
        .takeUnless { it.isEmpty() || it == "." || it == ".." } ?: "attachment"
    // Leave room for provider-added duplicate suffixes. Android filesystems bound UTF-8
    // bytes, so keep whole code points and reserve the real extension before shortening.
    val limit = 240
    val bytes = name.toByteArray()
    if (bytes.size <= limit) return name
    val dot = name.lastIndexOf('.')
    val suffix = if (dot > 0 && name.length - dot in 2..25 &&
        name.substring(dot + 1).all { it.isLetterOrDigit() }) name.substring(dot) else ""
    var end = limit - suffix.toByteArray().size
    while ((bytes[end].toInt() and 0xc0) == 0x80) end--
    return bytes.decodeToString(0, end).trimEnd() + suffix
}

internal fun fileLimit(mime: String) = (if (mime in imageMimes) 3 else 16) * FILE_MIB

internal const val INLINE_IMAGE_LIMIT = 10 * FILE_MIB

internal fun photoBudget(files: List<PendingFile>, replacing: PendingFile? = null, reserved: Int = 0): Int {
    val used = reserved + files.filterIsInstance<PendingFile.Photo>().sumOf { if (it === replacing) 0 else it.data.length }
    // Base64 expands each group of three input bytes to four characters.
    return minOf(fileLimit("image/png"), (INLINE_IMAGE_LIMIT - used).coerceAtLeast(0) / 4 * 3)
}

internal fun PendingFile.Photo.checkFits(files: List<PendingFile>, replacing: PendingFile? = null) {
    require(data.length <= photoBudget(files, replacing) / 3 * 4) { ui("图片总量过大，请减少附件") }
}

internal fun readAttachment(input: InputStream, mime: String, inlineBytes: Int = 0): ByteArray {
    val limit = fileLimit(mime)
    val bytes = input.readNBytes(limit + 1)
    require(bytes.isNotEmpty()) { ui("文件为空，请重新选择") }
    require(bytes.size <= limit) { ui("单个附件上限为 {0} MiB", limit / FILE_MIB) }
    if (mime in imageMimes) {
        require(inlineBytes + 4 * ((bytes.size + 2) / 3) <= INLINE_IMAGE_LIMIT) { ui("图片总量过大，请减少附件") }
    }
    return bytes
}

internal fun addSelections(
    selected: List<String>,
    offered: List<String>,
    remaining: Int,
): List<String> {
    val combined = (selected + offered).distinct()
    require(combined.size <= remaining) {
        ui("最多可添加 {0} 个附件，还可选 {1} 个", FILE_LIMIT, (remaining - selected.size).coerceAtLeast(0))
    }
    return combined
}

internal sealed class PendingFile(val name: String, val mime: String) {
    // Filenames can repeat. Keep a small, saveable identity for each thumbnail
    // so removing one doesn't restart every image decoder after it.
    val previewKey = uuid()

    class Photo(name: String, mime: String, val data: String, val edit: PhotoEdit? = null) : PendingFile(name, mime)

    // Already on this host. Preserve the full attachment, including image role and review context.
    class Remote(val attachment: Json) :
        PendingFile(
            attachment.str("fileName", attachment.str("title", attachment.str("type", ui("附件")))),
            attachment.str("mimeType"),
        )

    // No URI or file bytes in the JSON sent to the host. Recheck the content at send time,
    // as a provider may revoke a grant or replace the document while a draft is open.
    class Document(name: String, mime: String, val uri: String, private val digest: ByteArray) :
        PendingFile(name, mime) {
        fun verify(bytes: ByteArray) {
            require(digest.contentEquals(attachmentDigest(bytes))) { ui("文件已变化，请移除并重新选择") }
        }
    }
}

internal fun attachmentDigest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

internal data class GalleryItem(
    val uri: String,
    val name: String,
    val mime: String,
    val size: Long,
    val durationMs: Long = 0,
    val edited: PickerEdit? = null,
) {
    val video
        get() = mime.startsWith("video/")

    val visual
        get() = video || mime.startsWith("image/")
}

// A saved index can point to a different image after a refresh or a permission change.
// A picker-only URI has a separate grant and must never fall back to a different recent item.
internal fun galleryPreviewPages(
    source: List<GalleryItem>,
    anchor: String,
    standalone: Boolean,
): List<GalleryItem> {
    if (source.none { it.uri == anchor && it.visual }) return emptyList()
    return source.filter { it.visual && (!standalone || it.uri == anchor) }.distinctBy { it.uri }
}

internal fun galleryPageMatches(
    pages: List<GalleryItem>,
    uri: String,
    current: Int,
    settled: Int,
    scrolling: Boolean,
): Boolean = !scrolling && current == settled && pages.getOrNull(current)?.uri == uri

internal fun Context.hasAttachmentPermission(name: String) =
    checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED

internal fun Context.photoFile(id: String): File {
    require(id.matches(Regex("[a-f0-9-]{36}")))
    return File(cacheDir, "composer-camera/$id.jpg")
}

internal fun Context.photoUri(id: String) =
    FileProvider.getUriForFile(this, "$packageName.capture", photoFile(id))

internal fun Context.pickerUriAllowed(uri: Uri) =
    uri.scheme == ContentResolver.SCHEME_CONTENT &&
        !uri.authority.isNullOrBlank() &&
        uri.authority?.substringAfterLast('@') !in
            setOf("$packageName.capture", "$packageName.share-images") &&
        uri.toString().length <= 4096

internal fun ContentResolver.describeAttachment(value: String): GalleryItem {
    val uri = value.toUri()
    val mime =
        getType(uri)?.lowercase()?.takeIf { it.length < 160 && !it.any(Char::isISOControl) }
            ?: "application/octet-stream"
    var name = "attachment"
    var size = -1L
    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
        if (it.moveToFirst()) {
            it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                .takeIf { i -> i >= 0 }
                ?.let { i ->
                    name = it.getString(i)?.safeAttachmentName() ?: name
                }
            it.getColumnIndex(OpenableColumns.SIZE)
                .takeIf { i -> i >= 0 && !it.isNull(i) }
                ?.let { i ->
                    size = it.getLong(i)
                }
        }
    }
    return GalleryItem(value, name, mime, size)
}

// A null cursor is a provider failure. Only a successful query can report an empty library.
internal fun loadRecentGallery(query: () -> List<GalleryItem>?): Result<List<GalleryItem>> =
    try {
        Result.success(checkNotNull(query()))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Result.failure(failure)
    }

// Small, recent window for fast in-chat selection. The system picker exposes all albums.
internal fun ContentResolver.recentAttachments(): List<GalleryItem>? {
    val volume = MediaStore.VOLUME_EXTERNAL
    val projection = arrayOf("_id", "_display_name", "mime_type", "_size", "duration", "media_type")
    val query =
        Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "media_type IN (?, ?)")
            putStringArray(
                ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf(
                    MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
                    MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
                ),
            )
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, RECENT_SORT_ORDER)
            putInt(ContentResolver.QUERY_ARG_LIMIT, RECENT_LIMIT)
        }
    val cursor = query(MediaStore.Files.getContentUri(volume), projection + "date_added", query, null) ?: return null
    return cursor.use {
        buildList {
            while (size < RECENT_LIMIT && it.moveToNext()) {
                val video = it.getInt(5) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                val uri =
                    if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                add(
                    GalleryItem(
                        Uri.withAppendedPath(uri, it.getLong(0).toString()).toString(),
                        it.getString(1)?.safeAttachmentName() ?: "attachment",
                        it.getString(2).orEmpty(),
                        it.getLong(3),
                        it.getLong(4),
                    )
                )
            }
        }
    }
}

private fun ContentResolver.readDocument(uri: String, mime: String, used: Int = 0) =
    openInputStream(uri.toUri())?.use { readAttachment(it, mime, used) } ?: error(ui("无法打开文件"))

// The system camera may always return a full resolution JPEG. Resample only these captures,
// respecting EXIF orientation. Existing library and SAF files are never silently modified.
private fun ContentResolver.cameraJpeg(uri: String, used: Int): ByteArray {
    val bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(this, uri.toUri())) { decoder, info, _
            ->
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > 2048)
                decoder.setTargetSize(
                    (info.size.width * 2048L / longest).toInt().coerceAtLeast(1),
                    (info.size.height * 2048L / longest).toInt().coerceAtLeast(1),
                )
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    return try {
        val stream = ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 87, stream))
        readAttachment(stream.toByteArray().inputStream(), "image/jpeg", used)
    } finally {
        bitmap.recycle()
    }
}

internal suspend fun Context.stageAttachments(
    existing: List<PendingFile>,
    chosen: List<String>,
    captures: List<String>,
    edits: Map<String, PendingFile.Photo> = emptyMap(),
): List<PendingFile> =
    withContext(Dispatchers.IO) {
        require(existing.size + chosen.size <= FILE_LIMIT) { ui("最多可添加 {0} 个附件", FILE_LIMIT) }
        var used = existing.filterIsInstance<PendingFile.Photo>().sumOf { it.data.length }
        val resolver = contentResolver
        val cameraUris = captures.map { photoUri(it).toString() }
        chosen.map { uri ->
            ensureActive()
            edits[uri]?.let { edited ->
                used += edited.data.length
                require(used <= INLINE_IMAGE_LIMIT) { ui("图片总量过大，请减少附件") }
                return@map edited
            }
            val captured = uri in cameraUris
            require(captured || pickerUriAllowed(uri.toUri())) { ui("请选择有效的本地文件") }
            val meta = resolver.describeAttachment(uri)
            val name = if (captured) "拍摄-${meta.name.take(8)}.jpg" else meta.name
            val mime = if (captured) "image/jpeg" else meta.mime
            try {
                val bytes =
                    if (captured) resolver.cameraJpeg(uri, used)
                    else resolver.readDocument(uri, mime, used)
                if (mime in imageMimes) {
                    val data = bytes.b64()
                    used += data.length
                    PendingFile.Photo(name, mime, data)
                } else PendingFile.Document(name, mime, uri, attachmentDigest(bytes))
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("$name  ${e.message}", e)
            }
        }
    }

internal suspend fun PaseoModel.prepareComposerFiles(
    files: List<PendingFile>,
    resolver: ContentResolver,
    streamImages: Boolean,
    cwd: String = richCwd,
    upload: suspend (String, String, ByteArray) -> Json,
): Pair<JSONArray, JSONArray> {
    val uid = active?.uid
    val cache = rich.cache
    val generation = cache.generation
    return packageAttachments(
        files,
        streamImages,
        { file -> resolver.readDocument(file.uri, file.mime) },
    ) { name, mime, bytes ->
        val receipt = upload(name, mime, bytes)
        // Seed the cache before the timeline can echo this upload, including a new chat's first turn.
        if (uid != null && mime in imageMimes) withContext(Dispatchers.IO) {
            runCatching {
                cache.storeUploadedImage(uid, cwd, receipt, RichData(bytes, mime, name), generation)
            }
        }
        receipt
    }
}

internal suspend fun packageAttachments(
    files: List<PendingFile>,
    streamImages: Boolean,
    read: (PendingFile.Document) -> ByteArray,
    upload: suspend (String, String, ByteArray) -> Json,
): Pair<JSONArray, JSONArray> {
    val images = JSONArray()
    val attachments = JSONArray()
    for (file in files) {
        when (file) {
            is PendingFile.Remote -> attachments.put(file.attachment)
            is PendingFile.Photo ->
                if (!streamImages) images.put(json("data" to file.data, "mimeType" to file.mime))
                else {
                    val data = withContext(Dispatchers.Default) { file.data.bytes64() }
                    attachments.put(upload(file.name, file.mime, data).put("role", "image"))
                }
            is PendingFile.Document -> {
                val data =
                    withContext(Dispatchers.IO) {
                        try {
                            read(file).also(file::verify)
                        } catch (e: Exception) {
                            throw IllegalStateException(ui("{0} 无法读取或已更改，请重新选择", file.name), e)
                        }
                    }
                attachments.put(upload(file.name, file.mime, data))
            }
        }
    }
    return images to attachments
}
