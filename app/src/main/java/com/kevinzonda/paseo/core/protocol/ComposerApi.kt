package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*

internal suspend fun Daemon.composerCommands(agentId: String): Json =
    rpc("list_commands_request", json("agentId" to agentId))

internal data class ComposerSuggestion(
    val value: String,
    val title: String,
    val detail: String = "",
    val folder: Boolean = false,
)

internal suspend fun Daemon.composerSuggestions(
    agentId: String,
    cwd: String,
    command: Boolean,
    query: String,
): List<ComposerSuggestion> =
    if (command) composerCommands(agentId).rows("commands").map {
        val name = "/" + it.str("name").trimStart('/')
        ComposerSuggestion(name, name, it.str("description"))
    } else suggestWorkspacePaths(cwd, query).map {
        val normalized = it.path.replace('\\', '/').trimEnd('/')
        ComposerSuggestion(
            "@" + it.path,
            normalized.substringAfterLast('/').ifBlank { it.path },
            normalized.substringBeforeLast('/', ""),
            it.directory,
        )
    }
