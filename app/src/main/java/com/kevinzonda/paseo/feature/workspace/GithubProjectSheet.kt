package com.kevinzonda.paseo.feature.workspace

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.HostDirectory
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.host.HostWrite
import com.kevinzonda.paseo.navigation.foregroundSpaces
import com.kevinzonda.paseo.ui.Request
import kotlinx.coroutines.delay

@Composable
internal fun GithubProjectSheet(
    m: PaseoModel,
    client: Daemon,
    tabId: String,
    back: () -> Unit,
    close: () -> Unit,
    use: (Json) -> Unit,
) {
    val owner = m.activeSession ?: return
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
    // Only the initiating sheet can automatically use the result. Reopening requires a new tap.
    var initiated by remember { mutableStateOf<HostWrite<Json>?>(null) }
    val clone = owner.projectClone
    val project = clone?.value
    fun current() = owner === m.activeSession && owner.daemon === client && owner.info.canCloneGithubProject() &&
        m.tabs.draft?.id == tabId && m.page == Page.NewChat && !m.tabs.submitting
    fun select(project: Json) {
        if (!current() || clone !== owner.projectClone) return
        owner.projectClone = null
        use(project)
    }
    val source = selection
    val busy = clone?.pending == true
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
        if (busy || source == null) back() else selection = null
    }
    PaseoSheet(close, ui("克隆仓库"), scrollable = true, back = sheetAction(I.ArrowBack, ui("返回"), previous)) {
        if (clone != null) {
            Line(I.CloudDownload, clone.target, clone.status, unlimitedSubtitle = true)
            if (busy) {
                BusyLine(Modifier.fillMaxWidth())
                Hint(ui("关闭面板后仍会继续克隆。完成后可在此选择项目。"), inset)
                return@PaseoSheet
            }
            if (project != null) {
                LaunchedEffect(project) {
                    if (clone === initiated) select(project)
                }
                Cta(ui("使用此仓库"), modifier = inset) { select(project) }
                LinkButton(onClick = { if (owner.projectClone === clone) owner.projectClone = null }) {
                    Text(ui("克隆仓库"))
                }
                return@PaseoSheet
            }
        }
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
                    it.searchGithubProjects(term)
                }) { repositories ->
                    if (repositories.isEmpty() && manual == null) Hint(ui("没有找到仓库，可直接输入 owner/repo 或仓库地址"), inset)
                    repositories.forEach { repo ->
                        Line(I.ForkRight, repo.name, repo.description) { selection = repo.source }
                    }
                }
            } else if (manual == null) Hint(ui("可输入 owner/repo 或不含密码的 HTTPS、SSH 仓库地址。"), inset)
        } else {
            Line(I.CloudDownload, source.repo, client.host.name)
            if (source.protocol != null) {
                SelectRow(ui("克隆协议"), listOf("HTTPS", "SSH"), if (source.protocol == "ssh") 1 else 0) {
                    selection = source.copy(protocol = if (it == 0) "https" else "ssh")
                }
            }
            Line(I.FolderOpen, ui("父目录"), parent.path) { browse = true }
            Hint(ui("将克隆到 {0}", parent.child(source.folder).path), inset)
            Cta(ui("克隆并使用"), modifier = inset) {
                if (!current() || owner.projectClone?.pending == true) return@Cta
                val destination = parent
                val operation = HostWrite<Json>(destination.child(source.folder).path)
                initiated = operation
                owner.projectClone = operation
                m.hostAction(owner) { socket ->
                    operation.submit(
                        ui("克隆结果未确认，请先检查目标目录。"), ui("克隆失败"),
                        disconnected = { owner.daemon !== socket || socket.closed.isCompleted },
                    ) {
                        socket.cloneGithubProject(source, destination).also {
                            runCatching { m.storage.save(preference, destination.path) }
                        }
                    }
                }
            }
        }
    }
}
