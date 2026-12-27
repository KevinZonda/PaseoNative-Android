package com.kevinzonda.paseo

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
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
        if (window == null) Icon(I.DataUsage, null, Modifier.size(21.dp), tint = muted)
        else
            Canvas(Modifier.size(18.dp)) {
                val width = 2.6.dp.toPx()
                drawCircle(track, style = androidx.compose.ui.graphics.drawscope.Stroke(width))
                drawArc(
                    ringColor,
                    -90f,
                    360f * progress,
                    false,
                    style =
                        androidx.compose.ui.graphics.drawscope.Stroke(width, cap = StrokeCap.Round),
                )
            }
    }
}

@Composable
internal fun UsageDetails(m: PaseoModel, a: Json, close: () -> Unit) {
    val usage = a.obj("lastUsage")
    val context = composerUsage(usage)
    val number = remember { NumberFormat.getIntegerInstance(Locale.CHINA) }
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
                    number.format(context.used) +
                        " / " +
                        number.format(context.capacity) +
                        " tokens"
                )
            } else Hint(ui("模型尚未报告上下文窗口用量"))
        }
        AgentQuota(m, a)
        Column(
            Modifier.padding(horizontal = 19.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            fun token(field: String) = usage.tokenCount(field)?.let { number.format(it) }
            val lines =
                listOfNotNull(
                    token("inputTokens")?.let { ui("输入") to it },
                    token("cachedInputTokens")?.let { ui("缓存输入") to it },
                    token("outputTokens")?.let { ui("输出") to it },
                )
            if (lines.isNotEmpty()) {
                Section(ui("最近一轮 · tokens"))
                lines.forEach { (label, value) -> UsageLine(label, value) }
            }
            val cost =
                (usage.opt("totalCostUsd") as? Number)?.toDouble()?.takeIf {
                    it.isFinite() && it >= 0
                }
            if (cost != null || metrics.isNotEmpty()) {
                Section(ui("本次会话"))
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
internal fun UsageLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = muted, fontSize = 14.sp)
        Text(value, fontWeight = FontWeight.Medium)
    }
}

internal class ComposerModel(val agent: Json, provider: Json?, val staged: Json? = null) {
    private val target = staged ?: agent
    val providerId = target.str("provider")
    val providerLabel = provider?.str("label", providerId) ?: providerId
    val models = provider?.rows("models").orEmpty()
    val modelId = target.str("model")
    val selected =
        if (staged != null && modelId.isBlank()) models.find { it.optBoolean("isDefault") }
        else findComposerModel(models, modelId)
    val label = selected?.str("label", selected.id) ?: target.str("model", providerLabel)
    val modes = target.rows("availableModes").ifEmpty { provider?.rows("modes").orEmpty() }
    val mode = staged?.str("modeId", provider?.str("defaultModeId").orEmpty()) ?: agent.str("currentModeId")
    val thinking = selected?.rows("thinkingOptions").orEmpty()
    val effort =
        target.str(
            "effectiveThinkingOptionId",
            target.str("thinkingOptionId", selected?.str("defaultThinkingOptionId").orEmpty()),
        )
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
    var confirm by remember { mutableStateOf<Json?>(null) }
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
    val active = m.daemon
    fun apply(id: String) {
        close()
        if (
            active == null ||
                active !== m.daemon ||
                m.agentId != config.agent.id ||
                m.sending || m.uploading || draft.withdrawing || draft.staged !== config.staged ||
                m.loading ||
                id == current
        )
            return
        if (config.staged != null) {
            draft.staged = config.staged.withSwitchSetting(currentTab, id)
            return
        }
        val args = json("expectedProvider" to config.providerId)
        when (currentTab) {
            "mode" -> m.agentAction("set_agent_mode_request", args.put("modeId", id))
            "thinking" ->
                m.agentAction("set_agent_thinking_request", args.put("thinkingOptionId", id))
            else -> m.agentAction("set_agent_model_request", args.put("modelId", id))
        }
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
            if (m.info.obj("features").opt("providerSwitching") == true)
                LinkButton(onClick = { switch("provider") }) { Text(ui("切换提供方"), color = accent) }
        }
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                .fillMaxWidth()
                .background(palette.surfaceVariant, CircleShape)
                .padding(3.dp)
        ) {
            available.forEach { (id, label) ->
                val selected = currentTab == id
                val colour by
                    animateColorAsState(
                        if (selected) palette.surface else Color.Transparent,
                        tween(if (LocalMotion.current) 170 else 0),
                        label = "model tab",
                    )
                val selection =
                    when (id) {
                        "mode" -> modes.find { it.id == config.mode }?.str("label", config.mode)
                        "thinking" ->
                            thoughts.find { it.id == config.effort }?.str("label", config.effort)
                        else -> config.label
                    }
                Column(
                    Modifier.weight(1f)
                        .clip(CircleShape)
                        .background(colour)
                        .clickable { switch(id) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        label,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                        color = if (selected) accent else ink,
                    )
                    Text(
                        selection ?: ui("默认"),
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (values.isEmpty())
            Line(I.Refresh, ui("重新检测模型"), ui("主机还没有返回可选模型")) { m.loadProviders(config.agent.cwd) }
        values.forEach { opt ->
            val selected = current == opt.id
            val unattended = currentTab == "mode" && opt.optBoolean("isUnattended")
            Line(
                if (selected) I.CheckCircle else I.RadioButtonUnchecked,
                opt.str("label", opt.id),
                opt.str("description"),
                color = if (selected) accent else if (unattended) palette.error else ink,
                end = {},
            ) {
                if (unattended && !selected) confirm = opt else apply(opt.id)
            }
        }
    }
    confirm?.let { choice ->
        Confirm(ui("切换到无人值守模式？"), ui("该模式可能允许模型在无需逐项确认的情况下执行操作。"), { confirm = null }, ui("切换")) {
            if (currentTab == "mode") apply(choice.id)
        }
    }
}
