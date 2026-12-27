package com.kevinzonda.paseo

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONArray

internal fun Json.canListProviderOptions() =
    obj("features").optBoolean("providerOptionControls") && workspaceAllows("daemon.read", hub = true)

// Controls depend on the target, not the live agent. Keep edits per configuration so that
// switching to another model cannot send a hidden toggle and switching back restores it.
// An empty object explicitly clears inherited profile or withdrawn-queue options.
private val optionFields = listOf("provider", "model", "modeId", "thinkingOptionId")
private fun Json.optionKey() = JSONArray(optionFields.map { str(it) }).toString()

internal fun Json.controlChoice(target: Json): Json? = obj("controlEdits").optJSONObject(target.optionKey())

internal fun Json.withControlChoice(target: Json, options: Json) =
    withSetting("controlEdits", obj("controlEdits").withSetting(target.optionKey(), options))

// Whitelist fields. Neither prompts nor the rest of a queued message belong in an options lookup.
internal fun Json.controlQuery(cwd: String, options: Json): Json {
    val draft = json("cwd" to cwd.ifBlank { "~" })
    optionFields.forEach { field -> str(field).takeIf { it.isNotBlank() }?.let { draft.put(field, it) } }
    if (options.length() > 0) draft.put("providerOptions", options)
    return json("draftConfig" to draft)
}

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
                val reply = client.rpc("provider.controls.list.request", query)
                check(reply.str("provider") == target.str("provider") && reply.optJSONArray("controls") != null) {
                    ui("提供方选项响应不匹配")
                }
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
