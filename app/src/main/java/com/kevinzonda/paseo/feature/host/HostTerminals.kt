package com.kevinzonda.paseo.feature.host

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.itos.coui.menu.CouiMenuItem
import com.itos.coui.menu.Menu
import com.itos.coui.menu.couiMenuAnchor
import com.itos.coui.menu.rememberCouiMenuAnchor
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.createTerminal
import com.kevinzonda.paseo.core.protocol.hostAllows
import com.kevinzonda.paseo.core.protocol.readHostSettings
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.Request
import org.json.JSONArray

private const val PROMPT = "{{{prompt}}}"

// Match protocol/terminal-profiles.ts. An explicitly empty list disables all defaults.
internal fun hostProfiles(config: Json): List<Json> {
    if (config.has("terminalProfiles")) return config.rows("terminalProfiles")
    return mapOf("claude" to "Claude Code", "codex" to "Codex", "opencode" to "OpenCode", "pi" to "Pi")
        .map { (id, name) ->
            val arg = if (id == "opencode") "--prompt=$PROMPT" else PROMPT
            json("id" to id, "name" to name, "command" to id, "args" to JSONArray(listOf(arg)), "icon" to id)
        }
}

internal fun resolvedProfile(profile: Json, prompt: String): Json {
    val args = profile.values("args").mapNotNull { arg ->
        val only = arg == PROMPT || (arg.indexOf('=') > 0 && arg.substringAfter('=') == PROMPT)
        if (prompt.isEmpty() && only) null else arg.replace(PROMPT, prompt)
    }
    return json(
        "name" to profile.str("name"),
        "command" to profile.str("command").replace(PROMPT, prompt),
        "args" to JSONArray(args),
    )
}

internal fun editedProfile(base: Json?, name: String, command: String, args: List<String>): Json {
    val copy = base?.let { Json(it.toString()) } ?: json("id" to "profile_" + uuid())
    if (args.isNotEmpty() || copy.has("args")) copy.put("args", JSONArray(args))
    return copy.put("name", name.trim()).put("command", command.trim())
}

@Composable
internal fun HostTerminalSettings(edits: HostEdits, config: Json) = with(edits) {
    if (config.has("enableTerminalAgentHooks"))
        setting(ui("终端 Agent 钩子"), ui("开启时会在 Agent 配置文件中安装钩子，用于接收状态和提醒。"), config.optBoolean("enableTerminalAgentHooks")) {
            json("enableTerminalAgentHooks" to it)
        }

    val profiles = remember(config) { hostProfiles(config) }
    var editing by remember { mutableStateOf<Int?>(null) }
    fun persist(next: List<Json>) = save(json("terminalProfiles" to JSONArray(next)))
    val index = editing
    if (index != null) {
        val base = profiles.getOrNull(index)
        var name by remember { mutableStateOf(base?.str("name").orEmpty()) }
        var command by remember { mutableStateOf(base?.str("command").orEmpty()) }
        val args = remember { base?.values("args").orEmpty().toMutableStateList() }
        PanelSection(if (base == null) ui("新建终端配置") else ui("编辑终端配置"))
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(name, ui("名称")) { if (!busy) name = it }
            Field(command, ui("可执行文件或路径")) { if (!busy) command = it }
            Hint(ui("每行一个独立参数，无需引号。用 {0} 标记启动时填写的提示词。", PROMPT))
            args.forEachIndexed { i, value ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Field(value, ui("参数 {0}", i + 1), Modifier.weight(1f), multi = true) {
                        if (!busy) args[i] = it
                    }
                    Action(I.RemoveCircleOutline, ui("移除参数 {0}", i + 1), enabled = editable) {
                        args.removeAt(i)
                    }
                }
            }
            FlowRow {
                LinkButton({ args.add("") }, enabled = editable) { Text(ui("添加参数")) }
                LinkButton({ editing = null }, enabled = !busy) { Text(ui("取消")) }
            }
            Cta(ui("保存配置"), editable && name.isNotBlank() && command.isNotBlank()) {
                val changed = editedProfile(base, name, command, args.toList())
                val next = profiles.toMutableList()
                if (base == null) next.add(changed) else next[index] = changed
                persist(next)
            }
        }
    } else {
        TerminalProfiles(profiles, editable,
            edit = { editing = it },
            move = { from, to -> persist(profiles.toMutableList().apply { add(to, removeAt(from)) }) },
            remove = { i ->
                confirm(ui("删除终端配置？"), ui("将从主机中移除「{0}」，已启动的终端不受影响。", profiles[i].str("name"))) {
                    persist(profiles.filterIndexed { j, _ -> j != i })
                }
            },
        )
    }
}

private enum class ProfileAction { Edit, Up, Down, Delete }

@Composable
internal fun TerminalProfiles(
    profiles: List<Json>,
    editable: Boolean,
    edit: (Int) -> Unit,
    move: (Int, Int) -> Unit,
    remove: (Int) -> Unit,
) {
    PanelSection(ui("启动配置"), inset = LineInset)
    Hint(ui("进入工作区终端，打开终端列表即可选择配置。"), Modifier.padding(horizontal = LineInset).padding(bottom = 6.dp))
    profiles.forEachIndexed { i, profile ->
        val title = profile.str("name")
        val command = profile.str("command")
        if (!editable) Line(I.Terminal, title, command, unlimitedSubtitle = true)
        else Line(I.Terminal, title, command, unlimitedSubtitle = true, click = { edit(i) }, end = {
            val anchor = rememberCouiMenuAnchor()
            var open by remember(profile) { mutableStateOf(false) }
            Box {
                Action(I.MoreHoriz, ui("{0} 的更多操作", title), Modifier.couiMenuAnchor(anchor), muted) {
                    anchor.open { open = true }
                }
                Menu(
                    expanded = open,
                    anchor = anchor,
                    onDismissRequest = { open = false },
                    items = buildList {
                        add(CouiMenuItem(ProfileAction.Edit, ui("编辑"), I.Edit))
                        if (i > 0) add(CouiMenuItem(ProfileAction.Up, ui("上移"), I.ArrowUpward))
                        if (i < profiles.lastIndex) add(CouiMenuItem(ProfileAction.Down, ui("下移"), I.ArrowDownward))
                        add(CouiMenuItem(ProfileAction.Delete, ui("删除"), I.DeleteOutline,
                            dividerBefore = true, iconTint = palette.error))
                    },
                    onItemClick = {
                        open = false
                        when (it.value) {
                            ProfileAction.Edit -> edit(i)
                            ProfileAction.Up -> move(i, i - 1)
                            ProfileAction.Down -> move(i, i + 1)
                            ProfileAction.Delete -> remove(i)
                        }
                    },
                )
            }
        })
    }
    if (editable) Line(I.Add, ui("添加启动配置")) { edit(profiles.size) }
}

@Composable
internal fun TerminalProfileLauncher(m: PaseoModel, c: Daemon, workspace: String, close: () -> Unit) {
    Sheet(ui("用配置新建终端"), close) {
        if (!m.info.hostAllows("daemon.read") || !m.info.hostAllows("workspace.write")) {
            Hint(ui("此设备缺少读取主机配置或创建终端的权限。"), Modifier.padding(12.dp))
            return@Sheet
        }
        Request(m, c, workspace, load = { it.readHostSettings() }) { config ->
            val profiles = remember(config) { hostProfiles(config) }
            if (profiles.isEmpty()) Hint(ui("请先到主机设置添加终端配置。"), Modifier.padding(12.dp))
            var selected by remember(config) { mutableStateOf<Json?>(null) }
            var prompt by remember(selected) { mutableStateOf("") }
            val chosen = selected
            if (chosen == null) {
                profiles.forEach { p ->
                    Line(I.Terminal, p.str("name"), p.str("command")) { selected = p }
                }
            } else {
                Line(I.SwapHoriz, chosen.str("name"), ui("更换配置")) { selected = null }
                if (PROMPT in chosen.str("command") || chosen.values("args").any { PROMPT in it })
                    Field(prompt, ui("启动提示词（可选）"), Modifier.padding(horizontal = 16.dp), multi = true) { prompt = it }
                val launch = resolvedProfile(chosen, prompt)
                val command = launch.str("command")
                val preview = JSONArray(listOf(command) + launch.values("args")).toString()
                val cwd = m.space?.cwd.orEmpty()
                PanelSection(ui("即将在 {0} 执行", c.host.name))
                val inset = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                Text(cwd, inset)
                Text(preview, inset)
                Hint(ui("请核对可执行文件及参数，仅运行可信命令。"), inset)
                Cta(ui("确认并启动终端"), command.isNotBlank() && !m.tabs.creatingTerminal, inset) {
                    if (m.daemon === c && m.active?.uid == c.host.uid && m.workspaceId == workspace &&
                        m.space?.cwd == cwd && m.info.hostAllows("workspace.write")) {
                        close()
                        m.tabs.createTerminal(launch)
                    }
                }
            }
        }
    }
}
