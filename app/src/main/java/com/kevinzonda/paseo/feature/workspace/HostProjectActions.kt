package com.kevinzonda.paseo.feature.workspace

import androidx.compose.runtime.*
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.design.Hint
import com.kevinzonda.paseo.design.I
import com.kevinzonda.paseo.design.Line
import com.kevinzonda.paseo.design.Sheet
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.navigation.foregroundSpaces
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.Request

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
            val result = client.openProject(folder.path)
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

@Composable
internal fun RemoteEditorPicker(m: PaseoModel, cwd: String, path: String, close: () -> Unit) {
    val client = remember { m.daemon }
    if (client == null || m.daemon !== client || !m.info.canUseRemoteEditor()) {
        LaunchedEffect(Unit) { close() }
        return
    }
    Sheet(ui("在主机编辑器中打开"), close) {
        Line(I.Computer, client.host.name, if (path == ".") cwd else path)
        Request(m, client, load = { it.listRemoteEditors() }) { editors ->
            if (editors.isEmpty()) Hint(ui("主机上没有可用的编辑器"))
            editors.forEach { editor ->
                Line(I.Edit, editor.str("label", editor.id)) {
                    close()
                    m.act {
                        check(m.daemon === client && m.info.canUseRemoteEditor()) {
                            ui("当前主机或工作区已变更")
                        }
                        client.openRemoteEditor(cwd, path, editor.id)
                    }
                }
            }
        }
    }
}
