package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.CancellationException

private suspend fun Daemon.pluginRead(type: String, fields: Json = Json()): Json =
    try {
        rpc(type, fields, timeout = 120000)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        error(redactPluginSecrets(e.message ?: ui("加载失败")))
    }

internal suspend fun Daemon.installedPlugins(): List<Json> = pluginRead("plugin.list.request").rows("plugins")

internal suspend fun Daemon.pluginRegistry(): Json =
    pluginRead("plugin.registry.list.request").getJSONObject("index")

internal suspend fun Daemon.registryPlugin(id: String): Json =
    pluginRead("plugin.registry.get.request", json("id" to id)).getJSONObject("plugin").also {
        require(it.id == id && it.id.isNotBlank()) { ui("目录条目不匹配") }
    }

internal suspend fun Daemon.pluginLogs(id: String): List<Json> =
    pluginRead("plugin.logs.get.request", json("pluginId" to id)).also {
        check(it.str("pluginId") == id) { ui("日志与当前插件不匹配") }
    }.rows("entries").takeLast(100)

internal suspend fun Daemon.inspectPluginDirectory(path: String): Json =
    pluginRead("plugin.directory.inspect.request", json("path" to path)).also {
        check(pluginIdPattern.matches(it.id)) { ui("插件清单中的 ID 无效") }
    }

internal suspend fun Daemon.pluginCatalog(): List<Json> =
    pluginCatalogSummary(pluginRead("plugin.catalog.get.request")).rows("plugins")

internal suspend fun Daemon.pluginSourceStatus(id: String): Json =
    pluginRead("plugin.source.status.request", json("pluginId" to id)).singlePlugin(id)

internal suspend fun Daemon.previewPluginUpdates(): List<Json> =
    pluginRead("plugin.source.update.preview.request").rows("plugins").sortedBy { it.str("outcome") != "update" }

internal suspend fun Daemon.previewPluginUpdate(id: String, fields: Json): Json =
    pluginRead("plugin.source.update.preview.request", fields).singlePlugin(id)

internal suspend fun Daemon.pluginSwitch(): Boolean = readHostSettings().optBoolean("pluginsEnabled")

internal fun pluginSwitchChange(enabled: Boolean) = PluginChange(
    if (enabled) ui("开启主机插件") else ui("关闭主机插件"),
    if (enabled) pluginTrust else ui("主机上的插件将停止运行。"),
    "set_daemon_config_request", json("config" to json("pluginsEnabled" to enabled))
)

internal enum class PluginAction(private val operation: String) {
    Enable("enable"), Disable("disable"), Reload("reload"), Required("set_required"), Remove("remove");

    fun change(plugin: Json, label: String, note: String): PluginChange {
        val id = plugin.id
        val fields = json("pluginId" to id)
        if (this == Required) fields.put("required", !plugin.optBoolean("required"))
        return PluginChange(label, "$id\n$note", "plugin.$operation.request", fields)
    }
}

internal suspend fun Daemon.applyPluginChange(change: PluginChange): String =
    change.result(rpc(change.type, change.fields, timeout = 300000))

internal fun Daemon.pluginSettings(pluginId: String, settingsId: String) =
    PluginSettingsApi(pluginId, settingsId) { type, fields -> rpc(type, fields) }

internal class PluginInvocation(val pluginId: String, val method: String, val input: Any) {
    // Keep ByteArray intact so the socket can choose the binary framing path.
    fun fields() = json("pluginId" to pluginId, "method" to method, "input" to input)
}

internal suspend fun Daemon.invokePlugin(call: PluginInvocation): Any =
    rpc("plugin.rpc.invoke.request", call.fields()).get("output")

internal suspend fun Daemon.incrementPluginCounter(id: String, value: Int): Json =
    invokePlugin(PluginInvocation(id, "increment", json("value" to value))) as Json
