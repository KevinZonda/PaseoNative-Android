package com.kevinzonda.paseo.feature.workspace

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.addProject
import com.kevinzonda.paseo.feature.files.ExplorerEntry
import com.kevinzonda.paseo.feature.files.ExplorerSort
import com.kevinzonda.paseo.feature.files.normalizeEntries
import com.kevinzonda.paseo.feature.files.sortedEntries
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

internal data class HostFolderListing(val entries: List<ExplorerEntry>, val git: Boolean) {
    fun visible(filter: String, hidden: Boolean, recent: Boolean) = sortedEntries(
        entries.filter { it.name.contains(filter.trim(), ignoreCase = true) },
        if (recent) ExplorerSort.Modified else ExplorerSort.Name, recent, hidden,
    )
}

internal fun Json.hostFolders(cwd: String): HostFolderListing {
    val directory = optJSONObject("directory")
    check(directory?.optJSONArray("entries") != null) { ui("当前主机不支持读取目录") }
    val rows = normalizeEntries(directory.rows("entries"), cwd, ".")
    return HostFolderListing(
        rows.filter { it.directory && it.name == it.name.trim() },
        rows.any { it.name == ".git" },
    )
}

internal suspend fun Daemon.listHostFolders(folder: HostDirectory): HostFolderListing {
    val result = rpc("file_explorer_request", json("cwd" to folder.path, "path" to ".", "mode" to "list"))
    return withContext(Dispatchers.Default) { result.hostFolders(folder.path) }
}

internal suspend fun Daemon.suggestHostFolders(query: String) =
    rpc("directory_suggestions_request", json(
        "query" to query, "includeDirectories" to true, "includeFiles" to false, "limit" to 15,
    )).values("directories").mapNotNull(HostDirectory::parse).distinct()

internal suspend fun Daemon.selectHostProject(folder: HostDirectory, name: String?): Json {
    if (name == null) return addProject(folder.path).projectTarget()
    require(validFolderName(name)) { ui("请输入有效的文件夹名称") }
    return rpc("project.create_directory.request", json("parentPath" to folder.path, "name" to name))
        .getJSONObject("project").projectTarget()
}
