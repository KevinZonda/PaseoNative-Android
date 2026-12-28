package com.kevinzonda.paseo.feature.workspace

import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.HostDirectory
import com.kevinzonda.paseo.core.protocol.validFolderName
import com.kevinzonda.paseo.ui
import java.net.URI

internal fun Json.canCloneGithubProject() = workspaceAccess("manage") && workspaceAccess("read") &&
    obj("features").optBoolean("workspaceMultiplicity") && obj("features").optBoolean("projectGithubClone")

internal fun Json.canSearchGithubProjects() =
    workspaceAccess("read") && obj("features").optBoolean("workspaceGithubRepositorySearch")

// Never pass a pasted remote (including a credential-bearing URL) to GitHub search.
internal fun githubSearchQuery(input: String): String? =
    input.trim().takeUnless { it.any { ch -> ch in ":@?#%" || ch.isISOControl() } }

internal data class CloneSource(val repo: String, val folder: String, val protocol: String? = null) {
    fun request(parent: HostDirectory) = json(
        "repo" to repo,
        "cloneProtocol" to protocol,
        "targetDirectory" to parent.path,
    )
}

private val githubSegment = Regex("[A-Za-z0-9._-]+")
private val scpRemote = Regex("""[A-Za-z0-9._-]+@[A-Za-z0-9._-]+:(.+)""")

// project.github.clone accepts owner/name with a chosen transport, or a full
// Git remote with its own transport. The host appends the checkout name itself.
internal fun cloneSource(input: String): CloneSource? {
    val repo = input.trim()
    if (repo.length < 3 || repo.startsWith('-') || repo.any { it.isWhitespace() || it.isISOControl() }) return null
    val shorthand = repo.split('/')
    if (shorthand.size == 2 && shorthand.all { it.matches(githubSegment) && validFolderName(it) }) {
        val name = shorthand.last().removeSuffix(".git")
        if (!validFolderName(name)) return null
        return CloneSource(repo, name, "https")
    }
    val path = if ("://" in repo) {
        val uri = runCatching { URI(repo) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme !in listOf("https", "http", "ssh") || uri.host.isNullOrBlank() ||
            uri.query != null || uri.fragment != null || uri.port > 65535) return null
        val user = uri.userInfo
        if (user != null && (scheme != "ssh" || !user.matches(githubSegment))) return null
        uri.path ?: return null
    } else scpRemote.matchEntire(repo)?.groupValues?.get(1) ?: return null
    val name = path.trimEnd('/').substringAfterLast('/').removeSuffix(".git")
    if (!validFolderName(name) || name.any { it.isISOControl() }) return null
    return CloneSource(repo, name)
}

internal fun Json.clonedProject(): Json {
    val project = optJSONObject("project")
    check(str("checkoutPath").isNotBlank() && project != null &&
        project.str("projectId").isNotBlank() && project.str("projectRootPath").isNotBlank()
    ) { ui("主机没有返回克隆后的项目") }
    return project.projectTarget()
}

internal suspend fun Daemon.cloneGithubProject(source: CloneSource, parent: HostDirectory): Json =
    rpc("project.github.clone.request", source.request(parent), 300000).clonedProject()

internal data class GithubRepository(val source: CloneSource, val name: String, val description: String)

internal fun Json.githubRepositories() = rows("repositories").mapNotNull { row ->
    val source = cloneSource(row.str("cloneUrl")) ?: return@mapNotNull null
    val description = listOf(row.str("visibility"), row.str("description"))
        .filter(String::isNotBlank).joinToString("  ")
    GithubRepository(source, row.str("nameWithOwner"), description)
}

internal suspend fun Daemon.searchGithubProjects(term: String): List<GithubRepository> {
    val query = requireNotNull(githubSearchQuery(term))
    return rpc("workspace.github.search_repositories.request", json("query" to query, "limit" to 30))
        .githubRepositories()
}
