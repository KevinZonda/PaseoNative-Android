package com.kevinzonda.paseo.feature.workspace

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.workspaceAllows

// Workspace rows are independent of the project list. Only workspace_update can remove them.
// Project and workspace syncSeq values refer to different projections.
internal fun applyProjectUpdate(spaces: List<Json>, payload: Json): List<Json> {
    if (payload.str("kind") != "upsert") return spaces
    val project = payload.obj("project")
    val id = project.str("projectId")
    if (id.isBlank() || project.str("projectDisplayName").isBlank()) return spaces
    return spaces.map { workspace ->
        if (workspace.str("projectId") != id) workspace
        else Json(workspace.toString()).apply {
            for (key in listOf("projectDisplayName", "projectCustomName", "projectCustomIconRevision",
                "projectRootPath", "projectIconRevision", "projectKind", "projectKey")) {
                if (project.has(key)) put(key, project.get(key))
            }
        }
    }
}

// A null status means there is no setup. Older hosts omit the hint, even for blocked worktrees.
internal fun Json.hasWorkspaceSetup(): Boolean =
    if (has("setupStatus")) !isNull("setupStatus")
    else str("workspaceKind") == "worktree" || str("worktreeSlug").isNotBlank()

// The host only starts setup by clearing a block. It cannot rerun a failed script.
internal fun Json.canRunSetup(snapshot: Json?) =
    snapshot?.str("status") == "blocked" && obj("features").optBoolean("workspaceSetupRun") &&
        workspaceAllows("workspace.read") && workspaceAllows("workspace.write")
