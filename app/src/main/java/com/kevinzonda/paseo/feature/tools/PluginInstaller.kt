package com.kevinzonda.paseo.feature.tools

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.workspace.HostDirectory
import com.kevinzonda.paseo.feature.workspace.HostDirectoryPicker
import com.kevinzonda.paseo.feature.workspace.listHostFolders
import com.kevinzonda.paseo.feature.workspace.suggestHostFolders
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.Request

@Composable
internal fun PluginInstaller(m: PaseoModel, access: PluginAccess, close: () -> Unit, ask: (PluginChange) -> Unit) {
    val client = m.daemon ?: return
    var directory by remember { mutableStateOf(!access.installSource) }
    var browse by remember { mutableStateOf(false) }
    var path by remember { mutableStateOf("") }
    var source by remember { mutableStateOf("") }
    var ref by remember { mutableStateOf("") }
    var id by remember { mutableStateOf("") }
    var inspect by remember { mutableStateOf<String?>(null) }
    if (browse && access.browseFolders) {
        HostDirectoryPicker(
            host = m.active?.name.orEmpty(), initial = HostDirectory.parse(path) ?: HostDirectory.home,
            knownProjects = emptyMap(), canCreate = false, startCreating = false,
            list = client::listHostFolders, suggest = client::suggestHostFolders,
            close = { browse = false }, back = { browse = false },
        ) { folder, _ ->
            path = folder.path
            inspect = null
            browse = false
        }
        return
    }
    Sheet(ui("从来源安装"), close) {
        if (access.installSource) {
            FilterTabs(listOf(ui("来源地址"), ui("主机目录")), if (directory) 1 else 0) {
                directory = it == 1
                inspect = null
                id = ""
            }
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Hint(pluginTrust)
            if (directory) {
                Field(path, ui("主机上的绝对路径")) { path = it; inspect = null }
                if (access.browseFolders) LinkButton({ browse = true }) { Text(ui("浏览主机目录")) }
            } else {
                Field(source, ui("作者/插件、主机目录、Git URL 或 npm 包")) { source = it.trim() }
                Field(ref, ui("Git 分支、标签或提交（可选）")) { ref = it.trim() }
                Hint(ui("请勿在来源中填写密码、令牌或签名参数。"))
            }
            Field(id, ui("自定义插件 ID（可选）")) { id = it.trim() }
            val validId = id.isEmpty() || pluginIdPattern.matches(id)
            if (!validId) Hint(ui("插件 ID 必须以小写字母开头，只含小写字母、数字和短横线。"))
            if (directory) {
                val target = pluginDirectoryPath(path)
                if (path.isNotBlank() && target == null) Hint(ui("请输入绝对路径，不能使用 ~ 或上级目录。"))
                if (inspect == null) {
                    Cta(ui("检查插件清单"), target != null) { inspect = target }
                } else if (target != null && target == inspect) {
                    Request(m, target, load = {
                        it.inspectPluginDirectory(target)
                    }) { manifest ->
                        Hint(ui("清单 ID {0}", manifest.id))
                        Cta(ui("安装到当前主机"), validId) { ask(directoryInstall(target, manifest, id)) }
                    }
                }
            } else {
                val valid = validPluginSource(source) && (ref.isEmpty() || validPluginSource(ref))
                if (source.isNotBlank() && !valid) Hint(ui("请输入有效的单行插件来源"))
                Cta(ui("安装到当前主机"), valid && validId) { ask(sourceInstall(source, id, ref)) }
            }
        }
    }
}

@Composable
internal fun PluginCatalog(m: PaseoModel, close: () -> Unit) {
    Sheet(ui("客户端插件目录"), close) {
        Request(m, load = { it.pluginCatalog() }) { plugins ->
            Hint(ui("仅显示主机提供的版本要求和客户端包摘要，不执行插件代码。"), Modifier.padding(16.dp))
            if (plugins.isEmpty()) Empty(I.Extension, ui("没有客户端插件"))
            plugins.forEach { item ->
                val version = ui("需要 Paseo {0} 和 App {1}", item.str("paseo"), item.str("app"))
                Line(I.Extension, item.id, version)
                if (item.str("hash").isNotBlank()) SelectionContainer {
                    Hint("SHA-256 " + item.str("hash"), Modifier.padding(horizontal = 16.dp))
                }
            }
        }
    }
}

@Composable
internal fun PluginSourcePanel(m: PaseoModel, id: String, access: PluginAccess, ask: (PluginChange) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Line(I.Code, if (expanded) ui("收起来源状态") else ui("查看来源状态")) { expanded = !expanded }
    if (!expanded) return
    Request(m, id, load = {
        it.pluginSourceStatus(id)
    }) { item ->
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectionContainer { Hint(pluginSourceDescription(item)) }
            val kind = item.pluginSourceKind
            if (access.supports("pluginSourceUpdates") && kind in listOf("git", "npm")) {
                var ref by remember { mutableStateOf("") }
                var preview by remember { mutableStateOf<Json?>(null) }
                Field(ref, if (kind == "git") ui("Git 分支、标签或提交（可选）") else ui("npm 版本（可选）")) {
                    ref = it.trim()
                    preview = null
                }
                LinkButton({ preview = pluginPreviewRequest(id, kind, ref) },
                    enabled = ref.isEmpty() || validPluginSource(ref)) { Text(ui("预览更新")) }
                preview?.let { fields ->
                    Request(m, fields, load = {
                        it.previewPluginUpdate(id, fields)
                    }) { result ->
                        val change = pluginUpdate(result)?.takeIf {
                            result.obj("proposal").obj("target").str("kind") == kind
                        }
                        if (change != null) {
                            Hint(pluginDisplay(change.detail))
                            Cta(ui("更新")) { ask(change) }
                        } else Hint(when (result.str("outcome")) {
                            "current" -> ui("已是最新")
                            "installed-newer" -> ui("已安装更高版本")
                            else -> pluginDisplay(result.str("error", ui("无法验证更新方案，请刷新")))
                        })
                    }
                }
            }
        }
    }
}
