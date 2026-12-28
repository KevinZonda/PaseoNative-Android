package com.kevinzonda.paseo.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.core.network.*
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.media.BlockCopyFormat
import com.kevinzonda.paseo.feature.media.BlockLines
import com.kevinzonda.paseo.feature.media.rememberBlockCopy
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.title
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class ChatApprovals(
    val inlineRequests: List<Json>,
    val drafts: Map<String, QuestionDraft>,
    val connected: Boolean,
    val actions: ApprovalActions,
) {
    val pendingQuestions = drafts.filterValues { it.simple }.keys
    val empty get() = drafts.isEmpty()
}

// A request under review keeps its draft and suppresses the matching tool row,
// but only inline requests occupy a position in the transcript.
@Composable
internal fun rememberChatApprovals(
    a: Json,
    questionDrafts: QuestionDrafts,
    connected: Boolean,
    actions: ApprovalActions,
    review: String,
    finishReview: () -> Unit,
): ChatApprovals {
    val approvals = a.rows("pendingPermissions").filter { it.id.isNotBlank() }.distinctBy { it.id }
    val drafts = approvals.associate { req ->
        req.id to key(req.id) {
            val schema = remember(req) { req.questionSchema() }
            remember(questionDrafts, a.id, schema) {
                questionDrafts.open(a.id, req, schema)
            }
        }
    }
    val state = ChatApprovals(approvals.filterNot { it.id == review }, drafts, connected, actions)
    if (review.isNotEmpty()) {
        val req = approvals.firstOrNull { it.id == review }
        if (req != null) Sheet(ui("核对请求"), finishReview) {
            Column(Modifier.padding(12.dp)) {
                ChatApproval(state, req, reviewing = true)
            }
        } else LaunchedEffect(review) { finishReview() }
    }
    return state
}

@Composable
internal fun ChatApproval(state: ChatApprovals, req: Json, reviewing: Boolean = false) {
    val draft = state.drafts.getValue(req.id)
    val submitting = state.actions.pendingApproval(req)
    if (submitting != null) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Spinner(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(ui("正在提交「{0}」…", submitting), Modifier.padding(start = 10.dp))
        }
        return
    }
    if (draft.simple) {
        QuestionCard(req, draft, state.connected, reviewing) { state.actions.permission(req, it) }
        return
    }
    val input = req.obj("input")
    val questions = draft.questions
    val preview = remember(req) { approvalPreview(req) }
    var details by remember(req.id) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth()
            .background(palette.primaryContainer, com.itos.coui.shape.CouiShape(23.dp))
            .padding(17.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(I.VerifiedUser, null, tint = accent)
            Text(
                preview.title,
                Modifier.padding(start = 10.dp),
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (preview.description.isNotBlank()) {
            SelectionContainer {
                Text(
                    preview.description, Modifier.padding(top = 10.dp),
                    fontSize = 14.sp,
                    lineHeight = 21.sp,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (preview.commands.isNotEmpty() || preview.fields.isNotEmpty()) {
            Panel(Modifier.padding(top = 12.dp)) {
                preview.commands.forEach { ApprovalValue(ui("命令预览"), it.approvalExcerpt(), 6) }
                preview.fields.forEach { (label, value) -> ApprovalValue(label, value, 3) }
            }
        }
        questions.indices.forEach { i -> ApprovalQuestion(draft, i) }
        LinkButton(onClick = { details = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Icon(I.DataObject, null, Modifier.size(18.dp), tint = accent)
            Text(ui("查看完整请求"), Modifier.padding(start = 7.dp), color = accent)
        }
        if (details) ApprovalSource(req, preview.commands) { details = false }
        val actions =
            req.rows("actions").ifEmpty {
                listOf(
                    json(
                        "behavior" to "allow",
                        "label" to if (questions.isEmpty()) ui("允许一次") else ui("提交回答"),
                    ),
                    json("behavior" to "deny", "label" to ui("拒绝")),
                )
            }
        actions.forEach { action ->
            val allow = action.str("behavior") == "allow"
            val enabled =
                state.connected &&
                    (!allow || questions.indices.all { draft[it].options.text.isNotBlank() })
            val answer = {
                val updated =
                    if (questions.isNotEmpty() && allow)
                        Json(input.toString()).put("answers", draft.approvalAnswers())
                    else null
                state.actions.permission(
                    req,
                    json(
                        "behavior" to action.str("behavior"),
                        "selectedActionId" to action.id.ifBlank { null },
                        "updatedInput" to updated,
                    ),
                )
            }
            val danger = !allow || action.str("variant") == "danger"
            if (!danger && action.str("variant") != "secondary")
                Cta(action.str("label"), enabled, Modifier.padding(top = 6.dp), answer)
            else {
                LinkButton(answer, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled) {
                    Text(action.str("label"), color = if (!enabled) muted else if (danger) palette.error else accent)
                }
            }
        }
    }
}

@Composable
private fun ApprovalValue(label: String, value: String, lines: Int) {
    Column(Modifier.padding(horizontal = 14.dp, vertical = 7.dp)) {
        Hint(label)
        SelectionContainer {
            Text(
                value, color = ink, fontSize = 14.sp, lineHeight = 20.sp,
                fontFamily = FontFamily.Monospace, maxLines = lines, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun ApprovalSource(request: Json, commands: List<String>, close: () -> Unit) {
    PaseoSheet(close, ui("完整请求")) {
        // Render the exact command separately from JSON escapes. Large patches and
        // long individual lines share the same bounded layout as the code viewer.
        val sections by produceState<List<Pair<String, BlockLines>>>(emptyList(), request) {
            value = withContext(Dispatchers.Default) {
                commands.map { ui("命令") to BlockLines(it, splitLong = true) } +
                    ("JSON" to BlockLines(request.toString(2), splitLong = true))
            }
        }
        if (sections.isEmpty()) BusyLine(Modifier.fillMaxWidth())
        else SelectionContainer {
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 540.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                sections.forEach { (label, lines) ->
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                            val copy = rememberBlockCopy(lines.source)
                            Action(I.ContentCopy, ui("复制原文")) { copy(BlockCopyFormat.Markdown) }
                        }
                    }
                    items(lines.count) { index ->
                        Text(
                            lines.text(index), fontFamily = FontFamily.Monospace,
                            fontSize = 14.sp, lineHeight = 21.sp, color = ink,
                        )
                    }
                }
            }
        }
    }
}
