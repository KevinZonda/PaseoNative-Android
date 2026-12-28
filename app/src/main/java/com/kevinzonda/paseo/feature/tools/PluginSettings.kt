package com.kevinzonda.paseo.feature.tools

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.PluginSettingsApi
import com.kevinzonda.paseo.core.protocol.incrementPluginCounter
import com.kevinzonda.paseo.core.protocol.pluginSettings
import com.kevinzonda.paseo.core.protocol.settingsIdPattern
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONTokener

internal fun pluginJsonValue(input: String): Any {
    val reader = JSONTokener(input)
    val parsed = reader.nextValue()
    require(reader.nextClean() == '\u0000')
    return parsed
}

private fun jsonEditorText(value: Any): String = when (value) {
    is String -> Json.quote(value)
    is Json -> value.toString(2)
    is JSONArray -> value.toString(2)
    else -> value.toString()
}

@Composable
internal fun PluginSettings(m: PaseoModel, pluginId: String) {
    val client = m.daemon ?: return
    val scope = rememberCoroutineScope()
    var id by remember {
        mutableStateOf(when (pluginId) {
            "settings-example" -> "display"
            "cloudflared-tunnel" -> "cloudflared"
            else -> ""
        })
    }
    var response by remember { mutableStateOf<Json?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    var save by remember { mutableStateOf<Any?>(null) }
    fun runSettings(action: suspend PluginSettingsApi.() -> Json) {
        if (busy || m.daemon !== client || !settingsIdPattern.matches(id)) return
        val api = client.pluginSettings(pluginId, id)
        message = ""
        busy = true
        scope.launch {
            try {
                val result = api.action()
                response = result
                message = when (result.str("status")) {
                    "invalid" -> result.str("error", ui("配置无效，可以恢复默认值"))
                    "saved" -> ui("已保存主机设置")
                    else -> ""
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: ui("无法访问此设置，请检查 ID 和插件兼容性")
            } finally {
                busy = false
            }
        }
    }
    Hint(ui("使用插件说明中的主机设置 ID（defineSettings 的 id）。设置可能包含敏感数据，请在私密环境操作。"))
    if (busy) Text(ui("正在访问主机设置…"))
    Field(id, ui("主机设置 ID")) {
        if (busy) return@Field
        id = it.trim()
        response = null
        message = ""
    }
    if (id.isNotBlank() && !settingsIdPattern.matches(id)) Hint(ui("请用小写字母开头，只含小写字母、数字、短横线或下划线。"))
    LinkButton({ runSettings { read() } }, enabled = !busy && settingsIdPattern.matches(id)) {
        Text(if (response == null) ui("读取设置") else ui("重新读取并放弃草稿"))
    }
    if (message.isNotEmpty()) Text(message, color = accent)
    val state = response ?: return
    val revision = state.getString("revision")
    if (state.str("status") != "invalid") key(state) {
        SettingsFields(pluginId, id, state.get("values"), busy) { save = it }
    }
    LinkButton({ reset = true }, enabled = !busy) { Text(ui("恢复默认值")) }
    if (reset || save != null) {
        val values = save
        val label = if (values == null) ui("恢复默认设置") else ui("保存设置")
        Confirm(ui("{0}？", label), ui("{0}  {1} / {2}\n将修改此主机所有客户端共享的设置。", m.active?.name, pluginId, id),
            { reset = false; save = null }, label) {
            runSettings { if (values == null) reset(revision) else write(revision, values) }
        }
    }
}

@Composable
private fun SettingsFields(pluginId: String, id: String, values: Any, busy: Boolean, save: (Any) -> Unit) {
    if (values is Json && pluginId == "settings-example" && id == "display") {
        var title by remember { mutableStateOf(values.str("title")) }
        var group by remember { mutableStateOf(values.str("groupBy")) }
        var metadata by remember { mutableStateOf(values.optBoolean("showMetadata")) }
        Field(title, ui("监视器标题（1 至 40 字）")) { if (!busy) title = it }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            for ((key, label) in listOf("project" to ui("项目"), "workspace" to ui("工作区"), "none" to ui("不分组"))) {
                LinkButton({ group = key }, enabled = !busy) { if (key == group) Tag(label) else Text(label) }
            }
        }
        Line(I.Settings, ui("显示元数据"), end = { Toggle(ui("显示元数据"), metadata) { if (!busy) metadata = it } })
        Cta(ui("保存显示设置"), !busy && title.trim().length in 1..40) {
            save(Json(values.toString()).put("title", title.trim()).put("groupBy", group).put("showMetadata", metadata))
        }
    } else if (values is Json && pluginId == "cloudflared-tunnel" && id == "cloudflared") {
        var path by remember { mutableStateOf(values.str("binaryPath")) }
        Field(path, ui("主机上的 cloudflared 路径，留空使用默认值")) { if (!busy) path = it }
        Cta(ui("保存路径"), !busy) { save(Json(values.toString()).put("binaryPath", path.trim().ifEmpty { null })) }
    } else {
        var text by remember { mutableStateOf(jsonEditorText(values)) }
        var error by remember { mutableStateOf("") }
        Field(text, ui("设置值（JSON）"), multi = true) {
            if (!busy) {
                text = it
                error = ""
            }
        }
        if (error.isNotBlank()) Hint(error)
        Cta(ui("保存设置"), !busy && text.isNotBlank()) {
            try {
                save(pluginJsonValue(text))
            } catch (_: Exception) {
                error = ui("请输入完整的 JSON 设置值")
            }
        }
    }
}

@Composable
internal fun PluginCounter(m: PaseoModel, id: String) {
    val client = m.daemon ?: return
    val scope = rememberCoroutineScope()
    var value by remember { mutableIntStateOf(0) }
    var detail by remember { mutableStateOf(ui("调用当前主机上的 increment 方法")) }
    var busy by remember { mutableStateOf(false) }
    Hint(detail)
    Cta(ui("插件计数器 {0}  +1", value), !busy) {
        if (busy || m.daemon !== client) return@Cta
        busy = true
        scope.launch {
            try {
                val result = client.incrementPluginCounter(id, value)
                value = result.getInt("value")
                detail = result.str("handledBy")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                detail = e.message ?: ui("此插件不支持计数器")
            } finally {
                busy = false
            }
        }
    }
}
