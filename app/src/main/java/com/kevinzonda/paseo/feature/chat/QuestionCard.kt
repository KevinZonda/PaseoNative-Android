package com.kevinzonda.paseo.feature.chat

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.menu.*
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.rows
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.Entry
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui

@Composable
internal fun QuestionCard(
    req: Json,
    draft: QuestionDraft,
    connected: Boolean,
    reviewing: Boolean = false,
    send: (Json) -> Unit,
) {
    val questions = draft.questions
    val multiple = questions.size > 1
    var sheet by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    val ready = connected
    val actions = req.rows("actions")
    val confirm = actions.firstOrNull { it.str("behavior") == "allow" }
    val deny = actions.firstOrNull { it.str("behavior") == "deny" }
    fun submit(accepted: Boolean) {
        if (!connected) return
        val response = draft.response(req, if (accepted) confirm else deny ?: json("behavior" to "deny")) ?: return
        send(response)
    }
    @Composable fun More() {
        val anchor = rememberCouiMenuAnchor()
        var open by remember { mutableStateOf(false) }
        Box {
            Action(I.MoreHoriz, ui("更多操作"), Modifier.couiMenuAnchor(anchor), muted) {
                anchor.open { open = true }
            }
            Menu(
                expanded = open, anchor = anchor, onDismissRequest = { open = false },
                items = listOf(
                    CouiMenuItem(false, ui("查看完整请求"), I.DataObject),
                    CouiMenuItem(true, deny?.str("label") ?: questions.first().str("dismissLabel", ui("拒绝")),
                        I.Close, enabled = ready, dividerBefore = true, iconTint = palette.error),
                ),
                onItemClick = {
                    open = false
                    if (it.value) submit(false) else details = true
                },
            )
        }
    }
    @Composable fun Form() {
        val i = draft.index
        val next = i < questions.lastIndex
        Column(Modifier.fillMaxWidth()) {
            key(i) {
                QuestionBody(questions[i], draft[i]) { draft[i] = it }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                More()
                Spacer(Modifier.weight(1f))
                if (i > 0) LinkButton({ draft.index-- }) { Text(ui("上一题"), color = accent, fontSize = 14.sp) }
                QuestionButton(
                    if (next) ui("下一题") else confirm?.str("label") ?: ui("确认回答"),
                    if (next) draft[i].value(questions[i]) != null
                    else ready && draft.answered == questions.size,
                ) {
                    if (next) draft.index++ else submit(true)
                }
            }
        }
    }
    if (multiple && !reviewing) {
        Column(Modifier.fillMaxWidth()) {
            Text(questions.first().str("question", questions.first().str("header")),
                maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 23.sp)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                More()
                Hint(ui("已答 {0}/{1} 题", draft.answered, questions.size), Modifier.weight(1f))
                QuestionButton(ui("回答问题"), true) { sheet = true }
            }
        }
        if (sheet) {
            Sheet(ui("回答问题 {0}/{1}", draft.index + 1, questions.size), { sheet = false }) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) { Form() }
            }
        }
    } else Form()
    if (details) ApprovalSource(req, emptyList()) { details = false }
}

@Composable
private fun QuestionButton(label: String, enabled: Boolean, click: () -> Unit) {
    PaseoButton(
        modifier = Modifier.heightIn(min = 44.dp),
        onClick = click, enabled = enabled, style = CouiButtonStyle.Primary,
        colors = actionColors(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
    ) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium,
            color = if (enabled) palette.onPrimary else muted)
    }
}

@Composable
internal fun ApprovalQuestion(draft: QuestionDraft, i: Int) {
    val q = draft.questions[i]
    val multiple = q.optBoolean("multiSelect")
    val options = q.rows("options")
    val answer = draft[i].options
    Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(q.str("question", q.str("header", q.id)), Modifier.weight(1f).padding(end = 8.dp))
        if (options.isNotEmpty()) Tag(if (multiple) ui("多选") else ui("单选"))
    }
    if (options.isNotEmpty()) Panel(Modifier.padding(bottom = 8.dp)) {
        ChoiceGroup(multiple) {
            options.forEach { opt ->
                val label = opt.str("label")
                ChoiceRow(label, answer.selected(label, multiple), opt.str("description"), multiple) {
                    draft[i] = draft[i].pick(label, multiple)
                }
            }
        }
    }
    Field(answer.text, ui("输入回答"), secret = q.optBoolean("isSecret")) {
        draft[i] = QuestionReply(options = ApprovalAnswer.typed(it, options))
    }
}

@Composable
private fun QuestionBody(q: Json, reply: QuestionReply, update: (QuestionReply) -> Unit) {
    val options = q.rows("options")
    val multiple = q.optBoolean("multiSelect")
    val other = q.optBoolean("allowOther") || q.optBoolean("isOther")
    val motion = LocalMotion.current
    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.Top) {
        Text(q.str("question", q.str("header", q.id)), Modifier.weight(1f),
            fontSize = 16.sp, lineHeight = 24.sp, color = ink)
        if (multiple) Hint(ui("多选"), Modifier.padding(start = 8.dp, top = 3.dp))
    }
    val label = q.str("placeholder", ui("输入回答"))
    val secret = q.optBoolean("isSecret")
    if (options.isEmpty()) {
        Field(reply.other, label, secret = secret, multi = !secret) { update(reply.copy(other = it)) }
        return
    }
    val shape = CouiShape(18.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(palette.background)
        .border(0.5.dp, palette.outlineVariant.copy(alpha = .65f), shape)) {
        ChoiceGroup(multiple) {
            options.forEachIndexed { i, option ->
                val text = option.str("label")
                val selected = reply.options.selected(text, multiple)
                if (i > 0) QuestionDivider()
                val change = { update(reply.pick(text, multiple)) }
                val interaction = if (multiple)
                    Modifier.toggleable(selected, role = Role.Checkbox) { change() }
                else Modifier.selectable(selected, role = Role.RadioButton, onClick = change)
                val fill by animateFloatAsState(if (selected) .08f else 0f,
                    tween(if (motion) 140 else 0), label = "choice")
                Row(Modifier.fillMaxWidth().background(accent.copy(alpha = fill))
                    .then(interaction).heightIn(min = 48.dp).padding(horizontal = 13.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(text, color = if (selected) accent else ink, fontSize = 15.sp, lineHeight = 21.sp)
                        if (option.str("description").isNotBlank()) Hint(option.str("description"))
                    }
                    if (multiple) com.itos.coui.checkbox.Checkbox(checked = selected,
                        shape = CircleShape, borderShape = CircleShape)
                    else com.itos.coui.radiobutton.RadioButton(selected = selected)
                }
            }
        }
        if (other) {
            QuestionDivider()
            Row(Modifier.fillMaxWidth().toggleable(reply.writing, role = Role.Button) {
                update(reply.toggleOther(multiple))
            }.heightIn(min = 48.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(ui("其他，手动输入"), Modifier.weight(1f), color = if (reply.writing) accent else muted,
                    fontSize = 15.sp)
                Icon(if (reply.writing) I.Close else I.Add, null, Modifier.size(19.dp), tint = muted)
            }
            AnimatedVisibility(reply.writing,
                enter = if (motion) expandVertically() + fadeIn() else EnterTransition.None,
                exit = if (motion) shrinkVertically() + fadeOut() else ExitTransition.None) {
                val focus = remember { FocusRequester() }
                Field(reply.other, label, Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                    .focusRequester(focus), secret = secret, multi = !secret) { update(reply.copy(other = it)) }
                LaunchedEffect(Unit) { focus.requestFocus() }
            }
        }
    }
}

@Composable
private fun QuestionDivider() {
    Spacer(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(.5.dp).background(palette.outlineVariant))
}

@Composable
internal fun QuestionHistory(entry: Entry, answeredAsync: Boolean, highlight: String, pin: (Boolean) -> Unit) {
    val record = remember(entry, answeredAsync) { entry.questionRecord(answeredAsync) }
    var expanded by rememberSaveable(entry.id) { mutableStateOf(false) }
    LaunchedEffect(highlight) { if (highlight == entry.id) expanded = true }
    val label = when {
        record.answered -> ui("已回答")
        entry.toolStatus == "failed" || entry.toolStatus == "canceled" -> ui("未回答")
        else -> ui("问答记录")
    }
    StreamDisclosure(if (record.answered) I.CheckCircle else I.ChatBubbleOutline,
        listOf(label, record.summary).filter(String::isNotBlank).joinToString("  "),
        expanded, { expanded = !expanded })
    TranscriptDetails(expanded, pin) {
        SelectionContainer {
            Text(record.body, Modifier.padding(start = 26.dp, bottom = 8.dp),
                color = ink, fontSize = 15.sp, lineHeight = 22.sp)
        }
    }
}
