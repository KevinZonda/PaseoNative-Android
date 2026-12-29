package com.kevinzonda.paseo.feature.composer

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.itos.coui.theme.LocalCouiTextStyle
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.provider.*
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.*

@Composable
private fun usageTint(fraction: Float) =
    when {
        fraction > .90f -> palette.error
        fraction >= .70f -> if (LocalDark.current) Color(0xffffb54a) else Color(0xffc67512)
        else -> muted
    }

@Composable
internal fun ComposerMeter(window: ComposerUsage?, size: Dp, open: () -> Unit) {
    val target = window?.fraction ?: 0f
    val progress by
        animateFloatAsState(
            target,
            tween(if (LocalMotion.current) 320 else 0),
            label = "context usage",
        )
    val ringColor = usageTint(target)
    val track = muted.copy(alpha = .22f)
    Box(
        Modifier.size(size).tactile(open).semantics {
            contentDescription = if (window == null) ui("上下文与用量，暂无窗口数据") else ui("上下文已用 {0}%", window.percent)
            role = Role.Button
        },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(18.dp)) {
            val width = 2.6.dp.toPx()
            drawCircle(track, style = Stroke(width))
            if (window != null && progress > 0f) {
                drawArc(
                    ringColor,
                    -90f,
                    360f * progress,
                    false,
                    style = Stroke(width, cap = StrokeCap.Round),
                )
            }
        }
    }
}

@Composable
internal fun UsageDetails(a: Json, close: () -> Unit, quota: @Composable () -> Unit) {
    val usage = a.obj("lastUsage")
    val context = composerUsage(usage)
    val metrics = a.rows("sessionMetrics")
    Sheet(ui("上下文窗口"), close) {
        Column(
            Modifier.padding(horizontal = 19.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            if (context != null) {
                Text(ui("已使用 {0}%", context.percent), fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                UsageBar(
                    progress = { context.fraction },
                    modifier = Modifier.fillMaxWidth(),
                    color = usageTint(context.fraction),
                )
                Hint(
                    displayCount(context.used) +
                        " / " +
                        displayCount(context.capacity) +
                        " tokens"
                )
            } else Hint(ui("模型尚未报告上下文窗口用量"))
        }
        quota()
        Column(
            Modifier.padding(horizontal = 19.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            fun token(field: String) = usage.tokenCount(field)?.let { displayCount(it) }
            val lines =
                listOfNotNull(
                    token("inputTokens")?.let { ui("输入") to it },
                    token("cachedInputTokens")?.let { ui("缓存输入") to it },
                    token("outputTokens")?.let { ui("输出") to it },
                )
            if (lines.isNotEmpty()) {
                PanelSection(ui("最近一轮的 token 用量"), inset = 0.dp)
                lines.forEach { (label, value) -> UsageLine(label, value) }
            }
            val cost =
                (usage.opt("totalCostUsd") as? Number)?.toDouble()?.takeIf {
                    it.isFinite() && it >= 0
                }
            if (cost != null || metrics.isNotEmpty()) {
                PanelSection(ui("本次会话"), inset = 0.dp)
                if (cost != null && metrics.none { it.str("label").equals("cost", true) })
                    UsageLine(
                        ui("费用"),
                        NumberFormat.getCurrencyInstance(Locale.US)
                            .apply { maximumFractionDigits = 6 }
                            .format(cost),
                    )
                metrics.forEach { UsageLine(it.str("label"), it.str("value")) }
            }
        }
    }
}

@Composable
internal fun UsageLine(label: String, value: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), color = muted, fontSize = 14.sp)
        BasicText(
            value,
            Modifier.weight(1f),
            style = LocalCouiTextStyle.current.copy(
                color = ink,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum",
                textAlign = TextAlign.End,
            ),
        )
    }
}

internal class ComposerModel(
    val agent: Json,
    val provider: Json?,
    val staged: Json? = null,
    val models: List<Json> = provider?.rows("models").orEmpty(),
) {
    private val target = staged ?: agent
    val providerId = target.str("provider")
    val providerLabel = provider?.str("label", providerId) ?: providerId
    val modelId = target.str("model")
    val selected =
        if (staged != null && modelId.isBlank()) models.find { it.optBoolean("isDefault") }
        else findComposerModel(models, modelId)
    val label = selected?.str("label", selected.id) ?: target.str("model", providerLabel)
    private val providerModes = provider?.rows("modes").orEmpty()
    val modes = target.rows("availableModes").ifEmpty { providerModes }
    fun modeIcon(option: Json): ImageVector {
        val supplied = providerModeIcon(option.str("icon"))
        if (supplied != I.SmartToy) return supplied
        val fallback = providerModes.find { it.id == option.id }?.str("icon").orEmpty()
        val catalog = providerModeIcon(fallback)
        if (catalog != I.SmartToy) return catalog
        return when {
            option.optBoolean("isUnattended") || option.id == "full-access" -> I.ShieldAlert
            option.id == "read-only" -> I.Visibility
            option.id in listOf("ask", "on-request") -> I.ShieldQuestion
            else -> I.SmartToy
        }
    }
    val mode = staged?.str("modeId", provider?.str("defaultModeId").orEmpty()) ?: agent.str("currentModeId")
    val thinking = selected?.rows("thinkingOptions").orEmpty()
    val effort =
        target.str(
            "effectiveThinkingOptionId",
            target.str("thinkingOptionId", selected?.str("defaultThinkingOptionId").orEmpty()),
        )
    val effortLabel = thinking.find { effort.isNotBlank() && it.id == effort }?.let { option ->
        val label = option.str("label", effort)
        when (label.lowercase()) {
            "minimal" -> ui("极低")
            "low" -> ui("低")
            "medium" -> ui("中")
            "high" -> ui("高")
            "xhigh", "extra high" -> ui("极高")
            else -> label
        }
    }
}

@Composable
internal fun ModelPanel(
    m: PaseoModel,
    config: ComposerModel,
    tab: String,
    switch: (String) -> Unit,
    close: () -> Unit,
    draft: QueueDraft,
) {
    val active = m.daemon
    ModelSettings(config, tab, switch, close,
        allowSwitch = m.info.workspaceAllows("workspace.write") &&
            m.info.obj("features").opt("providerSwitching") == true,
        refresh = { if (m.composerClient() != null) m.loadProviders(config.agent.cwd, force = true) },
        profile = {
            LiveAgentOptions(m, config, draft, close)
            StagedProviderOptions(m, config, draft)
            ProviderHelp(m, config.provider, config.agent.cwd)
        },
    ) { currentTab, id ->
        close()
        if (
            active == null ||
                active !== m.daemon ||
                m.agentId != config.agent.id ||
                m.sending || m.uploading || draft.withdrawing || draft.staged !== config.staged ||
                m.loading
        )
            return@ModelSettings
        if (config.staged != null) {
            draft.staged = config.staged.withSwitchSetting(currentTab, id)
            return@ModelSettings
        }
        m.submitLiveConfig(active, config, draft) { latest ->
            config.liveSelectionRequest(latest, currentTab, id)
        }
    }
}

@Composable
internal fun ModelSettings(
    config: ComposerModel,
    tab: String,
    switch: (String) -> Unit,
    close: () -> Unit,
    allowSwitch: Boolean,
    refresh: () -> Unit,
    profile: @Composable () -> Unit = {},
    apply: (String, String) -> Unit,
) {
    val modes = config.modes
    val thoughts = config.thinking
    val available =
        listOfNotNull(
            "model" to ui("模型"),
            if (thoughts.isNotEmpty()) "thinking" to ui("思考") else null,
            if (modes.isNotEmpty()) "mode" to ui("权限") else null,
        )
    val currentTab = tab.takeIf { t -> available.any { it.first == t } } ?: "model"
    val current =
        when (currentTab) {
            "mode" -> config.mode
            "thinking" -> config.effort
            else -> config.selected?.id ?: config.modelId
        }
    val values =
        when (currentTab) {
            "mode" -> modes
            "thinking" -> thoughts
            else -> config.models.filter { it.optBoolean("isSelectable", true) }
        }
    Sheet(ui("模型与权限"), close) {
        Row(
            Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProviderIcon(config.providerId, size = 21.dp, tint = ink)
            Text(
                config.providerLabel,
                Modifier.weight(1f).padding(start = 8.dp),
                fontWeight = FontWeight.Medium,
            )
            if (allowSwitch)
                LinkButton(onClick = { switch("provider") }) { Text(ui("切换提供方"), color = accent) }
        }
        profile()
        if (available.size > 1) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp)
                .background(palette.outlineVariant.copy(alpha = .55f)))
            com.itos.coui.segmentbutton.SegmentedControl(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                labels = available.map { it.second },
                selectedIndex = available.indexOfFirst { it.first == currentTab },
                onSelected = { index -> available.getOrNull(index)?.let { switch(it.first) } },
                commitOnRelease = true,
                containerColor = palette.surfaceVariant,
                indicatorColor = if (LocalDark.current) palette.outlineVariant else palette.surface,
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 6.dp)) {
                available.forEach { (id, _) ->
                    val selection = when (id) {
                        "mode" -> modes.find { it.id == config.mode }?.str("label", config.mode)
                        "thinking" -> config.effortLabel
                        else -> config.label
                    }
                    Box(Modifier.weight(1f).padding(horizontal = 3.dp), contentAlignment = Alignment.Center) {
                        Text(selection ?: ui("默认"), fontSize = 12.sp, lineHeight = 16.sp,
                            color = if (currentTab == id) accent else muted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (values.isEmpty())
            Line(I.Refresh, ui("重新检测模型"), ui("主机还没有返回可选模型"), end = {}) { refresh() }
        key(config.agent.id, config.providerId, currentTab) {
            ModelChoices(values, current, modeIcon = if (currentTab == "mode") config::modeIcon else null) { id ->
                if (id == current) close() else apply(currentTab, id)
            }
        }
    }
}

internal fun providerModeIcon(name: String) =
    when (name.replace("-", "").lowercase()) {
        "shield" -> I.Shield
        "shieldalert" -> I.ShieldAlert
        "shieldcheck" -> I.Security
        "shieldellipsis" -> I.ShieldEllipsis
        "shieldoff" -> I.ShieldOff
        "shieldplus" -> I.ShieldPlus
        "shieldquestion", "shieldquestionmark" -> I.ShieldQuestion
        "brain" -> I.Psychology
        "zap" -> I.Bolt
        "terminal" -> I.Terminal
        "lock" -> I.Lock
        "eye" -> I.Visibility
        "rocket" -> I.RocketLaunch
        "listtodo", "listchecks" -> I.Checklist
        else -> I.SmartToy
    }

@Composable
internal fun ModelChoices(
    items: List<Json>,
    current: String,
    modeIcon: ((Json) -> ImageVector)? = null,
    choose: (String) -> Unit,
) {
    var confirmId by remember(current) { mutableStateOf<String?>(null) }
    ChoiceGroup {
        items.forEach { opt ->
            val selected = current == opt.id
            val unattended = opt.optBoolean("isUnattended")
            ChoiceRow(
                opt.str("label", opt.id), selected, opt.str("description"),
                dangerous = unattended,
                icon = modeIcon?.invoke(opt),
            ) {
                if (unattended && !selected) confirmId = opt.id else choose(opt.id)
            }
        }
    }
    items.firstOrNull { it.id == confirmId && it.optBoolean("isUnattended") }?.let { choice ->
        Confirm(
            ui("切换到无人值守模式？"),
            choice.str("label", choice.id) + "\n" + ui("该模式可能允许模型在无需逐项确认的情况下执行操作。"),
            { confirmId = null }, ui("切换"), dangerous = true,
        ) { choose(choice.id) }
    }
}
