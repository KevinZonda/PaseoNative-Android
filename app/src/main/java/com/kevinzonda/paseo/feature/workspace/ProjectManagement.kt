package com.kevinzonda.paseo.feature.workspace

import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.ProjectAccess
import com.kevinzonda.paseo.core.protocol.inspectWorkspaceArchives
import com.kevinzonda.paseo.core.protocol.removeProject
import com.kevinzonda.paseo.core.protocol.requireProjectAccepted
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import org.json.JSONArray

internal fun projectRemovalWarnings(reply: Json, id: String): Map<String, WorkspaceArchiveRisk> {
    val rows = reply.rows("blocked")
    if (rows.isEmpty()) {
        reply.requireProjectAccepted(id)
        return emptyMap()
    }
    check(reply.str("projectId") == id && !reply.optBoolean("accepted")) { ui("主机未确认项目变更") }
    val result = json("results" to JSONArray(rows))
    return rows.associate { row ->
        val workspace = row.getString("workspaceId")
        val risk = workspaceArchiveRisk(result, workspace)
        check(workspace.isNotBlank() && risk.force) { ui("无法识别主机风险提示") }
        workspace to risk
    }
}

internal fun projectWorkspacePaths(spaces: List<Json>, id: String) =
    spaces.filter { it.str("projectId") == id }.associate { it.id to it.cwd }

internal data class ProjectRemoval(
    val workspaces: Map<String, String>,
    val warnings: Map<String, WorkspaceArchiveRisk> = emptyMap(),
) {
    // Scope force to the exact warnings and workspaces that were shown to the user.
    fun recheck(inspection: Json) {
        val current = workspaces.keys.associateWith { workspaceArchiveRisk(inspection, it) }
        check(current.filterValues { it.force } == warnings) { ui("归档风险已变化，请重新检查") }
    }
}

internal suspend fun PaseoModel.removeProject(
    client: Daemon,
    project: Json,
    removal: ProjectRemoval,
): ProjectRemoval? {
    val id = project.getString("projectId")
    val forced = removal.warnings.isNotEmpty()
    if (forced) {
        check(ProjectAccess(info).inspect) { ui("归档风险已变化，请重新检查") }
        removal.recheck(client.inspectWorkspaceArchives(removal.workspaces.keys))
    }
    check(daemon === client && ProjectAccess(info).remove && !rich.refused &&
        !sending && !uploading && !tabs.submitting && removal.workspaces == projectWorkspacePaths(spaces, id)
    ) { ui("工作区状态已变化，请重新检查") }
    val original = agents.filter { it.str("workspaceId") in removal.workspaces }
    val reply = client.removeProject(id, forced)
    // A failed removal may still archive a subset of workspaces. Never assume all were deleted.
    client.projects.changed(json("kind" to "remove", "projectId" to id))
    val removed = reply.values("removedWorkspaceIds").toSet()
    if (reply.str("projectId") == id && (reply.optBoolean("accepted") || removed.isNotEmpty())) {
        refresh(client)
        if (daemon === client) {
            val live = agents.mapTo(hashSetOf()) { it.id }
            original.filter { it.str("workspaceId") in removed && it.id !in live }
                .forEach { discardFiles("agent/" + it.id) }
        }
    }
    val warnings = projectRemovalWarnings(reply, id)
    if (warnings.isEmpty()) return null
    val current = projectWorkspacePaths(spaces, id)
    check(!forced && ProjectAccess(info).inspect && current.keys.containsAll(warnings.keys)) {
        reply.problem() ?: ui("归档风险已变化，请重新检查")
    }
    return ProjectRemoval(current, warnings)
}
