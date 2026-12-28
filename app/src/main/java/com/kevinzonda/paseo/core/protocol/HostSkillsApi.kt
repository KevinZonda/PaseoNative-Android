package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.ui
import org.json.JSONArray

internal data class SkillChoice(val all: Boolean, val selected: Set<String>) {
    // Keep the custom draft intact while previewing the host's current and future skills.
    fun effective(available: List<String>) = if (all) copy(selected = available.toSet()) else this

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
            check(selection.optJSONArray("skills") != null) { ui("缺少所选技能列表") }
            SkillChoice(false, selection.values("skills").toSet())
        }
        else -> error(ui("无法识别此主机的 Skills 配置"))
    }
}

private fun Json.checkedSkills(): Json = apply {
    check(str("state") in setOf("not-installed", "up-to-date", "drift") &&
        listOf("available", "installed", "ops").all { optJSONArray(it) != null }) { ui("主机未返回完整 Skills 状态") }
    skillChoice()
}

internal enum class SkillAction(val request: String) {
    Reconcile("agent.skills.reconcile.request"),
    Uninstall("agent.skills.uninstall.request"),
    Save("agent.skills.save_selection.request"),
}

internal class SkillResult(val status: Json, val removals: List<String>?)

internal suspend fun Daemon.readSkills(): Json = rpc("agent.skills.get_status.request").checkedSkills()

internal suspend fun Daemon.updateSkills(
    action: SkillAction,
    current: Json,
    draft: SkillChoice?,
    removals: List<String>?,
    verify: () -> Unit,
): SkillResult {
    val actual = readSkills()
    check(listOf("state", "selection", "installed", "available", "ops").all {
        sameHostValue(actual.opt(it), current.opt(it))
    }) { ui("主机上的 Skills 已更改，请刷新后重新选择。") }
    verify()
    val result = rpc(action.request, draft?.request(removals) ?: Json()).checkedSkills()
    if (result.isNull("confirmationRequired")) return SkillResult(result, null)
    check(draft != null && removals == null) { ui("待删除列表已变更，请刷新后重试。") }
    val names = result.getJSONObject("confirmationRequired").values("removals")
    check(names.isNotEmpty() && names.none { it.isBlank() }) { ui("未收到完整的待删除列表。") }
    return SkillResult(result, names)
}
