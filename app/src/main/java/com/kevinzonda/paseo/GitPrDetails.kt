package com.kevinzonda.paseo

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*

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
            Line(I.Merge, actions.map { it.title() }.distinct().joinToString(" · "), pr.str("mergeable")) {
                if (actions.size == 1) pending = actions.first() else choose = true
            }
        }
    }
    val checks = pr.rows("checks")
    Section(ui("检查 · ") + pr.str("checksStatus", pr.str("mergeable")))
    Panel {
        checks.forEach { check ->
            val detail = listOf(check.str("status"), check.str("workflow"), check.str("duration"))
                .filter(String::isNotBlank).joinToString(" · ")
            val link = m.prLink(check.str("url"))
            Line(I.TaskAlt, check.str("name"), detail,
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
            Request(m, cwd, pr, load = { it.rpc("pull_request_timeline_request", timelineArgs) }) { result ->
                val rows = result.rows("items")
                if (rows.isEmpty()) Empty(I.ChatBubbleOutline, ui("暂无评论或评审"))
                LazyColumn {
                    items(rows) { row ->
                        val location = row.obj("location")
                        val path = location.str("path") + location.str("line").let { if (it.isEmpty()) "" else ":$it" }
                        val label = listOf(row.str("author"), row.str("reviewState")).filter(String::isNotBlank)
                        val text = listOf(path, row.str("body")).filter(String::isNotBlank)
                        Line(I.ChatBubbleOutline, label.joinToString(" · "), text.joinToString("\n"),
                            unlimitedSubtitle = true, click = m.prLink(row.str("url")))
                    }
                    if (result.optBoolean("truncated")) item { Hint(ui("仅显示部分内容")) }
                }
            }
        }
    selected?.let { check ->
        val request = pr.prCheckArgs(cwd, check, features) ?: return@let
        Sheet(check.str("name"), { selected = null }) {
            m.prLink(check.str("url"))?.let { Line(I.OpenInNew, ui("在浏览器中打开"), click = it) }
            Request(m, cwd, check, load = { it.rpc(request.first, request.second) }) { result ->
                val details = result.optJSONObject("details")
                if (details == null) Empty(I.TaskAlt, ui("没有检查详情"))
                else CheckDetails(m, details)
            }
        }
    }
}

@Composable
private fun CheckDetails(m: PaseoModel, details: Json) {
    val output = details.obj("output")
    val summary = listOf(output.str("summary"), output.str("text")).filter(String::isNotBlank)
    Line(I.TaskAlt, output.str("title", details.str("conclusion", details.str("name"))),
        summary.joinToString("\n"), unlimitedSubtitle = true,
        click = m.prLink(details.str("detailsUrl", details.str("url"))))
    details.rows("annotations").forEach {
        Line(I.Description, it.str("path", it.str("title")), it.str("message"), unlimitedSubtitle = true)
    }
    details.rows("failedJobs").forEach {
        Line(I.ErrorOutline, it.str("name"), it.str("logTail", it.str("conclusion")),
            unlimitedSubtitle = true, click = m.prLink(it.str("url")))
    }
    details.obj("pipeline").rows("stages").forEach { stage ->
        Section(stage.str("name"))
        stage.rows("jobs").forEach {
            Line(I.TaskAlt, it.str("name"), it.str("status"), click = m.prLink(it.str("url")))
        }
    }
    if (details.optBoolean("truncated")) Hint(ui("仅显示部分内容"))
}
