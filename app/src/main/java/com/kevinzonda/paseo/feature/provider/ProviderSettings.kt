package com.kevinzonda.paseo.feature.provider

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.SelectRow
import com.kevinzonda.paseo.busy
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.providerSnapshot
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.host.AgentSettingsWriter
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import org.json.JSONArray
import org.json.JSONObject

private val providerKey = Regex("[a-z][a-z0-9-]*")

@Composable
internal fun ProviderList(writer: AgentSettingsWriter, reload: () -> Unit) {
    var editing by remember { mutableStateOf<Json?>(null) }
    var creating by remember { mutableStateOf(false) }
    val entry = editing
    if (creating) {
        CreateProvider(writer, "acp") { creating = false }
        return
    }
    if (entry != null) {
        ProviderEditor(writer, entry) { editing = null }
        return
    }
    if (writer.writable && writer.features.optBoolean("providerInstances"))
        Line(I.Add, ui("添加自定义 ACP 命令")) { creating = true }
    val ids = writer.entries.map { it.str("provider") }.filter { providerKey.matches(it) }
    writer.entries.forEach { item ->
        val id = item.str("provider")
        val label = item.str("label", id)
        val enabled = item.optBoolean("enabled", true)
        Line(I.AutoAwesome, label, if (enabled) item.str("error", item.providerStatusLabel()) else ui("已停用"),
            end = {
                if (writer.writable && writer.features.optBoolean("providerOrder") && ids.indexOf(id) > 0) {
                    Action(I.ArrowUpward, ui("上移 {0}", label)) {
                        val next = ids.toMutableList()
                        val index = next.indexOf(id)
                        next.add(index - 1, next.removeAt(index))
                        writer.save { latest ->
                            val providers = Json()
                            next.forEachIndexed { i, key ->
                                val old = writer.config.obj("providers").optJSONObject(key)
                                latest.providerPatch(key, old, Json())
                                providers.put(key, json("order" to i))
                            }
                            json("providers" to providers)
                        }
                    }
                }
                if (writer.writable && id in ids)
                    Toggle(label, enabled) { value ->
                        writer.save { latest ->
                            latest.providerPatch(id, writer.config.obj("providers").optJSONObject(id),
                                json("enabled" to value))
                        }
                    }
            }) { editing = item }
    }
    ProviderListActions(writer, reload)
}

@Composable
private fun CreateProvider(writer: AgentSettingsWriter, base: String, unsavedProvider: String? = null, back: () -> Unit) {
    var label by remember { mutableStateOf("") }
    var command by remember { mutableStateOf("") }
    var confirmDiscard by remember { mutableStateOf(false) }
    val acp = base == "acp"
    fun create() {
        val changes = json("label" to label.trim(), "extends" to base)
        if (acp) changes.put("command", JSONArray(command.lines().filter { it.isNotBlank() }))
        writer.save { latest ->
            val id = "custom-" + uuid()
            val entries = writer.client.providerSnapshot().rows("entries")
            check(entries.none { it.str("provider") == id }) { ui("提供方标识已存在") }
            latest.providerPatch(id, null, changes)
        }
    }
    Line(I.ArrowBack, ui("返回"), click = back.takeUnless { writer.busy })
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Field(label, ui("新提供方名称")) { label = it }
        if (acp) {
            Hint(ui("主机将使用此命令启动提供方。请仅填写可信程序，第一行填写可执行文件，之后每行一个参数。"))
            Field(command, ui("启动命令"), multi = true) { command = it }
        } else Hint(ui("使用 {0} 创建独立实例，保存后可单独配置。", base))
        Cta(ui("添加提供方"), !writer.busy && label.isNotBlank() && (!acp || command.isNotBlank())) {
            if (unsavedProvider != null) confirmDiscard = true else create()
        }
    }
    if (confirmDiscard && unsavedProvider != null) Confirm(
        ui("放弃未保存的修改？"), ui("创建实例后将放弃「{0}」的未保存修改。可先返回保存提供方。", unsavedProvider),
        { confirmDiscard = false }, ui("添加提供方"), dangerous = true,
    ) { create() }
}

@Composable
private fun ProviderEditor(writer: AgentSettingsWriter, entry: Json, back: () -> Unit) {
    val id = entry.str("provider")
    val original = writer.config.obj("providers").optJSONObject(id)
    val base = entry.str("extends", original?.str("extends", id) ?: id)
    val label = entry.str("label", id)
    var edits by remember { mutableStateOf(Json()) }
    var secrets by remember { mutableStateOf(Json()) }
    var deleting by remember { mutableStateOf(false) }
    var models by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    if (creating) {
        // Keep the original editor and its in-memory secrets alive until the new instance is saved.
        CreateProvider(writer, base, label.takeIf { edits.length() > 0 || secrets.length() > 0 }) { creating = false }
        return
    }
    fun edit(key: String, value: Any?) { edits = edits.withSetting(key, value) }
    Line(I.ArrowBack, ui("全部提供方"), click = back)
    Line(I.AutoAwesome, label, id + "  " + entry.providerStatusLabel())
    if (entry.str("error").isNotBlank()) Text(entry.str("error"), Modifier.padding(16.dp), color = palette.error)
    ProviderActions(writer.m, writer.client, entry, writer)
    if (!writer.writable || !providerKey.matches(id)) return
    val instance = entry.obj("instanceSettings")
    val settings = edits.optJSONObject("instanceSettings") ?: original?.optJSONObject("instanceSettings")
        ?: instance.obj("values")
    val shown = if (edits.has("shownModels")) edits.values("shownModels") else entry.values("shownModels")
    val visible = visibleProviderFields(instance.rows("fields"), settings)
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PanelSection(ui("基本信息"), inset = 0.dp)
        Field(edits.optString("label", label), ui("显示名称")) { edit("label", it) }
        Field(edits.optString("description", entry.str("description")), ui("提供方说明"), multi = true) {
            edit("description", it)
        }
        if (base == "acp" && original?.has("command") == true) {
            Hint(ui("启动命令的首行填写主机上的可执行文件，之后每行填写一个参数"))
            val command = if (edits.has("command")) edits else original
            Field(command.values("command").joinToString("\n"), ui("启动命令"), multi = true) {
                edit("command", JSONArray(it.lines()))
            }
        }
    }
    if (visible.isNotEmpty()) {
        PanelSection(ui("实例设置"))
        visible.forEach { field ->
            key(field.str("key")) {
                ProviderField(field, settings, secrets, instance, { name, value ->
                    edit("instanceSettings", settings.withSetting(name, value))
                }) { name, value -> secrets = secrets.withSetting(name, value) }
            }
        }
    }
    val env = edits.optJSONObject("env") ?: original?.obj("env") ?: Json()
    EnvironmentSettings(env) { edit("env", it) }
    if (writer.features.optBoolean("providerShownModels") && entry.orderedModels().isNotEmpty()) {
        Line(I.Memory, ui("优先显示的模型"), if (shown.isEmpty()) ui("按默认顺序") else shown.joinToString(ui("、"))) {
            models = true
        }
        if (models) Sheet(ui("优先显示的模型"), { models = false }) {
            entry.orderedModels().forEach { model ->
                val name = model.str("label", model.id)
                Line(I.Memory, name, model.id, end = {
                    Toggle(name, model.id in shown) {
                        edit("shownModels", JSONArray(if (it) shown + model.id else shown - model.id))
                    }
                })
            }
            Cta(ui("完成"), modifier = Modifier.padding(16.dp)) { models = false }
        }
    }
    val activeSecrets = Json()
    visible.filter { it.str("type") == "secret" }.forEach { field ->
        val name = field.str("key")
        if (secrets.has(name)) activeSecrets.put(name, secrets.get(name))
    }
    val hasSecrets = activeSecrets.length() > 0
    val valid = edits.optString("label", label).isNotBlank() &&
        edits.values("command").none { it.isBlank() } &&
        visible.none { settings.obj(it.str("key")).let { dir -> dir.str("mode") == "custom" && dir.str("path").isBlank() } }
    Cta(ui("保存提供方"), !writer.busy && valid && (edits.length() > 0 || hasSecrets), Modifier.padding(16.dp)) {
        val secretRequest = if (hasSecrets) json("provider" to id, "secrets" to activeSecrets) else null
        val changes = edits
        writer.save(secretRequest) { latest ->
            val patch = latest.providerPatch(id, original, changes)
            if (changes.length() > 0) patch else Json()
        }
    }
    if (base != "acp" && writer.features.optBoolean("providerInstances"))
        Line(I.ContentCopy, ui("创建独立实例"), click = if (writer.busy) null else ({ creating = true }))
    if (writer.features.optBoolean("providerRemoval") && entry.str("source") == "custom" &&
        original?.str("extends").orEmpty().isNotBlank()) {
        Line(I.DeleteOutline, ui("移除提供方"), color = palette.error) { deleting = true }
        if (deleting) Confirm(ui("移除「{0}」？", label), ui("将删除此主机上的实例及其托管目录和密钥。依赖它的配置将不可用。"),
            { deleting = false }, ui("移除")) {
            writer.save { latest ->
                latest.providerPatch(id, original, Json())
                json("removeProviders" to JSONArray(listOf(id)))
            }
        }
    }
}

@Composable
private fun EnvironmentSettings(env: Json, change: (Json) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    PanelSection(ui("环境变量"))
    PanelHint(ui("环境变量写入主机的配置文件，值在这里隐藏。"))
    env.keys().asSequence().toList().sorted().forEach { name ->
        Line(I.Tune, name, end = { Action(I.DeleteOutline, ui("移除 {0}", name)) { change(env.withSetting(name, null)) } })
        Field(env.optString(name), ui("变量值"), Modifier.padding(horizontal = 16.dp), secret = true) {
            change(env.withSetting(name, it))
        }
    }
    Line(I.Add, ui("添加变量")) { adding = true }
    if (adding) {
        var name by remember { mutableStateOf("") }
        var value by remember { mutableStateOf("") }
        Sheet(ui("添加环境变量"), { adding = false }) {
            Field(name, ui("变量名"), Modifier.padding(12.dp)) { name = it }
            Field(value, ui("变量值"), Modifier.padding(12.dp), secret = true) { value = it }
            Cta(ui("添加"), name.isNotBlank() && '=' !in name && !env.has(name.trim()), Modifier.padding(12.dp)) {
                change(env.withSetting(name.trim(), value))
                adding = false
            }
        }
    }
}

@Composable
private fun ProviderField(field: Json, values: Json, secrets: Json, snapshot: Json,
    edit: (String, Any?) -> Unit, secret: (String, Any?) -> Unit) {
    val name = field.str("key")
    val label = field.str("label", name)
    val type = field.str("type")
    // SettingControl owns its row inset. Text inputs and their labels share a padded column.
    if (type == "toggle" || type == "select") {
        SettingControl(field, values.opt(name)) { edit(name, it) }
        return
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (type) {
            "text" -> {
                Hint(label)
                Field(values.optString(name), field.str("placeholder", label)) { edit(name, it.ifEmpty { null }) }
            }
            "secret" -> {
                val stored = snapshot.obj("secretStatus").optBoolean(name)
                val clear = secrets.has(name) && secrets.isNull(name)
                Hint(label + if (clear) ui("（保存后清除）") else if (stored) ui("（已设置）") else ui("（未设置）"))
                Field(secrets.str(name), ui("留空保持原值"), secret = true) { secret(name, it.ifEmpty { null }) }
                if (stored) LinkButton(onClick = { secret(name, if (clear) null else JSONObject.NULL) }) {
                    Text(if (clear) ui("撤销清除") else ui("清除密钥"))
                }
            }
            "directory" -> {
                val dir = values.obj(name)
                val modes = listOf("", "managed", "custom")
                SelectRow(label, listOf(ui("默认"), ui("托管"), ui("自定义")), modes.indexOf(dir.str("mode")), inset = 0.dp) {
                    edit(name, modes[it].takeIf(String::isNotEmpty)?.let { mode -> json("mode" to mode) })
                }
                if (dir.str("mode") == "custom")
                    Field(dir.optString("path"), ui("主机上的目录")) { edit(name, dir.withSetting("path", it)) }
                if (dir.str("mode") == "managed") Hint(snapshot.str("managedDirPath"))
            }
        }
    }
}
