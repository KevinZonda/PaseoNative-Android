package com.kevinzonda.paseo.feature.provider

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.AppNotice
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.readHostSettings
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.composer.ComposerModel
import com.kevinzonda.paseo.feature.composer.QueueDraft
import com.kevinzonda.paseo.feature.composer.canSwitchTo
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.Request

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
            val message = client.applyLiveConfig(id, type, args)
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
            Request(m, client, load = { it.readHostSettings() }) { data ->
                val profiles = data.rows("agentProfiles").filter { profile ->
                    if (profile.str("provider") == provider) profile.liveProfilePatch(config.modes).length() > 0
                    else info.workspaceAllows("workspace.write") && info.obj("features").optBoolean("providerSwitching") &&
                        m.providers.any { it.str("provider") == profile.str("provider") && it.canSwitchTo() }
                }
                if (profiles.isEmpty()) Hint(ui("没有适用于当前会话的配置"), Modifier.padding(16.dp))
                profiles.forEach { profile ->
                    val detail = listOf("provider", "model", "modeId", "thinkingOptionId")
                        .map { profile.str(it) }.filter { it.isNotBlank() }.joinToString("  ")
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
                    liveProfileRequest(latest, id, provider, patch, controls)
                }
            }
        }
    }
}
