package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal fun Json.canEditMetadata(agent: Boolean) =
    obj("features").optBoolean("entityMetadata") &&
        workspaceAllows(if (agent) "workspace.write" else "workspace.manage")

internal fun Json.canSetBase(work: Json) =
    obj("features").optBoolean("workspaceBaseBranch") && workspaceAllows("workspace.write") &&
        work.str("workspaceKind") == "worktree" && work.str("archivingAt").isBlank()

internal fun metadataPatch(text: String): Json {
    val keys = mutableSetOf<String>()
    JsonReader(text.reader()).use { reader ->
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            require(key.isNotBlank() && keys.add(key))
            reader.skipValue()
        }
        reader.endObject()
        require(reader.peek() == JsonToken.END_DOCUMENT && keys.isNotEmpty())
    }
    // Preserve JSON null so the daemon can remove the corresponding top-level key.
    return Json(text)
}

internal fun validateEntityDetail(reply: Json, id: String, agent: Boolean): Json {
    val item = reply.obj(if (agent) "agent" else "workspace")
    check(id.isNotBlank() && item.id == id && item.str("archivedAt").isBlank()) {
        ui("工作区或会话已变更，请刷新")
    }
    return item
}

private suspend fun Daemon.fetchDetails(id: String, agent: Boolean): Json {
    val reply = if (agent) rpc("fetch_agent_request", json("agentId" to id))
        else rpc("fetch_workspace_request", json("workspaceId" to id))
    return validateEntityDetail(reply, id, agent)
}

@Composable
internal fun EntityDetailsEntry(m: PaseoModel, entity: Json, agent: Boolean) {
    val c = m.daemon ?: return
    if (!m.info.workspaceAllows("workspace.read", hub = true) ||
        (agent && !m.info.obj("features").optBoolean("entityMetadata"))) return
    val title = if (agent) ui("会话元数据") else ui("工作区详情")
    val id = entity.id
    key(c, id, agent) {
        var open by remember { mutableStateOf(false) }
        Line(I.Info, title) { open = true }
        if (open) {
            var revision by remember { mutableIntStateOf(0) }
            var busy by remember { mutableStateOf(false) }
            var problem by remember { mutableStateOf("") }
            Sheet(title, { open = false }, dismissEnabled = !busy) {
                Line(I.Refresh, entity.title, c.host.name) {
                    if (!busy) {
                        problem = ""
                        revision++
                    }
                }
                Request(m, c, id, revision, load = { it.fetchDetails(id, agent) }) { item ->
                    var patch by remember(item) { mutableStateOf("") }
                    var pending by remember(item) { mutableStateOf<Json?>(null) }
                    val metadata = item.obj("metadata")
                    Column(Modifier.padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SelectionContainer { Text(listOf(id, item.cwd, item.str("branch"))
                            .filter { it.isNotBlank() }.joinToString("\n")) }
                        if (!agent) WorkspaceBaseEntry(m, item, busy) { revision++ }
                        if (m.info.obj("features").optBoolean("entityMetadata")) {
                            Section(ui("插件元数据"))
                            SelectionContainer { Text(metadata.toString(2)) }
                            if (m.info.canEditMetadata(agent)) {
                                Hint(ui("输入 JSON 对象。仅替换提供的顶层字段，设为 null 可删除该字段。"))
                                Field(patch, ui("元数据补丁"), multi = true) { patch = it }
                                Cta(ui("更新元数据"), !busy && patch.isNotBlank()) {
                                    try {
                                        pending = json("patch" to metadataPatch(patch))
                                        problem = ""
                                    } catch (_: Exception) {
                                        problem = ui("请输入非空 JSON 对象，字段名不能为空或重复。")
                                    }
                                }
                            }
                        }
                        if (busy) Hint(ui("正在保存…"))
                        if (problem.isNotEmpty()) Text(problem, color = palette.error)
                    }
                    pending?.let { change ->
                        Confirm(ui("确认更新插件元数据？"), item.title + "\n" + change.toString(2), { pending = null }) {
                            if (busy || m.daemon !== c) return@Confirm
                            busy = true
                            problem = ""
                            m.act {
                                try {
                                    val current = c.fetchDetails(id, agent)
                                    if (m.daemon !== c) return@act
                                    check(m.info.canEditMetadata(agent) &&
                                        current.obj("metadata").toString() == metadata.toString()) {
                                        ui("数据或权限已变更，请刷新后重试")
                                    }
                                    val type = if (agent) "agent.metadata.update.request" else "workspace.metadata.update.request"
                                    val target = if (agent) "agentId" else "workspaceId"
                                    val reply = c.rpc(type, change.put(target, id))
                                    check(reply.optBoolean("accepted") && reply.str(target) == id) {
                                        ui("主机未确认更改")
                                    }
                                    if (m.daemon !== c) return@act
                                    revision++
                                    m.refresh(c)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    problem = e.message ?: ui("保存失败")
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun Json.sameBaseCheckout(latest: Json): Boolean =
    optBoolean("isPaseoOwnedWorktree") && latest.optBoolean("isPaseoOwnedWorktree") &&
        sameCheckout(latest) && reviewBaseRef() == latest.reviewBaseRef()

internal fun Json.validBaseChange(before: Json, latest: Json): Boolean =
    canSetBase(latest) && workspaceAllows("workspace.read", hub = true) &&
        latest.id.isNotBlank() && latest.id == before.id && latest.cwd == before.cwd &&
        latest.str("archivedAt").isBlank() && latest.str("branch") == before.str("branch") &&
        latest.str("baseBranch") == before.str("baseBranch")

@Composable
internal fun WorkspaceBaseEntry(
    m: PaseoModel,
    item: Json,
    busy: Boolean,
    checkout: Json? = null,
    refresh: () -> Unit,
) {
    val client = m.daemon ?: return
    val owner = WorkspaceKey(client.host.uid, item.id, item.cwd)
    val base = checkout?.reviewBaseRef() ?: item.str("baseBranch")
    if (!m.info.canSetBase(item) || !m.info.workspaceAllows("workspace.read", hub = true) ||
        item.id.isBlank() || item.str("archivedAt").isNotBlank() ||
        (checkout != null && !checkout.optBoolean("isPaseoOwnedWorktree"))
    ) {
        if (base.isNotBlank()) Hint(ui("基准分支") + "  " + base, Modifier.padding(horizontal = 18.dp))
        return
    }
    val locked = busy || owner in m.explorer.gitWrites
    key(client, owner, base, item.str("baseBranch"), item.str("branch")) {
        var open by remember { mutableStateOf(false) }
        var pending by remember { mutableStateOf<String?>(null) }
        Line(I.AccountTree, ui("基准分支"), base.ifBlank { ui("选择分支") },
            end = {
                if (owner in m.explorer.gitWrites) Spinner(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Icon(I.ExpandMore, null, Modifier.size(18.dp), muted)
            },
            click = if (locked) null else ({ open = true }),
        )
        if (open && !locked) Sheet(ui("设置基准分支"), { open = false }) {
            if (m.info.workspaceAllows("workspace.read") && item.cwd.isNotBlank()) {
                var find by remember { mutableStateOf("") }
                SearchField(find, ui("分支名称")) { find = it }
                Request(m, client, item.cwd, find, load = {
                    delay(220)
                    it.rpc("branch_suggestions_request", json(
                        "cwd" to item.cwd, "query" to find.trim(), "refMode" to "exact", "limit" to 40,
                    ))
                }) { result ->
                    val refs = result.values("branches").filter { it.isNotBlank() && it != base }
                    if (refs.isEmpty()) Hint(ui("没有其他分支"))
                    refs.forEach { ref -> Line(I.AccountTree, ref) { pending = ref } }
                }
            } else {
                var branch by remember { mutableStateOf(base) }
                Field(branch, ui("分支名或远程引用")) { branch = it }
                Cta(ui("设置基准分支"), branch.isNotBlank() && branch.trim() != base) { pending = branch.trim() }
            }
        }
        if (open && !locked) pending?.let { ref ->
            Confirm(
                ui("更改此工作树所有工作区的基准分支？"),
                client.host.name + "  " + item.title + "\n" + base.ifBlank { "—" } + " → " + ref,
                { pending = null },
            ) {
                fun current() = m.daemon === client && (checkout == null ||
                    (m.workspaceId == owner.workspace && m.space?.cwd == owner.cwd && m.page == Page.Git))
                if (!current() || owner in m.explorer.gitWrites) return@Confirm
                open = false
                m.explorer.gitWrites[owner] = true
                m.act {
                    try {
                        if (checkout != null) {
                            val latest = client.rpc("checkout_status_request", json("cwd" to item.cwd))
                            check(checkout.sameBaseCheckout(latest)) {
                                ui("改动已变化，请刷新后重新确认")
                            }
                        }
                        val work = client.fetchDetails(item.id, false)
                        if (!current()) return@act
                        check(m.info.validBaseChange(item, work)) { ui("数据或权限已变更，请刷新后重试") }
                        val result = client.rpc("workspace.base_branch.set.request",
                            json("workspaceId" to item.id, "baseRef" to ref))
                        check(result.optBoolean("accepted") && result.str("workspaceId") == item.id &&
                            result.str("baseRef").isNotBlank()) { ui("主机未确认更改") }
                        if (m.daemon === client) m.refresh(client)
                    } finally {
                        m.explorer.gitWrites.remove(owner)
                        if (current()) refresh()
                    }
                }
            }
        }
    }
}
