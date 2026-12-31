package com.kevinzonda.paseo.feature.media

import java.net.URLDecoder
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class RichKind {
    FILE,
    IMAGE,
    VIDEO,
    AUDIO,
    PDF,
    WEB,
    BLOCKED,
}

internal data class RichTarget(
    val raw: String,
    val path: String,
    val kind: RichKind,
    val lineStart: Int? = null,
    val lineEnd: Int? = null,
    val external: Boolean = false,
    val outside: Boolean = false,
    val htmlAttachment: Boolean = false,
)

internal data class RichData(val bytes: ByteArray, val mime: String, val name: String) {
    // Validate a new chat image before caching. Rendering can reuse the same bounds check.
    val image by lazy { inspectRichImage(this) }
}

private val extensions =
    mapOf(
            RichKind.IMAGE to "jpg jpeg png apng webp gif bmp avif heif heic ico svg",
            RichKind.VIDEO to "mp4 m4v mov mkv webm avi 3gp ogv",
            RichKind.AUDIO to "mp3 m4a aac wav flac ogg oga opus amr aiff",
            RichKind.PDF to "pdf",
            RichKind.FILE to
                "astro bash c cc cjs cpp cs css csv cts cxx env fish go gql gradle graphql h hpp htm html ini java js json jsonc jsx kt kts less lock lua markdown md mdx mjs mts php proto py rb rs sass scss sh sql svelte swift toml ts tsx txt vue xml yaml yml zsh gitignore log properties cfg conf dart ktm bat ps1 tsx ipynb diff patch tsv tex",
        )
        .flatMap { (kind, list) -> list.split(" ").map { it to kind } }
        .toMap()

// Known package, archive and binary formats have no in-app renderer. Unknown
// extensions can still be UTF-8 source files or receive a MIME type from the host.
private val downloadExtensions = setOf(
    "apk", "apks", "aab", "xapk", "ipa", "exe", "msi", "msix", "dmg", "pkg", "deb", "rpm",
    "zip", "rar", "7z", "tar", "tgz", "gz", "bz2", "xz", "zst", "jar", "aar", "war", "iso",
    "bin", "dll", "so", "dylib", "class", "dex", "wasm", "ttf", "otf", "woff", "woff2",
    "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "epub", "psd",
)

internal enum class LinkAction { Preview, ConfirmPreview, Download, OpenBrowser }

internal fun RichTarget.linkAction(): LinkAction = when {
    external -> LinkAction.OpenBrowser
    kind == RichKind.FILE && path.substringAfterLast('.', "").lowercase() in downloadExtensions ->
        LinkAction.Download
    outside -> LinkAction.ConfirmPreview
    else -> LinkAction.Preview
}

private val drive = Regex("^[A-Za-z]:/")
private val forbiddenScheme =
    Regex(
        "^(?:intent|about|javascript|blob|vbscript|tel|sms|mailto|ftp|content|data|android.resource):",
        RegexOption.IGNORE_CASE,
    )
private val forbidden = Regex("""[\p{Cc}\u202a-\u202e\u2066-\u2069]""")
private val imageData =
    Regex("^data:image/(png|jpe?g|webp|gif|bmp|avif|heic|heif);base64,", RegexOption.IGNORE_CASE)
private val markers =
    listOf(
        Regex("""#L(\d+)(?:C\d+)?(?:-L?(\d+)(?:C\d+)?)?$""", RegexOption.IGNORE_CASE),
        Regex(""":(\d+)(?::\d+)?(?:-(\d+)(?::\d+)?)?$"""),
        Regex("""\((\d+)(?:,\d+)?(?:-(\d+)(?:,\d+)?)?\)$"""),
        Regex(""" lines? (\d+)(?:-(\d+))?$""", RegexOption.IGNORE_CASE),
    )
private val reservedDevice =
    Regex("""^(?:con|prn|aux|nul|com[1-9¹²³]|lpt[1-9¹²³])(?:\..*)?$""", RegexOption.IGNORE_CASE)

private fun normalized(value: String, windows: Boolean): String? {
    if (value.startsWith("//") || forbidden.containsMatchIn(value)) return null
    val prefix =
        when {
            drive.containsMatchIn(value) -> value.take(3)
            value.startsWith('/') -> "/"
            else -> ""
        }
    val pieces = mutableListOf<String>()
    for (part in value.drop(prefix.length).split('/')) {
        when (part) {
            "",
            "." -> continue
            ".." -> if (pieces.isEmpty()) return null else pieces.removeAt(pieces.lastIndex)
            else -> {
                if (part.any { it in ":?*<>|\"" }) return null
                if (
                    windows &&
                        (part.endsWith('.') || part.endsWith(' ') || reservedDevice.matches(part))
                )
                    return null
                pieces.add(part)
            }
        }
    }
    return prefix + pieces.joinToString("/")
}

/**
 * All filesystem destinations belong to the daemon, including file: and sandbox: links. Inside a
 * workspace, return a normalized relative path. Outside, retain the absolute address for an
 * explicit per-file confirmation. Never reinterpret a traversal as an absolute link.
 */
internal fun resolveRichTarget(raw: String, cwd: String, explicit: Boolean = true): RichTarget {
    val blocked = RichTarget(raw, "", RichKind.BLOCKED)
    if (raw.length > 24 * 1024 * 1024) return blocked
    if (imageData.containsMatchIn(raw)) return RichTarget(raw, raw, RichKind.IMAGE)
    if (raw.length !in 1..8192 || forbidden.containsMatchIn(raw)) return blocked
    var path =
        raw.trim()
            .removeSurrounding("<", ">")
            .removeSurrounding("\"")
            .removeSurrounding("'")
            .removeSurrounding("\u0060")
    if (path.startsWith("www.", true)) path = "https://" + path
    if (path.startsWith("http://", true) || path.startsWith("https://", true)) {
        if (
            '\\' in path ||
                path
                    .substringAfter("://")
                    .substringBefore('/')
                    .substringBefore('?')
                    .substringBefore('#')
                    .let { it.isEmpty() || '@' in it }
        )
            return blocked
        val url = path.toHttpUrlOrNull() ?: return blocked
        val kind = extensions[url.pathSegments.last().substringAfterLast('.', "").lowercase()]
        return RichTarget(
            raw,
            url.toString(),
            kind?.takeUnless { it == RichKind.FILE } ?: RichKind.WEB,
            external = true,
        )
    }
    if (forbiddenScheme.containsMatchIn(path)) return blocked
    val file = path.startsWith("file:", true)
    val sandbox = path.startsWith("sandbox:", true)
    if (file || sandbox) {
        path = path.substringAfter(':')
        if (file && path.startsWith("///")) path = path.drop(2)
        if (file && path.startsWith("//localhost/", true)) path = path.drop(11)
        if (!path.startsWith('/') || path.startsWith("//")) return blocked
    }
    val marker = markers.firstNotNullOfOrNull { it.find(path) }
    var line: Int? = null
    var end: Int? = null
    if (marker != null) {
        line = marker.groupValues[1].toIntOrNull() ?: return blocked
        if (marker.groupValues[2].isNotEmpty())
            end = marker.groupValues[2].toIntOrNull() ?: return blocked
        if (line < 1 || end != null && end < line) return blocked
        path = path.take(marker.range.first)
    } else if ('#' in path) {
        path = path.substringBefore('#')
    }
    if ((explicit || file || sandbox) && '%' in path) {
        path =
            try {
                URLDecoder.decode(path.replace("+", "%2B"), "UTF-8")
            } catch (_: IllegalArgumentException) {
                return blocked
            }
        if ('\uFFFD' in path) return blocked
    }
    path = path.replace('\\', '/')
    if ((file || sandbox) && drive.containsMatchIn(path.drop(1))) path = path.drop(1)
    val root = cwd.replace('\\', '/')
    val windows = drive.containsMatchIn(root)
    val absolute = drive.containsMatchIn(path) || path.startsWith('/')
    if ((file || sandbox) && !absolute || path.startsWith("~/")) return blocked
    val clean = normalized(path, windows || drive.containsMatchIn(path)) ?: return blocked
    val base = normalized(root, windows)?.trimEnd('/') ?: return blocked
    if (clean.isEmpty() || clean.endsWith('/') || clean.equals(base, windows)) return blocked
    val outside = absolute && (root.isBlank() || !clean.startsWith(base + "/", windows))
    val relative = if (absolute && !outside) clean.drop(base.length + 1) else clean
    val name = relative.substringAfterLast('/').lowercase()
    val kind = extensions[name.substringAfterLast('.', "")]
    if (
        !explicit &&
            !absolute &&
            kind == null &&
            name !in setOf("makefile", "dockerfile", "license", "readme", "gradlew") &&
            !(line != null && '/' in relative)
    )
        return blocked
    return RichTarget(raw, relative, kind ?: RichKind.FILE, line, end, outside = outside)
}
