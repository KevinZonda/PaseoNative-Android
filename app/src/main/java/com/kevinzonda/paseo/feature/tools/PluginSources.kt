package com.kevinzonda.paseo.feature.tools

import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.HostDirectory
import com.kevinzonda.paseo.core.protocol.PluginChange
import com.kevinzonda.paseo.core.protocol.installChange
import com.kevinzonda.paseo.core.protocol.pluginIdPattern
import com.kevinzonda.paseo.core.protocol.pluginTrust
import com.kevinzonda.paseo.core.protocol.redactPluginSecrets
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.uiLocale

private fun validPluginLine(value: String) =
    value.isNotBlank() && value.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }

internal fun validPluginSource(value: String): Boolean {
    if (!validPluginLine(value)) return false
    val source = if (value.startsWith("ssh://git@")) value.replaceFirst("ssh://git@", "ssh://") else value
    return redactPluginSecrets(source) == source
}

// Directory RPC uses path.resolve directly on the host. Unlike source.install it does not expand "~".
internal fun pluginDirectoryPath(raw: String): String? {
    if (!validPluginLine(raw)) return null
    val directory = HostDirectory.parse(raw) ?: return null
    return directory.path.takeUnless { directory.root == "~/" }
}

internal fun directoryInstall(path: String, manifest: Json, customId: String): PluginChange {
    val actual = pluginDirectoryPath(path)
    require(actual != null && actual == path)
    require(pluginIdPattern.matches(manifest.id)) { ui("插件清单中的 ID 无效") }
    val id = customId.ifBlank { manifest.id }
    require(pluginIdPattern.matches(id))
    val detail = listOf(pluginTrust, actual, ui("清单 ID {0}", manifest.id), ui("安装 ID {0}", id))
    return PluginChange(ui("安装"), detail.joinToString("\n"), "plugin.directory.install.request",
        json("path" to actual, "id" to id))
}

internal fun sourceInstall(source: String, customId: String, ref: String): PluginChange {
    require(validPluginSource(source) && (customId.isEmpty() || pluginIdPattern.matches(customId)))
    require(ref.isEmpty() || validPluginSource(ref))
    val extra = listOfNotNull(
        customId.takeIf(String::isNotBlank)?.let { ui("安装 ID {0}", it) },
        ref.takeIf(String::isNotBlank)?.let { "Git $it" },
    )
    val op = installChange(source, (listOf(source) + extra).joinToString("\n"))
    if (customId.isNotBlank()) op.fields.put("id", customId)
    if (ref.isNotBlank()) op.fields.put("ref", ref)
    return op
}

internal fun Json.listingText(key: String): String {
    val translations = obj(if (key == "readme") "overviewTranslations" else "translations")
    fun localized(language: String) =
        if (key == "readme") translations.str(language) else translations.obj(language).str(key)
    if (uiLocale.language == "en") return localized("en").ifBlank { str(key) }
    return localized("zh-CN").ifBlank { localized("zh").ifBlank { str(key) } }
}

internal fun Json.pluginVersion(): String =
    str("version", str("commit", str("currentRevision"))).let {
        if (it.matches(Regex("[0-9a-f]{40,64}"))) it.take(7) else it
    }

internal fun filterPlugins(plugins: List<Json>, query: String, category: String = ""): List<Json> {
    val needle = query.trim()
    return plugins.filter { p ->
        (category.isEmpty() || category in p.values("categories")) &&
            (needle.isEmpty() || listOf(
                p.id, p.str("name"), p.str("description"), p.listingText("name"),
                p.listingText("description"), p.obj("author").str("name"), p.obj("author").str("github"),
            ).any { it.contains(needle, ignoreCase = true) })
    }
}

internal val Json.pluginSourceKind: String
    get() = obj("installation").obj("identity").str("kind", if (isNull("npm")) str("source") else "npm")

internal fun pluginSourceDescription(item: Json): String {
    val installation = item.obj("installation")
    val identity = installation.obj("identity")
    val npm = item.obj("npm")
    val source = when (item.pluginSourceKind) {
        "npm" -> listOf(npm.str("packageName", identity.str("packageName")), npm.str("version", installation.pluginVersion()))
        "git" -> listOf(item.str("remote", identity.str("remote")), item.str("ref"),
            item.str("currentCommit", installation.str("currentRevision")), item.str("latestCommit").takeIf(String::isNotBlank)
                ?.let { ui("最新提交 {0}", it) }.orEmpty())
        else -> listOf(ui("本地目录，请在主机更新"))
    }
    val details = source + listOf(
        identity.str("pluginPath").takeUnless { it == "." }.orEmpty(), item.str("path"), identity.obj("registry").id,
        if (!item.isNull("commitsBehind")) ui("落后 {0} 个提交", item.optInt("commitsBehind")) else "",
        when (item.opt("updateAvailable")) {
            true -> ui("有可用更新")
            false -> ui("已是最新")
            else -> ""
        },
    )
    return redactPluginSecrets(details.filter(String::isNotBlank).joinToString("\n"))
}

internal fun pluginPreviewRequest(id: String, kind: String, ref: String): Json {
    require(pluginIdPattern.matches(id) && (kind == "git" || kind == "npm"))
    val fields = json("pluginId" to id)
    if (ref.isNotEmpty()) {
        require(validPluginSource(ref))
        fields.put("target", json("kind" to kind, (if (kind == "git") "ref" else "version") to ref))
    }
    return fields
}
