package com.kevinzonda.paseo

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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

internal fun PaseoModel.submitLiveConfig(
    client: Daemon,
    config: ComposerModel,
    draft: QueueDraft,
    request: (Json) -> Pair<String, Json>,
) {
    act {
        if (daemon !== client || sending || uploading || loading || draft.withdrawing || draft.staged != null)
            return@act
        check(config.matchesLiveAgent(agent)) { ui("会话已更改，请重新选择") }
        val id = config.agent.id
        val (type, args) = request(info)
        try {
            val reply = client.rpc(type, args, 90000)
            reply.checkConfigReply(id)
            val message = reply.obj("notice").str("message")
            if (daemon === client && agentId == id && agent?.str("provider") == config.providerId && message.isNotBlank())
                notice = AppNotice(message)
        } finally {
            // A provider can reject a later field after accepting the model. Re-read, never replay.
            if (daemon === client) reloadAgent(id)
        }
    }
}

@Composable
internal fun LiveAgentOptions(m: PaseoModel, config: ComposerModel, draft: QueueDraft, close: () -> Unit) {
    val client = m.daemon ?: return
    val id = config.agent.id
    val provider = config.providerId
    if (id.isBlank() || provider.isBlank() || config.staged != null) return
    val info = m.info
    val controls = if (info.workspaceAllows("workspace.write") ||
        (info.canApplyConfig() && info.obj("features").optBoolean("providerOptionControls"))
    ) liveControls(config.agent) else emptyList()
    if (controls.isEmpty() && !info.canApplyProfiles()) return
    var open by remember(client, id, provider) { mutableStateOf(false) }
    var selected by remember(client, id, provider) { mutableStateOf<Json?>(null) }
    Line(I.Tune, ui("会话配置与功能")) { open = true }
    if (!open) return
    fun current() = m.daemon === client && config.matchesLiveAgent(m.agent) &&
        !m.sending && !m.uploading && !m.loading && draft.staged == null && !draft.withdrawing
    Sheet(ui("会话配置与功能"), { open = false }) {
        controls.forEach { control ->
            SettingControl(control.field, control.value) { value ->
                if (!current()) return@SettingControl
                close()
                m.submitLiveConfig(client, config, draft) { latest ->
                    liveOptionRequest(latest, id, provider, control, value)
                }
            }
        }
        if (info.canApplyProfiles()) {
            Section(ui("Agent 配置"))
            Request(m, client, load = { it.rpc("get_daemon_config_request").getJSONObject("config") }) { data ->
                val profiles = data.rows("agentProfiles").filter { profile ->
                    if (profile.str("provider") == provider) profile.liveProfilePatch(config.modes).length() > 0
                    else info.workspaceAllows("workspace.write") && info.obj("features").optBoolean("providerSwitching") &&
                        m.providers.any { it.str("provider") == profile.str("provider") && it.canSwitchTo() }
                }
                if (profiles.isEmpty()) Hint(ui("没有适用于当前会话的配置"), Modifier.padding(16.dp))
                profiles.forEach { profile ->
                    val detail = listOf("provider", "model", "modeId", "thinkingOptionId")
                        .map { profile.str(it) }.filter { it.isNotBlank() }.joinToString(" · ")
                    Line(profile.profileIcon(), profile.str("name"), detail, color = profile.profileColor()) {
                        selected = profile
                    }
                }
            }
        }
    }
    selected?.let { profile ->
        val switching = profile.str("provider") != provider
        val patch = profile.liveProfilePatch(config.modes)
        val mode = if (switching) m.providers.find { it.str("provider") == profile.str("provider") }?.rows("modes").orEmpty()
            else config.modes
        val unattended = mode.any { it.id == profile.str("modeId") && it.optBoolean("isUnattended") }
        val message = buildList {
            add(ui("应用「{0}」到当前会话，不更改系统提示词。", profile.str("name")))
            if (switching) add(ui("发送下一条消息时，主机会将对话上下文交给新提供方。切换前可修改模型和权限。"))
            if (!switching && profile.str("modeId").isNotBlank() && !patch.has("modeId"))
                add(ui("配置中的权限模式不可用，保留当前权限。"))
            if (unattended) add(ui("该模式可能允许模型在无需逐项确认的情况下执行操作。"))
        }.joinToString("\n")
        Confirm(ui("应用会话配置？"), message, { selected = null }, ui("应用"), dangerous = unattended) {
            if (!current() || !m.info.canApplyProfiles()) return@Confirm
            if (switching) {
                if (!m.info.workspaceAllows("workspace.write") || !m.info.obj("features").optBoolean("providerSwitching") ||
                    m.providers.none { it.str("provider") == profile.str("provider") && it.canSwitchTo() })
                    return@Confirm
                draft.staged = profile.profileLaunch().apply { remove("systemPrompt") }
                close()
            } else if (patch.length() > 0) {
                close()
                m.submitLiveConfig(client, config, draft) { latest ->
                    check(latest.canApplyProfiles()) { ui("主机未授予写入权限") }
                    "agent.config.apply.request" to json(
                        "agentId" to id, "expectedProvider" to provider,
                        "config" to patch.forAgentHost(latest, controls),
                    )
                }
            }
        }
    }
}
