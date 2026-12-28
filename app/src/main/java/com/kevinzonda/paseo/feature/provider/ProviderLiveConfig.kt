package com.kevinzonda.paseo.feature.provider

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.feature.composer.ComposerModel
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import org.json.JSONArray

internal data class LiveControl(val field: Json, val value: Any?) {
    val key = field.str("key")
}

// Snapshot controls use key/choices/value. Older providers send features with id/options/id.
internal fun liveControls(agent: Json): List<LiveControl> {
    val controls = agent.rows("controls")
    val options = agent.obj("options")
    return controls.ifEmpty { agent.rows("features") }.mapNotNull { field ->
        val key = field.str("key", field.id)
        if (key.isBlank() || field.str("type") !in listOf("toggle", "select")) return@mapNotNull null
        if (controls.isNotEmpty()) LiveControl(field, options.opt(key))
        else {
            val migrated = field.withSetting("key", key)
            if (field.str("type") == "select") {
                val choices = field.rows("options")
                migrated.put("choices", JSONArray(choices.map { it.withSetting("value", it.id) }))
                migrated.put("defaultValue", choices.find { it.optBoolean("isDefault") }?.id)
            }
            LiveControl(migrated, field.opt("value")?.takeUnless { field.isNull("value") })
        }
    }.distinctBy { it.key }
}

internal fun Json.canApplyConfig() =
    obj("features").optBoolean("agentConfigApply") && workspaceAllows("workspace.write", hub = true)

internal fun Json.canApplyProfiles() =
    canApplyConfig() && supportsAgentProfiles() && agentSettingsPermission("daemon.read")

internal fun Json.liveProfilePatch(modes: List<Json>): Json {
    val launch = profileLaunch()
    val mode = launch.str("modeId")
    return json(
        "modelId" to launch.opt("model"),
        "modeId" to mode.takeIf { it.isNotBlank() && modes.any { row -> row.id == it } },
        "thinkingOptionId" to launch.opt("thinkingOptionId"),
        "options" to launch.optJSONObject("providerOptions"),
    )
}

// Before providerOptionControls the wire format was featureValues. The legacy setters
// require concrete values even for a reset, so resolve nulls against the agent's controls.
internal fun Json.forAgentHost(info: Json, controls: List<LiveControl>): Json {
    if (!has("options") || info.obj("features").optBoolean("providerOptionControls")) return this
    val result = Json(toString())
    val values = result.getJSONObject("options")
    for (key in values.keys().asSequence().toList()) {
        if (!values.isNull(key)) continue
        val control = controls.find { it.key == key }?.field
        val reset = when (control?.str("type")) {
            "toggle" -> false
            "select" -> control.opt("defaultValue")
            else -> null
        }
        check(reset != null && reset != Json.NULL) { ui("请更新主机后再重置选项「{0}」", key) }
        values.put(key, reset)
    }
    result.remove("options")
    return result.put("featureValues", values)
}

internal fun liveOptionRequest(
    info: Json,
    agent: String,
    provider: String,
    control: LiveControl,
    value: Any,
): Pair<String, Json> {
    val key = control.key
    require(agent.isNotBlank() && provider.isNotBlank() && key.isNotBlank())
    require(when (control.field.str("type")) {
        "toggle" -> value is Boolean
        "select" -> value is String && control.field.rows("choices").any { it.str("value") == value }
        else -> false
    })
    val args = json("agentId" to agent, "expectedProvider" to provider)
    if (info.canApplyConfig() && info.obj("features").optBoolean("providerOptionControls"))
        return "agent.config.apply.request" to args.put("config", json("options" to json(key to value)))
    check(info.workspaceAllows("workspace.write")) { ui("主机未授予写入权限") }
    return "set_agent_feature_request" to args.put("featureId", key).put("value", value)
}

internal fun ComposerModel.matchesLiveAgent(current: Json?): Boolean =
    staged == null && agent.id.isNotBlank() && providerId.isNotBlank() &&
        current != null && current.id == agent.id && current.str("provider") == providerId &&
        current.str("archivedAt").isBlank() && current.str("model") == modelId &&
        current.str("currentModeId") == mode &&
        current.str("thinkingOptionId") == agent.str("thinkingOptionId")

internal fun ComposerModel.liveSelectionRequest(info: Json, tab: String, value: String): Pair<String, Json> {
    val (field, choices, legacy) = when (tab) {
        "model" -> Triple("modelId", models, "set_agent_model_request")
        "mode" -> Triple("modeId", modes, "set_agent_mode_request")
        "thinking" -> Triple("thinkingOptionId", thinking, "set_agent_thinking_request")
        else -> error(ui("会话已更改，请重新选择"))
    }
    val choice = choices.firstOrNull { it.id == value && it.optBoolean("isSelectable", true) }
    check(matchesLiveAgent(agent) && value.isNotBlank() && choice != null) { ui("会话已更改，请重新选择") }
    val args = json("agentId" to agent.id, "expectedProvider" to providerId)
    if (!info.canApplyConfig()) {
        check(info.workspaceAllows("workspace.write")) { ui("主机未授予写入权限") }
        return legacy to args.put(field, value)
    }
    val patch = json(field to value)
    // An omitted field keeps the old preference. Only clear an explicit effort when the
    // destination publishes options that exclude it. Missing catalog data is inconclusive.
    if (tab == "model") {
        val effort = agent.str("thinkingOptionId")
        val options = choice.optJSONArray("thinkingOptions")
        if (effort.isNotBlank() && options != null) {
            val incompatible = (0 until options.length()).all { index ->
                val id = options.optJSONObject(index)?.id.orEmpty()
                id.isNotBlank() && id != effort
            }
            if (incompatible) patch.put("thinkingOptionId", Json.NULL)
        }
    }
    return "agent.config.apply.request" to args.put("config", patch)
}

internal fun Json.checkConfigReply(agent: String) {
    check(str("agentId") == agent && opt("accepted") == true && problem() == null) {
        problem() ?: ui("主机未应用此配置")
    }
}

internal fun liveProfileRequest(
    info: Json,
    agent: String,
    provider: String,
    patch: Json,
    controls: List<LiveControl>,
): Pair<String, Json> {
    check(info.canApplyProfiles()) { ui("主机未授予写入权限") }
    return "agent.config.apply.request" to json(
        "agentId" to agent, "expectedProvider" to provider,
        "config" to patch.forAgentHost(info, controls),
    )
}

internal suspend fun Daemon.applyLiveConfig(agent: String, type: String, fields: Json): String {
    val reply = rpc(type, fields, 90000)
    reply.checkConfigReply(agent)
    return reply.obj("notice").str("message")
}
