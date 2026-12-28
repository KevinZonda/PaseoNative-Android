package com.kevinzonda.paseo.feature.tools

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import java.math.BigDecimal
import java.util.TimeZone

internal fun ScheduleForm.cadenceLabel(): String {
    if (cron) return "$timing ($timezone)"
    val value = timing.toLongOrNull()?.takeIf { it > 0 } ?: return "—"
    if (!milliseconds) return ui("每 {0} 分钟", value)
    val seconds = BigDecimal.valueOf(value, 3).stripTrailingZeros().toPlainString()
    return ui("每 {0} 秒", seconds)
}

internal fun Json.schedulePermission(vararg choices: String) =
    !has("permissions") || values("permissions").any { it in choices }

internal fun scheduleRoots(projects: List<Json>) =
    projects.filter { it.str("projectRootPath").isNotBlank() }
        .distinctBy { it.str("projectRootPath").trim() }

// schedule/logs returns chronological order. Resolve only against this host's live directory.
internal fun scheduleRuns(response: Json) = response.rows("runs").asReversed()

internal fun scheduleRunAgent(run: Json, agents: List<Json>): Json? {
    val id = run.str("agentId").ifBlank { return null }
    val workspace = run.str("workspaceId")
    return agents.find { it.id == id && (workspace.isBlank() || it.str("workspaceId") == workspace) }
}

internal data class ScheduleProject(
    val cwd: String = "",
    val provider: String = "",
    val model: String = "",
    val mode: String = "",
    val thinking: String = "",
    val archive: Boolean = true,
    val worktree: Boolean = false,
) {
    fun fields(lifecycle: Boolean, original: ScheduleProject?): Json {
        require(cwd.isNotBlank() && provider.isNotBlank())
        val config = Json()
        if (cwd != original?.cwd) config.put("cwd", cwd)
        if (provider != original?.provider) config.put("provider", provider)
        fun option(key: String, value: String, before: String?) {
            if (value != before.orEmpty()) config.put(key, value.ifBlank { null } ?: Json.NULL)
        }
        option("model", model, original?.model)
        option("modeId", mode, original?.mode)
        option("thinkingOptionId", thinking, original?.thinking)
        if (lifecycle) {
            if (archive != original?.archive) config.put("archiveOnFinish", archive)
            if (worktree != original?.worktree)
                config.put("isolation", if (worktree) "worktree" else "local")
        }
        return config
    }
}

private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L

internal data class ScheduleForm(
    val name: String = "",
    val prompt: String = "",
    val limit: String = "",
    val cron: Boolean = false,
    val timing: String = "60",
    val milliseconds: Boolean = false,
    val timezone: String = TimeZone.getDefault().id,
    val agentId: String = "",
    val project: ScheduleProject? = null,
) {
    val validLimit get() = limit.isBlank() ||
        (limit.all { it in '0'..'9' } && (limit.toLongOrNull() ?: 0L) in 1..MAX_SAFE_INTEGER)

    val validTiming get() = if (cron) timing.trim().split(Regex("\\s+")).size == 5
        else (timing.toLongOrNull() ?: 0L) in 1..(if (milliseconds) MAX_SAFE_INTEGER else 525600L)

    fun request(original: Json?, lifecycle: Boolean): Json {
        val before = original?.let { from(it) }
        val changedCadence = before == null || cron != before.cron || timing != before.timing ||
            milliseconds != before.milliseconds || (cron && timezone != before.timezone)
        require(prompt.isNotBlank() && validLimit && (!changedCadence || validTiming))
        return Json().apply {
            if (original != null) {
                require(original.id.isNotBlank() && (project == null) == (before?.project == null))
                put("scheduleId", original.id)
            } else put("runOnCreate", false)
            if (name.trim() != before?.name.orEmpty())
                put("name", name.trim().ifBlank { null } ?: Json.NULL)
            if (prompt.trim() != before?.prompt) put("prompt", prompt.trim())
            if (limit.trim() != before?.limit.orEmpty()) put("maxRuns", limit.toLongOrNull() ?: Json.NULL)
            // The host reschedules active tasks on every cadence write, even if unchanged.
            if (changedCadence)
                put("cadence", if (cron)
                    json("type" to "cron", "expression" to timing.trim(), "timezone" to timezone)
                else json("type" to "every", "everyMs" to timing.toLong() * if (milliseconds) 1 else 60000))
            if (project != null) {
                val config = project.fields(lifecycle, before?.project)
                if (original == null) {
                    if (name.isNotBlank()) config.put("title", name.trim())
                    put("target", json("type" to "new-agent", "config" to config))
                } else if (config.length() > 0) put("newAgentConfig", config)
            } else {
                require(agentId.isNotBlank() && (before == null || before.agentId == agentId))
                if (original == null) put("target", json("type" to "agent", "agentId" to agentId))
            }
        }
    }

    companion object {
        fun from(s: Json): ScheduleForm {
            val cadence = s.obj("cadence")
            val cron = cadence.str("type") == "cron"
            val ms = cadence.optLong("everyMs")
            val exact = !cron && (ms % 60000 != 0L || ms / 60000 > 525600)
            val target = s.obj("target")
            val config = target.obj("config")
            return ScheduleForm(
                name = s.str("name"),
                prompt = s.str("prompt"),
                limit = s.str("maxRuns"),
                cron = cron,
                timing = if (cron) cadence.str("expression") else (if (exact) ms else ms / 60000).toString(),
                milliseconds = exact,
                timezone = if (cron) cadence.str("timezone", "UTC") else TimeZone.getDefault().id,
                agentId = target.str("agentId"),
                project = if (target.str("type") == "new-agent")
                    ScheduleProject(
                        cwd = config.str("cwd"),
                        provider = config.str("provider"),
                        model = config.str("model"),
                        mode = config.str("modeId"),
                        thinking = config.str("thinkingOptionId"),
                        archive = config.optBoolean("archiveOnFinish", true),
                        worktree = config.str("isolation") == "worktree",
                    )
                else null,
            )
        }
    }
}

// Compare fields the user actually sent. Older hosts can silently drop newer options.
internal fun scheduleConfirmed(request: Json, saved: Json): Boolean {
    fun matches(sent: Json, actual: Json) = sent.keys().asSequence().all { key ->
        sent.str(key) == actual.str(key)
    }
    if (saved.id.isBlank() || request.str("scheduleId", saved.id) != saved.id) return false
    for (key in listOf("name", "prompt", "maxRuns"))
        if (request.has(key) && request.str(key) != saved.str(key)) return false
    if (!matches(request.obj("cadence"), saved.obj("cadence"))) return false
    val target = saved.obj("target")
    val expected = request.obj("target")
    if (request.has("target") && (expected.str("type") != target.str("type") ||
        expected.str("agentId") != target.str("agentId"))) return false
    val config = request.optJSONObject("newAgentConfig") ?: expected.obj("config")
    return matches(config, target.obj("config"))
}
