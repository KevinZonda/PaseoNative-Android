package com.kevinzonda.paseo

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.json.JSONArray

private val profileIcons by lazy {
    mapOf(
        "code" to I.Code, "terminal" to I.Terminal, "bug" to I.BugReport, "wrench" to I.Build,
        "flask" to I.Science, "search" to I.Search, "eye" to I.Visibility, "palette" to I.Palette,
        "pencil" to I.Edit, "fileText" to I.Description, "book" to I.Book, "rocket" to I.RocketLaunch,
        "server" to I.Dns, "cpu" to I.Memory, "cloud" to I.Cloud, "globe" to I.Public,
        "gitBranch" to I.ForkRight, "layers" to I.Layers, "compass" to I.Explore,
        "brain" to I.Psychology, "sparkles" to I.AutoAwesome, "shield" to I.Shield,
    )
}

private val profileColors = mapOf(
    "violet" to (0xff6d49b5 to 0xffa392d5), "sky" to (0xff3d6985 to 0xff6aa6ce),
    "emerald" to (0xff3e6e5d to 0xff6cae96), "orange" to (0xff845838 to 0xffcc8f64),
    "pink" to (0xff974168 to 0xffd87da3), "indigo" to (0xff5251c2 to 0xff9299d5),
    "teal" to (0xff3e6d6c to 0xff6cacab), "red" to (0xff9c4243 to 0xffd88381),
    "amber" to (0xff716239 to 0xffb29d64), "blue" to (0xff39649e to 0xff7ba1d5),
)

internal fun Json.profileIcon() = profileIcons[str("icon")] ?: I.Tune

@Composable
internal fun Json.profileColor(): Color {
    val colors = profileColors[str("color")] ?: return ink
    return Color(if (LocalDark.current) colors.second else colors.first)
}

@Composable
private fun ProfileAppearance(profile: Json, update: (Json) -> Unit) {
    var menu by remember { mutableStateOf("") }
    Line(profile.profileIcon(), ui("图标"), profile.str("icon", ui("默认")), color = profile.profileColor()) { menu = "icon" }
    Line(I.Palette, ui("颜色"), profile.str("color", ui("默认")), color = profile.profileColor()) { menu = "color" }
    if (menu.isNotEmpty()) Sheet(if (menu == "icon") ui("图标") else ui("颜色"), { menu = "" }) {
        val keys = if (menu == "icon") profileIcons.keys else profileColors.keys
        (listOf("") + keys).forEach { key ->
            val next = profile.withSetting(menu, key.ifBlank { null })
            Line(next.profileIcon(), key.ifBlank { ui("默认") }, color = next.profileColor()) {
                update(next)
                menu = ""
            }
        }
    }
}

@Composable
internal fun SettingsChoice(
    label: String,
    current: String,
    items: List<Json>,
    key: String = "id",
    default: String? = null,
    choose: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val selected = items.find { it.str(key) == current }
    Line(I.Tune, label, selected?.str("label", current) ?: current.ifBlank { default ?: ui("请选择") }) {
        open = true
    }
    if (open) {
        val options = items.map { it.withSetting("id", it.str(key)) }
        val first = default?.let { listOf(json("id" to "", "label" to it)) }.orEmpty()
        Options(label, first + options, current, { open = false }, choose)
    }
}

@Composable
private fun LaunchChoices(
    entries: List<Json>,
    value: Json,
    mode: Boolean,
    change: (Json) -> Unit,
) {
    val provider = value.str("provider")
    val entry = entries.find { it.str("provider") == provider }
    SettingsChoice(ui("提供方"), provider, entries.filter { it.optBoolean("enabled", true) }, "provider") {
        change(value.changeProfileProvider(it))
    }
    if (provider.isBlank()) return
    val models = entry?.orderedModels().orEmpty()
    val model = value.str("model")
    val selected = if (model.isBlank()) models.find { it.optBoolean("isDefault") }
        else findComposerModel(models, model)
    SettingsChoice(ui("模型"), model, models, default = ui("提供方默认")) {
        if (it != model) change(value.withSetting("model", it.ifBlank { null }).apply {
            remove("thinkingOptionId")
        })
    }
    val thinking = selected?.rows("thinkingOptions").orEmpty()
    if (thinking.isNotEmpty() || value.has("thinkingOptionId"))
        SettingsChoice(ui("思考强度"), value.str("thinkingOptionId"), thinking, default = ui("模型默认")) {
            change(value.withSetting("thinkingOptionId", it.ifBlank { null }))
        }
    if (mode) SettingsChoice(ui("权限模式"), value.str("modeId"), entry?.rows("modes").orEmpty(),
        default = ui("提供方默认")) { change(value.withSetting("modeId", it.ifBlank { null })) }
}

@Composable
internal fun SettingControl(field: Json, current: Any?, change: (Any) -> Unit) {
    val label = field.str("label", field.str("key"))
    val default = field.opt("defaultValue") ?: field.opt("default")
    when (field.str("type")) {
        "toggle" -> Line(I.Tune, label, field.str("description"), end = {
            Toggle(label, (current ?: default) == true, change)
        })
        "select" -> SettingsChoice(label, (current ?: default)?.toString().orEmpty(),
            field.rows("choices").ifEmpty { field.rows("options") }, key = "value", choose = change)
    }
}

@Composable
internal fun ProfileEditor(writer: AgentSettingsWriter, original: Json?, back: () -> Unit) {
    var profile by remember { mutableStateOf(original ?: json("id" to uuid())) }
    var deleting by remember { mutableStateOf(false) }
    val name = profile.optString("name")
    val provider = profile.str("provider")
    Line(I.ArrowBack, ui("全部配置"), click = back)
    if (!writer.writable) {
        Line(I.Tune, name, provider)
        Text(profile.str("systemPrompt"), Modifier.padding(16.dp))
        return
    }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Field(name, ui("配置名称")) { profile = profile.withSetting("name", it) }
        Field(profile.optString("notes"), ui("备注（可供其他智能体查看）"), multi = true) {
            profile = profile.withSetting("notes", it.ifEmpty { null })
        }
        Field(profile.optString("systemPrompt"), ui("系统提示词（仅用于新会话）"), multi = true) {
            profile = profile.withSetting("systemPrompt", it.ifEmpty { null })
        }
    }
    LaunchChoices(writer.entries, profile, true) { profile = it }
    ProfileAppearance(profile) { profile = it }
    if (provider.isNotBlank() && writer.features.optBoolean("providerOptionControls")) {
        val draft = profile.profileLaunch().put("cwd", "~").apply { remove("systemPrompt") }
        Request(writer.m, writer.client, draft.toString(), load = { c ->
            c.rpc("provider.controls.list.request", json("draftConfig" to draft))
        }) { response ->
            response.rows("controls").forEach { control ->
                val key = control.str("key")
                val options = profile.profileOptions()
                SettingControl(control, options.opt(key) ?: response.obj("options").opt(key)) {
                    profile = profile.withSetting("options", options.withSetting(key, it)).apply {
                        remove("featureValues")
                    }
                }
            }
        }
    }
    if (profile.profileOptions().length() > 0) Line(I.Refresh, ui("恢复提供方默认选项")) {
        profile = profile.withSetting("options", Json()).apply { remove("featureValues") }
    }
    val valid = !writer.busy && name.isNotBlank() && provider.isNotBlank()
    val value = profile.profileForSave()
    Cta(ui("保存配置"), valid, Modifier.padding(16.dp)) { writer.save { profilePatch(it, original, value) } }
    if (original != null) {
        if (valid) Line(I.ContentCopy, ui("另存为副本")) {
            val copy = value.withSetting("id", uuid()).put("name", name.trim() + " 副本")
            writer.save { profilePatch(it, null, copy) }
        }
        Line(I.DeleteOutline, ui("删除配置"), color = palette.error) { deleting = true }
        if (deleting) Confirm(ui("删除配置？"), ui("从这台主机删除「{0}」，已创建的会话将保留。", original.str("name")),
            { deleting = false }, ui("删除")) { writer.save { profilePatch(it, original, null) } }
    }
}

@Composable
internal fun MetadataSettings(writer: AgentSettingsWriter) {
    val stored = writer.config.obj("metadataGeneration")
    val providers = stored.rows("providers")
    val instructions = writer.features.optBoolean("metadataGenerationInstructions")
    var automatic by remember { mutableStateOf(providers.isEmpty()) }
    var preferred by remember { mutableStateOf(providers.firstOrNull() ?: Json()) }
    var prompt by remember { mutableStateOf(stored.optString("instructions")) }
    SelectRow(ui("选择模型"), listOf(ui("自动"), ui("指定优先模型")), if (automatic) 0 else 1) { automatic = it == 0 }
    if (!automatic) LaunchChoices(writer.entries, preferred, false) { preferred = it }
    if (instructions) Field(prompt, ui("生成标题与摘要时使用的指令"), Modifier.padding(16.dp), multi = true) {
        prompt = it
    }
    Cta(ui("保存"), writer.writable && !writer.busy && (automatic || preferred.str("provider").isNotBlank()),
        Modifier.padding(16.dp)) {
        val choices = if (automatic) emptyList() else listOf(preferred) + providers.drop(1)
        val changes = json("providers" to JSONArray(choices), "instructions" to prompt.trim().takeIf { instructions })
        writer.save { latest ->
            check(latest.obj("metadataGeneration").toString() == stored.toString()) {
                ui("主机上的元数据设置已更改，请重新加载")
            }
            json("metadataGeneration" to changes)
        }
    }
}
