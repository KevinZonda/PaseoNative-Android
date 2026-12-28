package com.kevinzonda.paseo.feature.workspace

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.problem
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.core.protocol.writeRequest
import com.kevinzonda.paseo.ui
import java.io.IOException
import org.json.JSONArray

internal class ProjectConfigFailure(val code: String) : IOException(
    when (code) {
        "project_not_found" -> ui("主机找不到此项目")
        "invalid_project_config" -> ui("项目的 paseo.json 格式无效，请在主机上修复")
        "stale_project_config" -> ui("主机上的配置已变更。请复制需要保留的修改，再重新加载。")
        "write_failed" -> ui("保存失败，请检查主机文件权限")
        else -> ui("无法读写项目配置")
    }
)

internal fun Json.ensureProjectConfigResult() {
    val code = obj("error").str("code")
    if (code in setOf("project_not_found", "invalid_project_config", "stale_project_config", "write_failed"))
        throw ProjectConfigFailure(code)
    problem()?.let { throw IOException(it) }
    check(optBoolean("ok") && has("config") && has("revision")) { ui("主机返回的配置不完整") }
}

private fun Json.commands(key: String) = when (val raw = opt(key)) {
    is JSONArray -> values(key).joinToString("\n")
    is String -> raw
    else -> ""
}

// Preserve untouched values verbatim, including arrays containing multiline shell commands.
private fun Json.applyCommands(key: String, text: String) {
    if (commands(key) == text) return
    val lines = text.lines().filter(String::isNotBlank)
    when {
        lines.isEmpty() -> remove(key)
        opt(key) is String -> put(key, text)
        opt(key) is JSONArray || lines.size > 1 -> put(key, JSONArray(lines))
        else -> put(key, lines.first())
    }
}

internal data class ScriptEntry(
    val name: String = "",
    private val original: Json = Json(),
    val command: String = original.commands("command"),
    val type: String = original.str("type"),
    val port: String = original.str("port"),
) {
    fun save(): Json = Json(original.toString()).apply {
        applyCommands("command", command)
        if (type != original.str("type")) put("type", type.trim().ifEmpty { null })
        if (port != original.str("port")) {
            val value = port.trim()
            put("port", value.toIntOrNull() ?: value.ifEmpty { null })
        }
    }
}

internal data class ProjectScripts(
    val setup: String,
    val teardown: String,
    val entries: List<ScriptEntry>,
) {
    companion object {
        fun from(config: Json): ProjectScripts {
            val worktree = config.obj("worktree")
            val scripts = config.obj("scripts")
            return ProjectScripts(
                worktree.commands("setup"),
                worktree.commands("teardown"),
                scripts.keys().asSequence().map { ScriptEntry(it, scripts.getJSONObject(it)) }.toList(),
            )
        }
    }

    val problem: String?
        get() = when {
            entries.any { it.name.isBlank() || it.command.isBlank() } -> ui("请填写脚本名称和命令")
            entries.map { it.name.trim() }.distinct().size != entries.size -> ui("脚本名称重复")
            else -> null
        }

    fun writeRequest(snapshot: Json): Json {
        snapshot.ensureProjectConfigResult()
        require(problem == null) { problem.orEmpty() }
        val config = Json(snapshot.obj("config").toString())
        val worktree = config.obj("worktree")
        worktree.applyCommands("setup", setup)
        worktree.applyCommands("teardown", teardown)
        config.put("worktree", worktree.takeIf { it.length() > 0 })
        val scripts = Json()
        entries.forEach { scripts.put(it.name.trim(), it.save()) }
        config.put("scripts", scripts.takeIf { it.length() > 0 })
        return json(
            "repoRoot" to snapshot.getString("repoRoot"),
            "config" to config,
            // For an absent file the daemon requires explicit null, not an absent field.
            "expectedRevision" to snapshot.get("revision"),
        )
    }
}
