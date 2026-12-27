package com.kevinzonda.paseo

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray

internal data class SkillChoice(val all: Boolean, val selected: Set<String>) {
    fun request(removals: List<String>? = null) = json(
        "selection" to if (all) json("mode" to "all")
            else json("mode" to "custom", "skills" to JSONArray(selected.sorted())),
        "confirmedRemovals" to removals?.let { JSONArray(it) },
    )
}

internal fun Json.skillChoice(): SkillChoice {
    val selection = getJSONObject("selection")
    return when (selection.getString("mode")) {
        "all" -> SkillChoice(true, values("available").toSet())
        "custom" -> {
            check(selection.optJSONArray("skills") != null) { "缺少所选技能列表" }
            SkillChoice(false, selection.values("skills").toSet())
        }
        else -> error("无法识别此主机的 Skills 配置")
    }
}

private fun Json.checkedSkills(): Json = apply {
    check(str("state") in setOf("not-installed", "up-to-date", "drift") &&
        listOf("available", "installed", "ops").all { optJSONArray(it) != null }) { "主机未返回完整 Skills 状态" }
    skillChoice()
}

@Composable
internal fun HostSkills(edits: HostEdits) = with(edits) {
    if (!features.optBoolean("skillManagement")) {
        Hint("此主机不支持管理 Skills。")
        return@with
    }
    var status by remember { mutableStateOf<Json?>(null) }
    suspend fun read() = client.rpc("agent.skills.get_status.request").checkedSkills()
    fun refresh() = edits.run(false) { status = read() }
    LaunchedEffect(edits) { refresh() }
    if (!busy) Line(I.Refresh, "刷新 Skills", "将放弃未保存的选择") { refresh() }
    Feedback()
    val current = status ?: return@with
    val available = current.values("available")
    val installed = current.values("installed")
    val initial = current.skillChoice()
    var choice by remember(current) { mutableStateOf(initial) }

    fun change(type: String, draft: SkillChoice? = null, removals: List<String>? = null): Unit = edits.run {
        val actual = read()
        check(listOf("state", "selection", "installed", "available", "ops").all {
            sameHostValue(actual.opt(it), current.opt(it))
        }) { "主机上的 Skills 已更改，请刷新后重新选择。" }
        verify()
        val result = client.rpc(type, draft?.request(removals) ?: Json()).checkedSkills()
        if (!result.isNull("confirmationRequired")) {
            check(draft != null && removals == null) { "待删除列表已变更，请刷新后重试。" }
            val names = result.getJSONObject("confirmationRequired").values("removals")
            check(names.isNotEmpty() && names.none { it.isBlank() }) { "未收到完整的待删除列表。" }
            confirm("删除下列 Skills 目录？", names.joinToString("\n") + "\n目录内自行添加的文件也会被删除。") {
                change(type, draft, names)
            }
        } else status = result
    }

    val state = current.str("state")
    val changes = current.rows("ops").filter { it.str("kind") in setOf("add", "update") }
    Hint(when (state) {
        "not-installed" -> "尚未安装"
        "up-to-date" -> "已安装 ${installed.size} 项 · 已是最新"
        else -> "已安装 ${installed.size} 项 · 与保存的选择或内置版本有差异"
    }, Modifier.padding(12.dp))
    if (editable && choice == initial) {
        if ((state == "not-installed" || changes.isNotEmpty()) && available.any { it in initial.selected }) {
            val action = if (state == "not-installed") "安装" else "更新"
            val summary = changes.joinToString("\n") {
                (if (it.str("kind") == "add") "新增 " else "更新 ") + it.str("name")
            }.ifBlank { initial.selected.joinToString() }
            Line(I.Download, "$action Skills", summary) {
                confirm("$action Skills？", summary + "\n可能覆盖同名文件。") {
                    change("agent.skills.reconcile.request")
                }
            }
        }
        if (state != "not-installed") {
            Line(I.DeleteOutline, "卸载全部 Paseo Skills", color = palette.error) {
                confirm("卸载全部 Paseo Skills？", installed.joinToString() + "\n将删除整个技能目录及其中自行添加的文件。") {
                    change("agent.skills.uninstall.request")
                }
            }
        }
    }
    Section("要安装的技能")
    Line(I.SelectAll, "全部技能", "自动包含将来新增的技能", end = {
        if (editable) Toggle("全部技能", choice.all) { choice = SkillChoice(it, available.toSet()) }
        else Tag(if (choice.all) "全部" else "自选")
    })
    (available + installed + choice.selected).distinct().forEach { name ->
        val selected = name in choice.selected
        Line(I.Extension, name, when {
            name !in available -> "当前版本未提供"
            name in installed -> "已安装"
            else -> "未安装"
        }, end = {
            if (editable && !choice.all && (name in available || selected))
                Toggle(name, selected) {
                    choice = choice.copy(selected = if (it) choice.selected + name else choice.selected - name)
                }
            else if (selected) Tag("已选")
        })
    }
    if (info.hostAllows("daemon.manage"))
        Cta("保存并应用选择", editable && (choice != initial || state == "drift")) {
            val draft = choice
            confirm("应用 Skills 选择？", "主机会同步所选技能，可能覆盖同名文件。如需删除目录，将另行确认。") {
                change("agent.skills.save_selection.request", draft)
            }
        }
}
