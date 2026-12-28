package com.kevinzonda.paseo.feature.workspace

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.ExplorerEntry
import com.kevinzonda.paseo.core.protocol.HostDirectory
import com.kevinzonda.paseo.core.protocol.addProject
import com.kevinzonda.paseo.core.protocol.normalizeEntries
import com.kevinzonda.paseo.core.protocol.validFolderName
import com.kevinzonda.paseo.feature.files.ExplorerSort
import com.kevinzonda.paseo.feature.files.sortedEntries
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
