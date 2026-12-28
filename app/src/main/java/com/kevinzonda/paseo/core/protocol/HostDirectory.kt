package com.kevinzonda.paseo.core.protocol

// java.io.File on Android cannot interpret drive letters or UNC share roots.
@ConsistentCopyVisibility
internal data class HostDirectory private constructor(val root: String, val parts: List<String>) {
    private val separator = if (root.endsWith('\\')) "\\" else "/"
    val path: String get() = root + parts.joinToString(separator)
    val name: String get() = parts.lastOrNull() ?: root
    val parent: HostDirectory? get() = if (parts.isEmpty()) null else copy(parts = parts.dropLast(1))
    fun child(name: String) = copy(parts = parts + name)
    fun ancestors() = generateSequence(this) { it.parent }.toList().asReversed()

    companion object {
        val home = HostDirectory("~/", emptyList())
        private val drive = Regex("^[A-Za-z]:/")
        fun parse(raw: String): HostDirectory? {
            val value = raw.trim().replace('\\', '/')
            val base = when {
                value == "~" || value.startsWith("~/") -> "~/"
                drive.containsMatchIn(value) -> value.take(3).replace('/', '\\')
                value.startsWith("//") -> {
                    val share = value.drop(2).split('/', limit = 3)
                    if (share.size < 2 || share.take(2).any { !validFolderName(it) || it == "?" }) return null
                    "\\\\${share[0]}\\${share[1]}\\"
                }
                value.startsWith('/') -> "/"
                else -> return null
            }
            val parts = value.drop(base.length).split('/').filter { it.isNotEmpty() && it != "." }
            if (parts.any { it == ".." || '\u0000' in it }) return null
            return HostDirectory(base, parts)
        }
    }
}

internal fun validFolderName(name: String) =
    name.isNotBlank() && name == name.trim() && name != "." && name != ".." &&
        name.none { it == '/' || it == '\\' || it == '\u0000' } &&
        !(name.getOrNull(1) == ':' && (name.first() in 'A'..'Z' || name.first() in 'a'..'z'))
