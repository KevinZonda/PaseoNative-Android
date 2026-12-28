package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.feature.provider.ProviderUpdate
import com.kevinzonda.paseo.feature.provider.withSetting
import com.kevinzonda.paseo.ui
import org.json.JSONArray

internal suspend fun Daemon.providerSnapshot(cwd: String? = null): Json =
    rpc("get_providers_snapshot_request", json("cwd" to cwd))

internal suspend fun Daemon.agentUsageReports(agent: String, force: Boolean): List<Json> {
    require(agent.isNotBlank())
    return rpc("usage.list_reports.request", json("agentId" to agent, "forceRefresh" to force), 90000)
        .rows("reports")
}

internal suspend fun Daemon.providerDiagnostic(provider: String): String =
    rpc("provider_diagnostic_request", json("provider" to provider)).str("diagnostic")

internal suspend fun Daemon.inspectProvider(provider: String, refresh: Boolean): Json =
    rpc("provider.installation.inspect.request", json("provider" to provider, "refresh" to refresh))
        .obj("installation")

internal suspend fun Daemon.checkProviderUpdates(provider: String, refresh: Boolean): Json =
    rpc("provider.installation.check_updates.request", json("provider" to provider, "refresh" to refresh))
        .obj("updateCheck")

internal suspend fun Daemon.startProviderUpdate(provider: String): ProviderUpdate {
    val result = rpc("provider.installation.update.request", json("provider" to provider))
    return checkNotNull(ProviderUpdate.apply(null, result.obj("update"))) { ui("主机未确认更新") }
}

internal suspend fun Daemon.observeProviderUpdate(provider: String, render: (ProviderUpdate?) -> Unit) =
    providerUpdates.observe(provider, {
        rpc("provider.installation.update.subscribe.request", json("provider" to provider))
    }, this::release, render)

internal fun Json.canListProviderOptions() =
    obj("features").optBoolean("providerOptionControls") && workspaceAllows("daemon.read", hub = true)

// Controls depend on the target, not the live agent. Keep edits per configuration so that
// switching to another model cannot send a hidden toggle and switching back restores it.
// An empty object explicitly clears inherited profile or withdrawn-queue options.
private val optionFields = listOf("provider", "model", "modeId", "thinkingOptionId")
internal fun Json.optionKey() = JSONArray(optionFields.map { str(it) }).toString()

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

internal fun Json.checkedProviderControls(provider: String): Json {
    check(str("provider") == provider && optJSONArray("controls") != null) {
        ui("提供方选项响应不匹配")
    }
    return this
}

internal suspend fun Daemon.providerControls(query: Json): Json {
    val provider = query.getJSONObject("draftConfig").getString("provider")
    return rpc("provider.controls.list.request", query).checkedProviderControls(provider)
}
