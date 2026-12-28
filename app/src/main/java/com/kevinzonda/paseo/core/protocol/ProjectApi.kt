package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui

internal class ProjectAccess(info: Json) {
    private val features = info.obj("features")
    private val read = info.workspaceAllows("workspace.read")
    val manage = read && info.workspaceAllows("workspace.manage")
    val list = read && features.optBoolean("projectList")
    val suggestions = read && features.optBoolean("projectSuggestions")
    val add = manage && features.optBoolean("projectAdd")
    val icon = manage && features.optBoolean("projectCustomIcon")
    val remove = manage && features.optBoolean("projectRemove")
    val inspect = features.optBoolean("workspaceArchiveWarnings")
}

internal fun projectRenameFields(id: String, name: String) =
    json("projectId" to id, "customName" to (name.trim().takeIf { it.isNotEmpty() } ?: Json.NULL))

internal fun projectIconFields(id: String, png: ByteArray?): Json {
    val source = if (png == null) json("type" to "automatic") else {
        require(png.size in 1..512 * 1024) { ui("图标过大或为空") }
        json("type" to "upload", "data" to png.b64())
    }
    return json("projectId" to id, "source" to source)
}

internal fun projectSuggestions(response: Json, projects: List<Json>): List<Json> {
    val known = projects.mapTo(mutableSetOf()) { it.str("projectRootPath") }
    return response.rows("suggestions").filter {
        val path = it.str("rootPath")
        path.isNotBlank() && known.add(path)
    }
}

internal fun Json.requireProjectAccepted(id: String) {
    check(str("projectId") == id && optBoolean("accepted") && problem() == null) {
        problem() ?: ui("主机未确认项目变更")
    }
}

internal suspend fun Daemon.listProjects() =
    rpc("project.list.request").rows("projects")

internal suspend fun Daemon.addProject(cwd: String): Json =
    rpc("project.add.request", json("cwd" to cwd)).getJSONObject("project")

internal suspend fun Daemon.addSuggestedProject(cwd: String): Json {
    val project = addProject(cwd)
    check(project.str("projectId").isNotBlank() && project.str("projectRootPath").isNotBlank()) {
        ui("主机未确认项目变更")
    }
    projects.changed(json("kind" to "upsert", "project" to project))
    return project
}

internal class SuggestedProjects(private val result: Json) {
    val errors = result.rows("providerErrors")
    // Filter against the latest local list even when the saved response is still on screen.
    fun excluding(projects: List<Json>) = projectSuggestions(result, projects)
}

internal suspend fun Daemon.suggestProjects() =
    SuggestedProjects(rpc("project.suggestions.request", json("limit" to 30)))

internal suspend fun Daemon.projectIconData(id: String) =
    rpc("project.icon.get.request", json("projectId" to id)).obj("icon").str("data")

internal sealed interface ProjectEdit {
    data class Rename(val name: String) : ProjectEdit
    class Icon(val png: ByteArray?) : ProjectEdit

    fun allowed(access: ProjectAccess) = access.manage && (this !is Icon || access.icon)
}

internal suspend fun Daemon.editProject(id: String, edit: ProjectEdit) {
    val reply = when (edit) {
        is ProjectEdit.Rename -> rpc("project.rename.request", projectRenameFields(id, edit.name))
        is ProjectEdit.Icon -> rpc("project.icon.set.request", projectIconFields(id, edit.png))
    }
    reply.requireProjectAccepted(id)
    projects.changed(json("kind" to "upsert", "projectId" to id))
}

internal suspend fun Daemon.removeProject(id: String, force: Boolean): Json {
    val fields = json("projectId" to id)
    if (force) fields.put("force", true)
    return rpc("project.remove.request", fields, timeout = 120000)
}

internal class ProjectScriptSnapshot(private val result: Json) {
    val scripts = ProjectScripts.from(result.obj("config"))
    val hasUncommittedSetup = result.optBoolean("hasUncommittedWorktreeSetupChanges")

    // Write against the exact revision and preserve unsupported config sections.
    fun updatedWith(changes: ProjectScripts) = changes.writeRequest(result)
}

internal suspend fun Daemon.readProjectScripts(root: String) =
    ProjectScriptSnapshot(rpc("read_project_config_request", json("repoRoot" to root)))

internal suspend fun Daemon.writeProjectScripts(snapshot: ProjectScriptSnapshot, changes: ProjectScripts) =
    ProjectScriptSnapshot(rpc("write_project_config_request", snapshot.updatedWith(changes)))

internal fun Json.canOpenHostProject() =
    workspaceAllows("workspace.read") && workspaceAllows("workspace.manage")

// Unlike workspace.create.request, open_project_request resolves an existing workspace
// for this directory when possible. Subsequent navigation must use the returned ID.
internal fun Json.openedProjectWorkspace(): Json =
    obj("workspace").also {
        check(it.id.isNotBlank() && it.cwd.isNotBlank()) { ui("主机没有返回工作区目录") }
    }

// From v0.1.88 both daemon RPCs unconditionally reject the request. Editor launches
// moved to the desktop app, which is unavailable to an Android client.
internal fun Json.canUseRemoteEditor(): Boolean {
    if (!workspaceAllows("workspace.read") || !workspaceAllows("workspace.write")) return false
    val version = str("version").removePrefix("v").substringBefore('-').substringBefore('+')
    if (version.isBlank()) return true
    val parts = version.split('.').map { it.toIntOrNull() ?: return false }
    return parts.size == 3 && parts[0] == 0 && (parts[1] == 0 || parts[1] == 1 && parts[2] < 88)
}

internal fun Json.remoteEditors() = rows("editors")
    .filter { it.id.isNotBlank() }
    .distinctBy { it.id }

internal fun hostEditorRequest(cwd: String, selectedPath: String, editorId: String): Json {
    require(editorId.isNotBlank())
    val root = requireNotNull(HostDirectory.parse(cwd))
    // Older hosts only inspect path and editorId. Give them an absolute host path.
    val path = if (selectedPath == ".") root.path else {
        val relative = requireNotNull(workspacePath(selectedPath, cwd))
        relative.split('/').fold(root) { folder, part -> folder.child(part) }.path
    }
    return json("editorId" to editorId, "cwd" to cwd, "path" to path, "mode" to "open")
}

internal suspend fun Daemon.openProject(cwd: String) =
    rpc("open_project_request", json("cwd" to cwd)).openedProjectWorkspace()

internal suspend fun Daemon.listRemoteEditors() =
    rpc("list_available_editors_request").remoteEditors()

internal suspend fun Daemon.openRemoteEditor(cwd: String, path: String, editorId: String) {
    rpc("open_in_editor_request", hostEditorRequest(cwd, path, editorId))
}
