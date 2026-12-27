package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
internal fun GithubProjectSheet(
    m: PaseoModel,
    client: Daemon,
    registering: MutableState<Boolean>,
    back: () -> Unit,
    close: () -> Unit,
    clone: suspend (CloneSource, HostDirectory) -> Unit,
) {
    val preference = "clone-parent/" + client.host.uid
    var parent by remember {
        val saved = runCatching { m.storage.load(preference) }.getOrDefault("")
        mutableStateOf(HostDirectory.parse(saved) ?: m.spaces.foregroundSpaces().firstNotNullOfOrNull {
            HostDirectory.parse(it.str("projectRootPath"))?.parent
        } ?: HostDirectory.home)
    }
    var query by remember { mutableStateOf("") }
    var selection by remember { mutableStateOf<CloneSource?>(null) }
    var browse by remember { mutableStateOf(false) }
    var problem by remember(selection, parent) { mutableStateOf("") }
    val source = selection
    val busy by registering
    val inset = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    if (browse) {
        HostDirectoryPicker(
            client.host.name, parent, emptyMap(), canCreate = false, startCreating = false,
            list = client::listHostFolders, suggest = client::suggestHostFolders,
            close = { browse = false }, back = { browse = false },
        ) { folder, _ ->
            parent = folder
            browse = false
        }
        return
    }
    val previous = {
        if (!busy) {
            if (source == null) back() else selection = null
        }
    }
    PaseoSheet(close, ui("克隆仓库"), scrollable = true, back = sheetAction(I.ArrowBack, ui("返回"), previous)) {
        if (source == null) {
            val search = m.info.canSearchGithubProjects()
            SearchField(query, if (search) ui("搜索 GitHub 或粘贴仓库地址") else ui("输入 owner/repo 或仓库地址")) {
                query = it
            }
            val manual = cloneSource(query)
            if (manual != null) Line(I.CloudDownload, manual.repo, ui("使用此仓库")) { selection = manual }
            val term = githubSearchQuery(query)
            if (term != null && search) {
                Request(m, client, term, load = {
                    delay(320)
                    it.rpc("workspace.github.search_repositories.request", json("query" to term, "limit" to 30))
                }) { result ->
                    val repositories = result.rows("repositories")
                    if (repositories.isEmpty() && manual == null) Hint(ui("没有找到仓库，可直接输入 owner/repo 或仓库地址"), inset)
                    repositories.forEach { repo ->
                        val remote = cloneSource(repo.str("cloneUrl")) ?: return@forEach
                        val description = listOf(repo.str("visibility"), repo.str("description"))
                            .filter(String::isNotBlank).joinToString(" · ")
                        Line(I.ForkRight, repo.str("nameWithOwner"), description) { selection = remote }
                    }
                }
            } else if (manual == null) Hint(ui("可输入 owner/repo 或不含密码的 HTTPS、SSH 仓库地址。"), inset)
        } else {
            Line(I.CloudDownload, source.repo, client.host.name)
            if (source.protocol != null && !busy) {
                SelectRow(ui("克隆协议"), listOf("HTTPS", "SSH"), if (source.protocol == "ssh") 1 else 0) {
                    selection = source.copy(protocol = if (it == 0) "https" else "ssh")
                }
            }
            Line(I.FolderOpen, ui("父目录"), parent.path, click = if (busy) null else ({ browse = true }))
            Hint(ui("将克隆到 {0}", parent.child(source.folder).path), inset)
            if (busy) BusyLine(Modifier.fillMaxWidth())
            else {
                if (problem.isNotBlank()) Hint(problem, inset)
                Cta(ui("克隆并使用"), modifier = inset) {
                    if (!registering.value) {
                        registering.value = true
                        problem = ""
                        val destination = parent
                        m.act {
                            try {
                                clone(source, destination)
                                runCatching { m.storage.save(preference, destination.path) }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                problem = e.message.orEmpty().ifBlank { ui("克隆失败") }
                            } finally {
                                registering.value = false
                            }
                        }
                    }
                }
            }
        }
    }
}
