package com.kevinzonda.paseo

import androidx.compose.runtime.*

internal fun Json.canOpenHostProject() =
    workspaceAllows("workspace.read") && workspaceAllows("workspace.manage")

// Unlike workspace.create.request, open_project_request resolves an existing workspace
// for this directory when possible. Subsequent navigation must use the returned ID.
internal fun Json.openedProjectWorkspace(): Json =
    obj("workspace").also {
        check(it.id.isNotBlank() && it.cwd.isNotBlank()) { ui("主机没有返回工作区目录") }
    }

@Composable
internal fun OpenHostProject(m: PaseoModel, close: () -> Unit, opened: (Json) -> Unit) {
    val client = remember { m.daemon }
    if (client == null || m.daemon !== client || !m.info.canOpenHostProject()) {
        LaunchedEffect(Unit) { close() }
        return
    }
    key(client) {
        val preference = "project-folder/" + client.host.uid
        val initial = remember {
            val saved = runCatching { m.storage.load(preference) }.getOrDefault("")
            HostDirectory.parse(saved) ?: HostDirectory.home
        }
        val known = m.spaces.foregroundSpaces().mapNotNull { w ->
            HostDirectory.parse(w.str("projectRootPath", w.cwd))?.let { it to (w.str("projectKind") == "git") }
        }.toMap()
        HostDirectoryPicker(
            client.host.name, initial, known, canCreate = false, startCreating = false,
            list = client::listHostFolders, suggest = client::suggestHostFolders,
            close = close, back = close,
        ) { folder, _ ->
            fun current() = m.daemon === client && m.info.canOpenHostProject()
            check(current()) { ui("当前主机或工作区已变更") }
            val result = client.rpc("open_project_request", json("cwd" to folder.path)).openedProjectWorkspace()
            if (current() && m.spaces.none { it.id == result.id }) m.refresh(client)
            check(current()) { ui("当前主机或工作区已变更") }
            val workspace = checkNotNull(m.spaces.find { it.id == result.id }) {
                ui("工作区或会话已变更，请刷新")
            }
            runCatching { m.storage.save(preference, result.cwd) }
            opened(workspace)
        }
    }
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

@Composable
internal fun RemoteEditorPicker(m: PaseoModel, cwd: String, path: String, close: () -> Unit) {
    val client = remember { m.daemon }
    if (client == null || m.daemon !== client || !m.info.canUseRemoteEditor()) {
        LaunchedEffect(Unit) { close() }
        return
    }
    Sheet(ui("在主机编辑器中打开"), close) {
        Line(I.Computer, client.host.name, if (path == ".") cwd else path)
        Request(m, client, load = { it.rpc("list_available_editors_request") }) { result ->
            val editors = result.remoteEditors()
            if (editors.isEmpty()) Hint(ui("主机上没有可用的编辑器"))
            editors.forEach { editor ->
                Line(I.Edit, editor.str("label", editor.id)) {
                    close()
                    m.act {
                        check(m.daemon === client && m.info.canUseRemoteEditor()) {
                            ui("当前主机或工作区已变更")
                        }
                        client.rpc("open_in_editor_request", hostEditorRequest(cwd, path, editor.id))
                    }
                }
            }
        }
    }
}
