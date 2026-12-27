package com.kevinzonda.paseo

import android.graphics.BitmapFactory

internal const val RICH_IMAGE_LIMIT = 12 * 1024 * 1024

internal data class RichImageFile(
    val bytes: ByteArray,
    val mime: String,
    val name: String,
    val width: Int,
    val height: Int,
)

private val imageExtensions =
    mapOf(
        "image/jpeg" to "jpg",
        "image/png" to "png",
        "image/gif" to "gif",
        "image/webp" to "webp",
        "image/avif" to "avif",
        "image/heic" to "heic",
        "image/heif" to "heif",
        "image/bmp" to "bmp",
        "image/svg+xml" to "svg",
    )

// Neither assistant alt text nor user-supplied HTTP filenames determine the exported type.
internal fun richImageName(name: String, mime: String): String {
    val stem =
        name
            .substringBefore('?')
            .substringBefore('#')
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .substringBeforeLast('.')
            .replace(Regex("""[^\p{L}\p{N} _-]"""), "_")
            .trim(' ', '_')
            .take(64)
            .ifEmpty { "paseo" }
    return stem + "." + requireNotNull(imageExtensions[mime])
}

internal fun richImageDimensionsAllowed(width: Int, height: Int): Boolean =
    width in 1..16384 && height in 1..16384 && width.toLong() * height <= 32_000_000

private val svgComment = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
private val svgRoot =
    Regex(
        """^\s*(?:<\?xml\s+[^?]*\?>\s*)?<svg(?:\s|/?>)""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
private val unsafeSvg =
    Regex(
        """<!DOCTYPE|<!ENTITY|<\?xml-stylesheet|<\s*(?:\w+:)?(?:script|foreignObject|image)\b|\bon\w+\s*=|\bhref\s*=\s*["'](?!#)|url\((?!\s*['"]?#)|@import""",
        RegexOption.IGNORE_CASE,
    )

internal fun isRichStaticSvg(bytes: ByteArray): Boolean {
    if (bytes.size > 1024 * 1024) return false
    val source = bytes.decodeToString().removePrefix("\uFEFF")
    val header = svgComment.replace(source.take(1024), "")
    return svgRoot.containsMatchIn(header) && !unsafeSvg.containsMatchIn(source)
}

internal fun inspectRichImage(resource: RichData): RichImageFile {
    val bytes = resource.bytes
    require(bytes.isNotEmpty() && bytes.size <= RICH_IMAGE_LIMIT) { ui("图片为空或超过 12 MB") }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val mime =
        if (bounds.outMimeType != null) {
            require(richImageDimensionsAllowed(bounds.outWidth, bounds.outHeight)) { ui("图片尺寸过大") }
            bounds.outMimeType
        } else {
            require(isRichStaticSvg(bytes)) { ui("图片格式不支持或文件损坏") }
            "image/svg+xml"
        }
    require(mime in imageExtensions) { ui("不支持的图片格式") }
    val name = resource.name.takeUnless { it.startsWith("data:", true) } ?: "paseo"
    return RichImageFile(bytes, mime, richImageName(name, mime), bounds.outWidth, bounds.outHeight)
}
