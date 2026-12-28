package com.kevinzonda.paseo.feature.host

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.core.protocol.readAgentConfiguration
import com.kevinzonda.paseo.core.protocol.readHostSettings
import com.kevinzonda.paseo.core.protocol.saveProviderSecrets
import com.kevinzonda.paseo.core.protocol.writeHostSettings
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.provider.*
import com.kevinzonda.paseo.feature.workspace.WorkspaceTab
import com.kevinzonda.paseo.ui.Request
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun DraftProfilePicker(
    m: PaseoModel,
    tab: WorkspaceTab,
    data: Json,
    available: List<Json>,
    issue: String?,
) {
    val client = m.daemon
    val supported = m.info.supportsAgentProfiles() && m.info.agentSettingsPermission("daemon.read")
    val applied = data.has("profileHost")
    if (!supported && !applied) return
    var open by remember(client, tab.id) { mutableStateOf(false) }
    Line(
        I.Tune, ui("Agent 配置"), issue ?: data.str("profileName", ui("选择主机上保存的配置")),
        color = if (issue == null) ink else palette.error,
    ) { open = true }
    if (!open) return
    var pending by remember(client, tab.id) { mutableStateOf<Pair<Json?, Json>?>(null) }
    fun choose(profile: Json?, confirmedMode: String? = null) {
        val live = m.tabs.draft?.takeIf { it.id == tab.id } ?: return
        if (m.daemon !== client || m.tabs.submitting || (profile != null && !supported)) return
        val next = live.fields().withDraftProfile(profile, client?.host?.uid.orEmpty())
        val provider = next.draftProvider(available)
        if (profileUnavailable(next, provider, client?.host?.uid) != null) return
        val mode = next.unattendedDraftMode(provider)
        if (mode != null && mode.id != confirmedMode) {
            pending = profile to mode
            return
        }
        m.tabs.editDraft(tab.id, next)
        open = false
    }
    Sheet(ui("Agent 配置"), { open = false }) {
        if (applied) {
            Line(I.Close, ui("清除配置"), ui("恢复当前提供方的默认设置")) { choose(null) }
            if (data.str("profilePrompt").isNotBlank()) {
                PanelSection(ui("系统提示词"))
                Text(data.str("profilePrompt"), Modifier.padding(horizontal = 16.dp))
            }
        }
        if (supported) Request(m, client, load = { it.readHostSettings() }) { config ->
            val profiles = config.rows("agentProfiles")
            if (profiles.isEmpty()) Empty(I.Tune, ui("暂无配置"), ui("在设置中添加这台主机的 Agent 配置"))
            profiles.forEach { profile ->
                val candidate = Json().withDraftProfile(profile, client?.host?.uid.orEmpty())
                val problem = profileUnavailable(candidate, candidate.draftProvider(available), client?.host?.uid)
                Line(profile.profileIcon(), profile.str("name"), profile.summary() + problem?.let { "  $it" }.orEmpty(),
                    color = if (problem == null) profile.profileColor() else muted,
                    click = if (problem == null) ({ choose(profile) }) else null)
            }
        }
    }
    pending?.let { (profile, mode) ->
        Confirm(
            ui("切换到无人值守模式？"),
            mode.str("label", mode.id) + "\n" + ui("该模式可能允许模型在无需逐项确认的情况下执行操作。"),
            { pending = null }, ui("应用"), dangerous = true,
        ) { choose(profile, mode.id) }
    }
}

private fun Json.summary() =
    listOf("provider", "model", "modeId", "thinkingOptionId", "notes")
        .map { str(it) }.filter { it.isNotBlank() }.joinToString("  ")

// This editor and every read/write belong to one socket generation.
internal class AgentSettingsWriter(
    val m: PaseoModel,
    val client: Daemon,
    val config: Json,
    val entries: List<Json>,
    private val scope: CoroutineScope,
    private val reload: () -> Unit,
) {
    val features = m.info.obj("features")
    val writable get() = m.info.agentSettingsPermission("daemon.manage")
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf("")
        private set

    private fun requireCurrent() {
        check(m.daemon === client && m.active?.uid == client.host.uid) { ui("主机连接已更改") }
        check(writable) { ui("需要主机管理权限") }
    }

    fun save(
        secrets: Json? = null,
        buildPatch: suspend (Json) -> Json,
    ) {
        if (busy) return
        busy = true
        problem = ""
        scope.launch {
            var saved = false
            try {
                requireCurrent()
                val patch = buildPatch(client.readHostSettings())
                requireCurrent()
                if (patch.length() > 0) {
                    client.writeHostSettings(patch)
                    saved = true
                }
                if (secrets != null) {
                    requireCurrent()
                    client.saveProviderSecrets(secrets)
                }
                if (m.daemon === client) reload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = when {
                    saved -> ui("设置已保存，密钥更新未确认，请刷新后重试")
                    secrets != null -> ui("保存失败，请检查设置、权限和连接后重试")
                    else -> e.message?.take(250) ?: ui("保存失败")
                }
            } finally {
                busy = false
            }
        }
    }
}

private enum class AgentSection(private val source: String) {
    Providers("提供方"), Profiles("Agent 配置"), Metadata("元数据生成");

    val title get() = ui(source)
}

@Composable
internal fun HostAgentSettings(m: PaseoModel) {
    val client = m.daemon ?: return
    val read = m.info.agentSettingsPermission("daemon.read")
    var section by remember(client) { mutableStateOf<AgentSection?>(null) }
    Section(ui("智能体 ") + client.host.name)
    Panel {
        if (read) {
            Line(I.AutoAwesome, ui("提供方"), ui("启用、模型、环境变量与实例设置")) { section = AgentSection.Providers }
            if (m.info.supportsAgentProfiles())
                Line(I.Tune, ui("Agent 配置"), ui("在新建会话时使用保存的模型、权限和系统提示词")) {
                    section = AgentSection.Profiles
                }
            else Line(I.Tune, ui("Agent 配置"), ui("主机版本不支持此功能"), color = muted)
            Line(I.Edit, ui("元数据生成"), ui("会话标题和摘要所用的模型")) { section = AgentSection.Metadata }
        } else Line(I.Shield, ui("缺少读取主机配置的权限"))
    }
    val selected = section?.takeIf { read } ?: return
    key(client, selected) {
        var revision by remember { mutableIntStateOf(0) }
        Sheet(selected.title + "  " + client.host.name, { section = null }) {
            Request(m, client, revision, load = { it.readAgentConfiguration() }) { result ->
                key(result) {
                    val scope = rememberCoroutineScope()
                    val writer = remember {
                        AgentSettingsWriter(m, client, result.obj("config"), result.rows("entries"), scope) {
                            revision++
                        }
                    }
                    when {
                        writer.busy -> BusyLine(Modifier.fillMaxWidth())
                        !writer.writable -> Hint(ui("仅可查看，修改需要主机管理权限"), Modifier.padding(16.dp))
                    }
                    if (writer.problem.isNotEmpty())
                        Line(I.Refresh, ui("重新加载并放弃本次修改"), writer.problem, color = palette.error) {
                            revision++
                        }
                    when (selected) {
                        AgentSection.Profiles -> ProfileList(writer) { revision++ }
                        AgentSection.Providers -> ProviderList(writer) { revision++ }
                        AgentSection.Metadata -> MetadataSettings(writer)
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileList(writer: AgentSettingsWriter, reload: () -> Unit) {
    var editing by remember { mutableStateOf<Json?>(null) }
    val profiles = writer.config.rows("agentProfiles")
    val profile = editing
    if (profile != null) {
        ProfileEditor(writer, profile.takeIf { it.id.isNotBlank() }) { editing = null }
        return
    }
    if (writer.writable) Line(I.Add, ui("新建配置")) { editing = Json() }
    if (profiles.isEmpty()) Empty(I.Tune, ui("暂无 Agent 配置"))
    profiles.forEach {
        Line(it.profileIcon(), it.str("name"), it.summary(), color = it.profileColor()) { editing = it }
    }
    Line(I.Refresh, ui("刷新"), click = reload)
}
