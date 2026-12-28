package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import org.json.JSONArray

internal val pluginIdPattern = Regex("[a-z][a-z0-9-]*")
private val urlCredentials = Regex("""(?i)([a-z][a-z0-9+.-]{0,20}://)[^/\s]+@""")
private val urlQuery = Regex("""(?i)([a-z][a-z0-9+.-]{0,20}://[^\s?#]+)[?#][^\s]*""")
private val secrets = Regex("""(?i)\b(authorization|(?:access[_-]?)?token|api[_-]?key|password|secret)["']?\s*[:=]\s*(?:["'][^"'\r\n]*["']|(?:(?:bearer|basic)\s+)?[^\s,;]+)""")

internal fun redactPluginSecrets(text: String): String {
    val remote = urlCredentials.replace(text) { it.groupValues[1] + "…@" }
    val safe = urlQuery.replace(remote) { it.groupValues[1] + "?…" }
    return secrets.replace(safe) { it.groupValues[1] + "=…" }
}

internal class PluginAccess(info: Json) {
    private val features = info.obj("features")
    val manage = info.isNull("permissions") || "daemon.manage" in info.values("permissions")
    val read = info.isNull("permissions") || "daemon.read" in info.values("permissions")
    val browseFolders = info.isNull("permissions") || "workspace.read" in info.values("permissions")
    val installDirectory get() = manage && supports("pluginManagement")
    val installSource get() = installDirectory && supports("pluginSourceInstallation")
    val catalog get() = (read || manage) && supports("plugins")
    val sourceStatus get() = manage && (supports("pluginGitManagement") || supports("pluginSourceUpdates"))
    fun supports(key: String) = features.optBoolean(key)
}

internal val Json.listingId: String
    get() = obj("installation").obj("identity").obj("registry").id

// Never cache, render or execute clientBundle. A catalog response may include executable JS.
internal fun pluginCatalogSummary(reply: Json): Json {
    val rows = JSONArray()
    reply.rows("plugins").forEach { item ->
        if (!pluginIdPattern.matches(item.id)) return@forEach
        val hash = item.str("clientBundleHash").takeIf { it.matches(Regex("[0-9a-fA-F]{64}")) }
        val requirements = item.obj("requirements")
        rows.put(json("id" to item.id, "hash" to hash, "paseo" to requirements.str("paseo", "—"),
            "app" to requirements.str("app", "—")))
    }
    return json("plugins" to rows)
}

internal fun Json.singlePlugin(id: String): Json {
    val item = rows("plugins").singleOrNull()
    check(item != null && item.id == id && pluginIdPattern.matches(id)) { ui("主机返回了其他插件") }
    return item
}

internal data class PluginChange(val label: String, val detail: String, val type: String, val fields: Json) {
    val installs get() = type.endsWith(".install.request")

    fun result(reply: Json): String {
        val plugin = when (type) {
            "plugin.remove.request" -> return ui("已卸载 {0}", fields.str("pluginId"))
            "set_daemon_config_request" -> {
                check(reply.getJSONObject("config").getBoolean("pluginsEnabled") ==
                    fields.obj("config").getBoolean("pluginsEnabled")) { ui("主机未应用此配置") }
                return ui("已更新主机插件开关")
            }
            "plugin.source.update.apply.request" -> {
                val id = fields.rows("proposals").single().id
                val row = reply.rows("plugins").singleOrNull { it.id == id }
                check(row != null && row.str("outcome") == "updated" && row.obj("plugin").id == id) {
                    row?.str("error", ui("更新失败，请重新检查版本")) ?: ui("主机没有返回此插件的更新结果")
                }
                if (row.str("warning").isNotBlank()) return ui("{0} 已更新，{1}", id, row.str("warning"))
                row.obj("plugin")
            }
            else -> reply.getJSONObject("plugin")
        }
        check(plugin.id.isNotEmpty() && plugin.id == fields.str("pluginId", fields.str("id", plugin.id))) { ui("主机返回了其他插件") }
        return if (plugin.str("status") == "failed") {
            ui("{0} 启动失败，{1}", plugin.id, plugin.str("error", ui("请检查日志")))
        } else ui("已{0} {1}", label, plugin.str("name", plugin.id))
    }
}

internal val pluginTrust get() = ui("插件能在主机上运行代码并访问主机数据。请仅使用可信来源。")

internal fun installChange(source: String, description: String = source) = PluginChange(
    ui("安装"), "$pluginTrust\n${redactPluginSecrets(description)}", "plugin.source.install.request", json("source" to source)
)

// Preserve the full host proposal for the server-side installation/revision comparison.
internal fun pluginUpdate(preview: Json): PluginChange? {
    val proposal = preview.optJSONObject("proposal") ?: return null
    val target = proposal.obj("target")
    val revision = when (target.str("kind")) {
        "git" -> target.str("commit")
        "npm" -> target.str("version")
        else -> return null
    }
    val from = proposal.obj("expected").str("revision")
    if (preview.str("outcome") != "update" || preview.id.isBlank() || preview.id != proposal.id ||
        revision.isBlank() || from.isBlank() || proposal.obj("expected").obj("identity").str("kind") != target.str("kind") ||
        (target.str("kind") == "git" && !Regex("[0-9a-f]{40,64}").matches(revision)) ||
        (target.str("kind") == "npm" && (target.str("resolved").isBlank() || target.str("integrity").isBlank()))) return null
    return PluginChange(
        ui("更新"), "$pluginTrust\n${preview.id}\n$from → $revision", "plugin.source.update.apply.request",
        json("proposals" to JSONArray().put(proposal))
    )
}

internal val settingsIdPattern = Regex("[a-z][a-z0-9_-]*")

// Only the host-scoped SDK settings contract is available without evaluating a client bundle.
internal class PluginSettingsApi(
    private val pluginId: String,
    private val settingsId: String,
    private val rpc: suspend (String, Json) -> Json,
) {
    init { require(settingsIdPattern.matches(settingsId)) }
    suspend fun read() = invoke("read", json())
    suspend fun reset(revision: String) = invoke("reset", json("revision" to revision))
    suspend fun write(revision: String, values: Any) =
        invoke("write", json("revision" to revision, "values" to values))

    private suspend fun invoke(action: String, input: Json): Json {
        val output = rpc(
            "plugin.rpc.invoke.request",
            PluginInvocation(pluginId, "settings.$settingsId.$action", input).fields()
        ).getJSONObject("output")
        val status = output.str("status")
        if (status == "conflict") error(ui("设置已被他人更改，请重新读取后再编辑。{0}", output.str("error")))
        check(output.opt("revision") is String &&
            (if (action == "read") status in listOf("ready", "invalid") else status == "saved") &&
            (status == "invalid" || output.has("values"))) {
            output.str("error", ui("此插件不支持标准主机设置"))
        }
        return output
    }
}
