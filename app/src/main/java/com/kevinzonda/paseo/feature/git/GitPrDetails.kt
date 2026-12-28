package com.kevinzonda.paseo.feature.git

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.media.openRichLink
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.Request

private fun PrAction.title() = when (enabled) {
    true -> ui("启用自动合并")
    false -> ui("关闭自动合并")
    null -> ui("合并 PR")
}

private fun PrAction.description() = when (method) {
    "merge" -> ui("创建合并提交")
    "squash" -> ui("压缩合并")
    "rebase" -> ui("变基合并")
    else -> ""
}

private fun PaseoModel.prLink(url: String): (() -> Unit)? =
    if (url.startsWith("https://")) ({ openRichLink(this, url) }) else null

internal enum class PrCheckState { Success, Failure, Running, Waiting, Skipped, Canceled, Unknown }

internal fun prCheckState(status: String) = when (status.trim().lowercase()) {
    "success", "passed" -> PrCheckState.Success
    "failed", "failure", "error", "timed_out", "action_required" -> PrCheckState.Failure
    "running", "in_progress", "preparing" -> PrCheckState.Running
    "pending", "queued", "created", "waiting", "scheduled", "waiting_for_resource" -> PrCheckState.Waiting
    "skipped", "neutral" -> PrCheckState.Skipped
    "canceled", "cancelled" -> PrCheckState.Canceled
    else -> PrCheckState.Unknown
}

private fun String.checkLabel() = when (prCheckState(this)) {
    PrCheckState.Success -> ui("成功")
    PrCheckState.Failure -> ui("失败")
    PrCheckState.Running -> ui("运行中")
    PrCheckState.Waiting -> ui("进行中")
    PrCheckState.Skipped -> ui("已跳过")
    PrCheckState.Canceled -> ui("已取消")
    PrCheckState.Unknown -> ifBlank { ui("状态未知") }
}

@Composable
private fun CheckLine(name: String, status: String, detail: String = "", click: (() -> Unit)?) {
    val state = prCheckState(status)
    val icon = when (state) {
        PrCheckState.Success -> I.TaskAlt
        PrCheckState.Failure -> I.ErrorOutline
        PrCheckState.Running -> I.HourglassEmpty
        PrCheckState.Waiting -> I.Schedule
        PrCheckState.Skipped -> I.RemoveCircleOutline
        PrCheckState.Canceled -> I.Block
        PrCheckState.Unknown -> I.Info
    }
    Line(icon, name, listOf(status.checkLabel(), detail).filter(String::isNotBlank).joinToString("  "),
        color = if (state == PrCheckState.Failure) palette.error else ink, unlimitedSubtitle = true, click = click)
}

@Composable
internal fun PrDetails(
    m: PaseoModel,
    cwd: String,
    checkout: Json,
    pr: Json,
    enabled: Boolean,
    submit: (GitWrite) -> Unit,
) {
    val branches = pr.str("headRefName") + " → " + pr.str("baseRefName")
    val features = m.info.obj("features")
    val actions = if (enabled && m.info.reviewWriteAllowed()) pr.prActions(checkout, features) else emptyList()
    val timelineArgs = pr.prTimelineArgs(cwd)
    val facts = pr.optJSONObject("forgeSpecific") ?: pr.obj("github")
    val state = when {
        pr.optBoolean("isDraft") -> ui("草稿")
        !facts.isNull("autoMergeRequest") || facts.optBoolean("mergeWhenPipelineSucceeds") -> ui("自动合并")
        else -> pr.str("state")
    }
    var timeline by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Json?>(null) }
    var choose by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<PrAction?>(null) }
    Panel {
        Line(I.Merge, pr.str("title"), branches, end = { Tag(state) })
        Line(I.OpenInNew, ui("在浏览器中打开"), pr.str("url"), click = m.prLink(pr.str("url")))
        if (timelineArgs != null)
            Line(I.ChatBubbleOutline, ui("评论与评审"), pr.str("reviewDecision")) { timeline = true }
        if (actions.isNotEmpty()) {
            Line(I.Merge, actions.map { it.title() }.distinct().joinToString(ui("、")), pr.str("mergeable")) {
                if (actions.size == 1) pending = actions.first() else choose = true
            }
        }
    }
    val checks = pr.rows("checks")
    val overall = pr.str("checksStatus")
    Section(if (overall.isBlank() || overall == "none") ui("检查 ").trim() else ui("检查 ") + overall.checkLabel())
    Panel {
        if (checks.isEmpty()) Empty(I.Info, ui("暂无检查"))
        checks.forEach { check ->
            val detail = listOf(check.str("workflow"), check.str("duration"))
                .filter(String::isNotBlank).joinToString("  ")
            val link = m.prLink(check.str("url"))
            CheckLine(check.str("name"), check.str("status"), detail,
                click = if (pr.prCheckArgs(cwd, check, features) != null) ({ selected = check }) else link)
        }
    }
    if (choose) Sheet(ui("合并方式"), { choose = false }) {
        actions.forEach { action ->
            Line(I.Merge, action.title(), action.description()) { pending = action }
        }
    }
    pending?.let { action ->
        val detail = listOf(pr.str("url"), branches, action.description()).filter(String::isNotBlank)
        Confirm(action.title(), detail.joinToString("\n"), { pending = null }, dangerous = true) {
            choose = false
            submit(action.write(pr))
        }
    }
    if (timeline && timelineArgs != null)
        PaseoSheet({ timeline = false }, ui("评论与评审")) {
            Request(m, cwd, pr, load = { it.pullRequestTimeline(timelineArgs) }) { result ->
                val rows = result.items
                if (rows.isEmpty()) Empty(I.ChatBubbleOutline, ui("暂无评论或评审"))
                LazyColumn {
                    items(rows) { row ->
                        val location = row.obj("location")
                        val path = location.str("path") + location.str("line").let { if (it.isEmpty()) "" else ":$it" }
                        val label = listOf(row.str("author"), row.str("reviewState")).filter(String::isNotBlank)
                        val text = listOf(path, row.str("body")).filter(String::isNotBlank)
                        Line(I.ChatBubbleOutline, label.joinToString("  "), text.joinToString("\n"),
                            unlimitedSubtitle = true, click = m.prLink(row.str("url")))
                    }
                    if (result.truncated) item { Hint(ui("仅显示部分内容")) }
                }
            }
        }
    selected?.let { check ->
        val request = pr.prCheckArgs(cwd, check, features) ?: return@let
        Sheet(check.str("name"), { selected = null }) {
            m.prLink(check.str("url"))?.let { Line(I.OpenInNew, ui("在浏览器中打开"), click = it) }
            Request(m, cwd, check, load = { it.pullRequestCheck(request) }) { result ->
                val details = result.details
                if (details == null) Empty(I.Info, ui("没有检查详情"))
                else CheckDetails(m, details)
            }
        }
    }
}

@Composable
private fun CheckDetails(m: PaseoModel, details: Json) {
    val output = details.obj("output")
    val summary = listOf(output.str("summary"), output.str("text")).filter(String::isNotBlank)
    CheckLine(output.str("title", details.str("name")), details.str("conclusion", details.str("status")),
        summary.joinToString("\n"),
        click = m.prLink(details.str("detailsUrl", details.str("url"))))
    details.rows("annotations").forEach {
        Line(I.Description, it.str("path", it.str("title")), it.str("message"), unlimitedSubtitle = true)
    }
    details.rows("failedJobs").forEach {
        Line(I.ErrorOutline, it.str("name"), it.str("logTail", it.str("conclusion")),
            unlimitedSubtitle = true, click = m.prLink(it.str("url")))
    }
    details.obj("pipeline").rows("stages").forEach { stage ->
        PanelSection(stage.str("name"), inset = LineInset)
        stage.rows("jobs").forEach {
            CheckLine(it.str("name"), it.str("status"), click = m.prLink(it.str("url")))
        }
    }
    if (details.optBoolean("truncated")) Hint(ui("仅显示部分内容"))
}
