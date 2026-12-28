package com.kevinzonda.paseo.feature.composer

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.withSetting
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.design.Hint
import com.kevinzonda.paseo.design.I
import com.kevinzonda.paseo.design.Line
import com.kevinzonda.paseo.design.Sheet
import com.kevinzonda.paseo.feature.provider.*
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.CancellationException

@Composable
internal fun DraftProviderOptions(m: PaseoModel, config: ComposerModel, tab: WorkspaceTab, cwd: String?) {
    val client = m.daemon ?: return
    val target = config.staged ?: return
    val data = config.agent
    val host = client.host.uid
    if (config.provider == null || profileUnavailable(data, config.provider, host) != null) return
    val edits = if (data.str("controlHost") == host) data.controlChoice(target) else null
    val options = edits ?: data.obj("profileOptions")
    ProviderOptionSheet(m, client, tab.id, target, cwd.orEmpty(), options) { next ->
        if (m.tabs.draft != tab || m.tabs.submitting || m.daemon !== client) return@ProviderOptionSheet
        val local = if (data.has("controlHost") && data.str("controlHost") != host)
            data.withSetting("controlEdits", null) else data
        val fields = local.withControlChoice(target, next)
        fields.put("controlHost", host)
        // A fresh draft may have selected the host's first available provider implicitly.
        fields.put("provider", config.providerId)
        fields.put("model", config.modelId)
        m.tabs.editDraft(tab.id, fields)
    }
}

@Composable
internal fun StagedProviderOptions(m: PaseoModel, config: ComposerModel, draft: QueueDraft) {
    val client = m.daemon ?: return
    val target = config.staged ?: return
    val agent = config.agent
    if (!m.info.workspaceAllows("workspace.write") || !m.info.obj("features").optBoolean("providerSwitching")) return
    val options = target.controlChoice(target) ?: target.obj("providerOptions")
    ProviderOptionSheet(m, client, agent.id, target, agent.cwd, options) { next ->
        if (m.daemon !== client || m.agentId != agent.id || draft.staged !== target ||
            m.sending || m.uploading || draft.withdrawing || m.loading) return@ProviderOptionSheet
        draft.staged = target.withControlChoice(target, next)
    }
}

@Composable
private fun ProviderOptionSheet(
    m: PaseoModel,
    client: Daemon,
    owner: String,
    target: Json,
    cwd: String,
    options: Json,
    change: (Json) -> Unit,
) {
    if (!m.info.canListProviderOptions() || target.str("provider").isBlank()) return
    val query = target.controlQuery(cwd, options)
    val request = query.toString()
    key(client, owner, target.optionKey(), cwd) {
        var open by remember { mutableStateOf(false) }
        var retry by remember { mutableIntStateOf(0) }
        var controls by remember { mutableStateOf<List<LiveControl>>(emptyList()) }
        var resolved by remember { mutableStateOf("") }
        var problem by remember(request, retry) { mutableStateOf("") }
        LaunchedEffect(request, retry) {
            try {
                val reply = client.providerControls(query)
                if (client === m.daemon) {
                    controls = liveControls(reply)
                    resolved = request
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.message ?: ui("加载失败")
            }
        }
        if (open || controls.isNotEmpty() || problem.isNotBlank() || options.length() > 0) {
            val summary = if (problem.isNotBlank()) ui("加载失败")
                else controls.joinToString(ui("、")) { it.field.str("label", it.key) }
            Line(I.Tune, ui("提供方选项"), summary) { open = true }
        }
        if (open) Sheet(ui("提供方选项"), { open = false }) {
            when {
                problem.isNotBlank() -> Line(I.Refresh, ui("重试"), problem) { retry++ }
                controls.isEmpty() && resolved == request ->
                    Hint(ui("当前提供方没有返回可选项"), Modifier.padding(16.dp))
                controls.isEmpty() -> Hint(ui("加载中…"), Modifier.padding(16.dp))
                else -> controls.forEach { control ->
                    // Show the host's normalized choices. During a refresh, reflect the local edit immediately.
                    val value = if (resolved == request) control.value else options.opt(control.key)
                    key(control.key) {
                        SettingControl(control.field, value) { selected ->
                            if (m.info.canListProviderOptions()) change(options.withSetting(control.key, selected))
                        }
                    }
                }
            }
            if (options.length() > 0) Line(I.Refresh, ui("恢复提供方默认选项")) { change(Json()) }
        }
    }
}
