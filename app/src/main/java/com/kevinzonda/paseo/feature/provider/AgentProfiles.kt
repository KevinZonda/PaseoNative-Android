package com.kevinzonda.paseo.feature.provider

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.core.protocol.canListProviderOptions
import com.kevinzonda.paseo.core.protocol.controlChoice
import com.kevinzonda.paseo.feature.composer.findComposerModel
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import org.json.JSONArray

internal fun Json.agentSettingsPermission(permission: String) =
    !has("permissions") || permission in values("permissions")

internal fun Json.supportsAgentProfiles() =
    obj("features").optBoolean("agentProfiles") && obj("features").optBoolean("agentConfigApply")

internal fun Json.withSetting(key: String, value: Any?): Json = Json(toString()).put(key, value)

// Only agentProfiles is replaced wholesale. Rebase unrelated edits on the latest host list.
internal fun profilePatch(config: Json, original: Json?, replacement: Json?): Json {
    val id = (original ?: requireNotNull(replacement)).getString("id")
    require(id.isNotBlank() && (replacement == null || replacement.id == id))
    val rows = config.rows("agentProfiles").toMutableList()
    check(!config.has("agentProfiles") || config.optJSONArray("agentProfiles")?.length() == rows.size) {
        ui("无法读取完整的主机配置，已取消保存")
    }
    check(rows.filter { it.id == id }.map { it.toString() } == listOfNotNull(original?.toString())) {
        ui("主机上的配置已更改或已删除，请返回列表刷新后再试")
    }
    when {
        original == null -> rows.add(requireNotNull(replacement))
        replacement == null -> rows.removeAt(rows.indexOfFirst { it.id == id })
        else -> rows[rows.indexOfFirst { it.id == id }] = replacement
    }
    return json("agentProfiles" to JSONArray(rows))
}

internal fun Json.profileOptions() = optJSONObject("options") ?: obj("featureValues")

// Missing fields mean "legacy client, preserve stored value", even on an edit that clears them.
internal fun Json.profileForSave() = withSetting("name", str("name").trim()).apply {
    put("options", profileOptions())
    remove("featureValues")
    put("systemPrompt", str("systemPrompt").trim())
    put("notes", str("notes").trim().ifBlank { null })
}

internal fun Json.profileLaunch(): Json =
    json(
        "provider" to str("provider").trim(),
        "model" to str("model").trim().ifBlank { null },
        "modeId" to str("modeId").trim().ifBlank { null },
        "thinkingOptionId" to str("thinkingOptionId").trim().ifBlank { null },
        "providerOptions" to profileOptions().takeIf { it.length() > 0 },
        "systemPrompt" to str("systemPrompt").trim().ifBlank { null },
    )

internal fun Json.changeProfileProvider(provider: String): Json {
    if (str("provider") == provider) return this
    return withSetting("provider", provider).apply {
        listOf("model", "modeId", "thinkingOptionId", "options", "featureValues").forEach(::remove)
    }
}

internal fun Json.draftProvider(available: List<Json>): Json? =
    available.find { it.str("provider") == str("provider") }
        ?: available.firstOrNull()?.takeUnless { has("profileHost") }

internal fun Json.unattendedDraftMode(provider: Json?): Json? {
    provider ?: return null
    val effective = str("mode", provider.str("defaultModeId"))
    return provider.rows("modes").find { it.id == effective && it.optBoolean("isUnattended") }
}

internal fun Json.withDraftProfile(profile: Json?, host: String): Json {
    val launch = profile?.profileLaunch()
    return withSetting("profileName", profile?.str("name")).apply {
        remove("controlEdits")
        remove("controlHost")
        put("profileHost", host.takeIf { profile != null })
        put("provider", launch?.str("provider") ?: str("provider"))
        put("model", launch?.str("model").orEmpty())
        put("mode", launch?.str("modeId").orEmpty())
        put("thinking", launch?.str("thinkingOptionId").orEmpty())
        put("profileOptions", launch?.optJSONObject("providerOptions"))
        put("profilePrompt", launch?.optString("systemPrompt"))
    }
}

internal fun Json.addProfileToLaunch(draft: Json, host: String, info: Json = Json()) {
    if (draft.has("profileHost")) {
        check(draft.str("profileHost") == host && draft.str("provider") == str("provider")) {
            ui("配置所属主机或提供方已更改，请重新选择")
        }
        put("systemPrompt", draft.str("profilePrompt").ifBlank { null })
    }
    val seed = draft.optJSONObject("profileOptions").takeIf { draft.has("profileHost") }
    val edits = if (draft.str("controlHost") == host && info.canListProviderOptions())
        draft.controlChoice(this) else null
    put("providerOptions", (edits ?: seed)?.takeIf { it.length() > 0 })
}

internal fun Json.orderedModels(): List<Json> {
    val shown = values("shownModels")
    val models = rows("models").filter { it.optBoolean("isSelectable", true) }
    if (shown.isEmpty()) return models
    val rank = shown.withIndex().associate { it.value to it.index }
    return models.sortedBy { rank[it.id] ?: Int.MAX_VALUE }
}

// Avoid silently launching with a different provider, model or permission mode after a refresh.
internal fun profileUnavailable(draft: Json, provider: Json?, host: String?): String? {
    if (!draft.has("profileHost")) return null
    if (draft.str("profileHost") != host) return ui("配置所属主机已更改")
    if (provider == null || provider.str("provider") != draft.str("provider")) return ui("提供方不可用")
    val models = provider.orderedModels()
    val model = draft.str("model")
    val selected = if (model.isBlank()) models.find { it.optBoolean("isDefault") }
        else findComposerModel(models, model)
    if (model.isNotBlank() && selected == null && models.isNotEmpty()) return ui("模型不可用")
    if (draft.str("mode").isNotBlank() && provider.rows("modes").none { it.id == draft.str("mode") })
        return ui("权限模式不可用")
    if (draft.str("thinking").isNotBlank() &&
        selected?.rows("thinkingOptions").orEmpty().none { it.id == draft.str("thinking") })
        return ui("思考强度不可用")
    return null
}

internal fun Json.providerPatch(id: String, original: Json?, changes: Json): Json {
    require(Regex("[a-z][a-z0-9-]*").matches(id)) { ui("此提供方标识不支持配置") }
    val latest = obj("providers").optJSONObject(id)
    check(latest?.toString() == original?.toString()) { ui("主机上的提供方已更改，请返回列表刷新后再试") }
    return json("providers" to json(id to changes))
}

internal fun visibleProviderFields(fields: List<Json>, values: Json): List<Json> {
    val defaults = fields.associate { it.str("key") to it.opt("default") }
    return fields.filter { field ->
        val condition = field.optJSONObject("visibleWhen") ?: return@filter true
        val key = condition.str("key")
        val actual = values.opt(key) ?: defaults[key]
        val expected = condition.opt("equals")
        fun matches(value: Any?) = value == actual ||
            (value is Json && actual is Json && value.toString() == actual.toString())
        if (expected is JSONArray) (0 until expected.length()).any { matches(expected.opt(it)) }
        else matches(expected)
    }
}
