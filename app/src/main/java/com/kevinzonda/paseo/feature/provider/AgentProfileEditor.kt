package com.kevinzonda.paseo.feature.provider

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.SelectRow
import com.kevinzonda.paseo.busy
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.controlQuery
import com.kevinzonda.paseo.core.protocol.providerControls
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.composer.findComposerModel
import com.kevinzonda.paseo.feature.host.AgentSettingsWriter
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.OptionPicker
import com.kevinzonda.paseo.ui.PickerOption
import com.kevinzonda.paseo.ui.Request
import org.json.JSONArray

private val profileIcons by lazy {
    mapOf(
        "" to (I.Tune to "默认"),
        "code" to (I.Code to "代码"), "terminal" to (I.Terminal to "终端"),
        "bug" to (I.BugReport to "甲虫"), "wrench" to (I.Build to "工具"),
        "flask" to (I.Science to "烧瓶"), "search" to (I.Search to "搜索"),
        "eye" to (I.Visibility to "眼睛"), "palette" to (I.Palette to "调色板"),
        "pencil" to (I.Edit to "编辑"), "fileText" to (I.Description to "文件"),
        "book" to (I.Book to "书本"), "rocket" to (I.RocketLaunch to "火箭"),
        "server" to (I.Dns to "主机"), "cpu" to (I.Memory to "芯片"),
        "cloud" to (I.Cloud to "云"), "globe" to (I.Public to "地球"),
        "gitBranch" to (I.ForkRight to "分支"), "layers" to (I.Layers to "图层"),
        "compass" to (I.Explore to "指南针"), "brain" to (I.Psychology to "思考"),
        "sparkles" to (I.AutoAwesome to "星光"), "shield" to (I.Shield to "盾牌"),
    )
}

private data class Swatch(val label: String, val light: Long, val dark: Long)

private val profileColors = mapOf(
    "violet" to Swatch("紫色", 0xff6d49b5, 0xffa392d5), "sky" to Swatch("天蓝", 0xff3d6985, 0xff6aa6ce),
    "emerald" to Swatch("翠绿", 0xff3e6e5d, 0xff6cae96), "orange" to Swatch("橙色", 0xff845838, 0xffcc8f64),
    "pink" to Swatch("粉色", 0xff974168, 0xffd87da3), "indigo" to Swatch("靛蓝", 0xff5251c2, 0xff9299d5),
    "teal" to Swatch("青绿", 0xff3e6d6c, 0xff6cacab), "red" to Swatch("红色", 0xff9c4243, 0xffd88381),
    "amber" to Swatch("琥珀", 0xff716239, 0xffb29d64), "blue" to Swatch("蓝色", 0xff39649e, 0xff7ba1d5),
)

internal fun Json.profileIcon() = profileIcons[str("icon")]?.first ?: I.Tune

@Composable
private fun Swatch.tint() = Color(if (LocalDark.current) dark else light)

@Composable
internal fun Json.profileColor(): Color = profileColors[str("color")]?.tint() ?: ink

@Composable
private fun ProfileAppearance(profile: Json, update: (Json) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val icon = profile.str("icon")
    val color = profile.str("color")
    val tint = profile.profileColor()
    val iconName = ui(profileIcons[icon]?.second ?: "默认")
    val colorName = ui(profileColors[color]?.label ?: "默认")
    Line(profile.profileIcon(), ui("外观"), "$iconName  $colorName", color = tint, end = {
        Box(Modifier.size(18.dp).background(tint, CircleShape))
        Icon(if (expanded) I.ExpandLess else I.ExpandMore, if (expanded) ui("收起") else ui("展开"),
            Modifier.padding(start = 10.dp).size(18.dp), muted)
    }) { expanded = !expanded }
    if (!expanded) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Hint(ui("图标"), Modifier.padding(start = 5.dp))
        FlowRow(Modifier.fillMaxWidth().selectableGroup()) {
            profileIcons.forEach { (key, item) ->
                AppearanceOption(ui(item.second), icon == key, tint, {
                    update(profile.withSetting("icon", key.ifBlank { null }))
                }) {
                    Icon(item.first, null, Modifier.size(23.dp), tint)
                }
            }
        }
        Hint(ui("颜色"), Modifier.padding(start = 5.dp, top = 8.dp))
        FlowRow(Modifier.fillMaxWidth().selectableGroup()) {
            AppearanceOption(ui("默认"), color.isBlank(), ink, {
                update(profile.withSetting("color", null))
            }) { Icon(I.Tune, null, Modifier.size(23.dp), ink) }
            profileColors.forEach { (key, swatch) ->
                val sample = swatch.tint()
                AppearanceOption(ui(swatch.label), color == key, sample, {
                    update(profile.withSetting("color", key))
                }) {
                    Box(Modifier.size(26.dp).background(sample, CircleShape), contentAlignment = Alignment.Center) {
                        if (color == key) Icon(I.Check, null, Modifier.size(17.dp), palette.surface)
                    }
                }
            }
        }
    }
}

@Composable
private fun AppearanceOption(
    label: String, active: Boolean, tint: Color, select: () -> Unit, content: @Composable () -> Unit,
) {
    val shape = CouiShape(13.dp)
    Box(
        Modifier.size(48.dp).clip(shape)
            .selectable(active, role = Role.RadioButton, onClick = select)
            .semantics { contentDescription = label }
            .padding(4.dp)
            .then(if (active) Modifier.background(tint.copy(.1f), shape).border(1.5.dp, tint, shape) else Modifier),
        contentAlignment = Alignment.Center,
    ) { content() }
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
    val options = buildList {
        if (default != null) add(PickerOption("", default))
        items.forEach {
            val id = it.str(key)
            add(PickerOption(id, it.str("label", id), it.str("description")))
        }
    }
    OptionPicker(label, current, options, choose = choose)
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
        Line(profile.profileIcon(), name, provider, color = profile.profileColor())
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
        val query = profile.profileLaunch().controlQuery("~", profile.profileOptions())
        Request(writer.m, writer.client, query.toString(), load = { c ->
            c.providerControls(query)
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
    var confirmClear by remember { mutableStateOf(false) }
    val configured = providers.mapIndexed { index, model ->
        val detail = listOf("provider", "model", "thinkingOptionId")
            .map { model.str(it) }.filter { it.isNotBlank() }.joinToString("  ")
        "${index + 1}.  $detail"
    }
    SelectRow(ui("选择模型"), listOf(ui("自动"), ui("指定优先模型")), if (automatic) 0 else 1) { automatic = it == 0 }
    if (!automatic) LaunchChoices(writer.entries, preferred, false) { preferred = it }
    if (!automatic && configured.size > 1)
        Line(I.Memory, ui("备用模型 {0}", configured.size - 1), configured.drop(1).joinToString("\n"),
            unlimitedSubtitle = true)
    if (automatic && configured.isNotEmpty())
        Line(I.Warning, ui("保存后将清除以下模型顺序"), configured.joinToString("\n"), unlimitedSubtitle = true)
    if (instructions) Field(prompt, ui("生成标题与摘要时使用的指令"), Modifier.padding(16.dp), multi = true) {
        prompt = it
    }
    fun save() {
        val choices = if (automatic) emptyList() else listOf(preferred) + providers.drop(1)
        val changes = json("providers" to JSONArray(choices), "instructions" to prompt.trim().takeIf { instructions })
        writer.save { latest ->
            check(latest.obj("metadataGeneration").toString() == stored.toString()) {
                ui("主机上的元数据设置已更改，请重新加载")
            }
            json("metadataGeneration" to changes)
        }
    }
    Cta(ui("保存"), writer.writable && !writer.busy && (automatic || preferred.str("provider").isNotBlank()),
        Modifier.padding(16.dp)) {
        if (automatic && configured.isNotEmpty()) confirmClear = true else save()
    }
    if (confirmClear) Confirm(ui("保存后将清除以下模型顺序"), configured.joinToString("\n"),
        { confirmClear = false }, ui("保存"), dangerous = true) { save() }
}
