package com.kevinzonda.paseo.feature.git

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.core.protocol.DiscardVersion
import com.kevinzonda.paseo.core.protocol.discardReviewedFile
import com.kevinzonda.paseo.core.protocol.discardVersions
import com.kevinzonda.paseo.core.protocol.readReviewDiff
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.files.ExplorerPosition
import com.kevinzonda.paseo.feature.files.WorkspaceKey
import com.kevinzonda.paseo.feature.files.downloadFile
import com.kevinzonda.paseo.feature.media.blockUnits
import com.kevinzonda.paseo.navigation.LocalInsertReview
import com.kevinzonda.paseo.navigation.navigationRow
import com.kevinzonda.paseo.ui.keepPanelStill
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONArray

private fun PaseoModel.reviewKey(mode: String, baseRef: String?) =
    ReviewKey(
        WorkspaceKey(active?.uid.orEmpty(), workspaceId, space?.cwd ?: agent?.cwd.orEmpty()),
        agentId,
        mode,
        baseRef,
    )

@Composable
internal fun ReviewFiles(
    m: PaseoModel,
    cwd: String,
    mode: String,
    files: List<Json>,
    drawerList: LazyListState? = null,
    position: ExplorerPosition? = null,
    readOnly: Boolean = false,
    baseRef: String? = null,
    refresh: () -> Unit,
) {
    val client = m.daemon
    val scope = m.reviewKey(mode, baseRef)
    val workspaceBase = m.space?.str("baseBranch")
    if (scope.owner.cwd != cwd || client != null && client.host.uid != scope.owner.host) return
    if (client == null && !readOnly) return
    val draft = remember(scope) { m.explorer.review(scope) }
    val comments = draft.comments
    val canReview = !readOnly && scope.matches(m.agent) && m.info.reviewWriteAllowed()
    val locked = scope.owner in m.explorer.gitWrites
    var editor by remember(scope) { mutableStateOf<ReviewLine?>(null) }
    var summary by remember(scope) { mutableStateOf(false) }
    var discard by remember(scope, client) { mutableStateOf<Json?>(null) }
    var localOpen by remember(scope) { mutableStateOf(setOfNotNull(files.firstOrNull()?.str("path"))) }
    val open = if (position == null) localOpen else
        position.openChanges ?: setOfNotNull(files.singleOrNull()?.str("path"))
    // Keep one horizontal position per file, even when rows are recycled or a sibling opens.
    val diffs = remember(scope, files) {
        files.associateWith { file ->
            lazy(LazyThreadSafetyMode.NONE) { ReviewDiff(reviewHunks(file).flatten()) }
        }
    }
    if (locked && drawerList != null) BusyLine(Modifier.fillMaxWidth())
    if (!readOnly && comments.isNotEmpty())
        LinkButton(onClick = { summary = true }, modifier = Modifier.fillMaxWidth()) {
            Icon(I.RateReview, null, Modifier.size(18.dp), accent)
            Text(ui("  查看并发送 {0} 条评论", displayCount(comments.size)))
        }
    else if (!readOnly && files.isNotEmpty())
        Hint(
            when {
                !m.info.reviewWriteAllowed() -> ui("当前连接仅可查看改动")
                !canReview -> ui("从当前工作区的 Agent 打开改动即可评论")
                else -> ui("点按代码行添加评论，可跨文件汇总发送")
            },
            Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
        )
    LazyColumn(
        Modifier.fillMaxSize(),
        state = drawerList ?: rememberLazyListState(),
        contentPadding = PaddingValues(12.dp, 6.dp, 12.dp, 24.dp),
    ) {
        if (files.isEmpty()) item { Empty(I.DoneAll, ui("没有改动")) }
        files.forEach { file ->
            val path = file.str("path")
            val diff = if (path in open) diffs.getValue(file).value else null
            val hasLines = !diff?.lines.isNullOrEmpty()
            item("file:$path") {
                val shape = if (hasLines) reviewTop else CouiShape(18.dp)
                Column(
                    Modifier.navigationRow(this).padding(top = 10.dp)
                        .fillMaxWidth().clip(shape).background(palette.surface),
                ) {
                    Line(
                        if (diff != null) I.ExpandMore else I.ChevronRight,
                        path,
                        file.str("oldPath").let { if (it.isEmpty()) "" else ui("原路径 {0}", it) },
                        end = {
                            Text(
                                "+${displayCount(file.optLong("additions"))}",
                                Modifier.padding(horizontal = 6.dp), color = green, fontSize = 13.sp,
                            )
                            Text("−${displayCount(file.optLong("deletions"))}", color = palette.error, fontSize = 13.sp)
                            if (!readOnly && !locked && discardPaths(m.info, mode, file) != null) {
                                if (file.needsDiscardRevision() && !file.optBoolean("isDeleted"))
                                    Action(I.Download, ui("下载文件")) { m.downloadFile(cwd, path) }
                                Action(I.Undo, ui("放弃 {0} 的改动", path), tint = palette.error) {
                                    discard = file
                                }
                            }
                        },
                    ) {
                        val updated = if (path in open) open - path else open + path
                        if (position != null) position.openChanges = updated else localOpen = updated
                    }
                    if (hasLines)
                        Spacer(Modifier.fillMaxWidth().height(1.dp).background(palette.outlineVariant))
                    else if (diff != null)
                        Hint(
                            when (file.str("status")) {
                                "binary" -> ui("二进制文件")
                                "too_large" -> ui("文件过大，无法显示文本差异")
                                else -> ui("无文本差异")
                            },
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                }
            }
            if (diff != null) {
                reviewRows(diff, comments, canReview) { editor = it }
            }
        }
    }
    if (readOnly || client == null) return
    val line = editor
    if (line != null) {
        val existing = comments[line]
        var body by remember(line) { mutableStateOf(existing?.body.orEmpty()) }
        Sheet(if (existing == null) ui("添加评论") else ui("编辑评论"), { editor = null }) {
            Hint(line.location)
            Text(
                line.content, Modifier.padding(vertical = 10.dp),
                fontSize = 13.sp, fontFamily = FontFamily.Monospace,
            )
            Field(body, ui("写下审阅意见"), multi = true) { body = it }
            LocalInsertReview.current?.let { insert ->
                LinkButton(onClick = {
                    if (scope.matches(m.agent) && m.daemon === client) {
                        insert(line.location + " " + body.trim())
                        editor = null
                    }
                }) { Text(ui("引用到聊天草稿")) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (existing != null)
                    LinkButton(onClick = {
                        draft.remove(listOf(existing))
                        if (draft.comments.isEmpty()) summary = false
                        editor = null
                    }) { Text(ui("删除评论"), color = palette.error) }
                LinkButton(onClick = {
                    draft.save(line, body, if (summary) null else files)
                    editor = null
                }, enabled = body.isNotBlank()) { Text(ui("保存评论")) }
            }
        }
    } else if (summary && comments.isNotEmpty()) {
        val contexts = remember(files, comments) { reviewContexts(files, comments) }
        val sent = comments.values.filter { it.line in contexts }
        val message = reviewMessage(sent.size)
        val agent = m.agent
        val checks = rememberCoroutineScope()
        var checking by remember { mutableStateOf(false) }
        fun ready() = !checking && summary && editor == null && m.daemon === client &&
            scope == m.reviewKey(mode, baseRef) && scope.owner !in m.explorer.gitWrites &&
            (mode != "base" || workspaceBase == m.space?.str("baseBranch")) &&
            scope.matches(m.agent) && m.info.reviewWriteAllowed() && draft.comments === comments &&
            !m.sending && !m.uploading && !m.loading
        Sheet(ui("审阅反馈"), { summary = false }) {
            Hint(ui("发送给 {0}", agent?.title.orEmpty()))
            if (sent.isNotEmpty()) Text(message, Modifier.padding(vertical = 10.dp))
            comments.values.forEach { comment ->
                Line(
                    I.Comment,
                    comment.line.location,
                    comment.body,
                    end = {
                        if (comment.line !in contexts) Tag(ui("已失效"), palette.error)
                        Action(I.Edit, ui("编辑评论")) { editor = comment.line }
                    },
                )
            }
            if (sent.size != comments.size) Hint(ui("已变化或消失的行不会发送，相关评论将保留。"))
            Cta(
                if (checking) ui("正在核对评论…")
                else if (agent?.busy == true) ui("加入队列 {0} 条", displayCount(sent.size))
                else ui("发送 {0} 条反馈", displayCount(sent.size)),
                ready() && sent.isNotEmpty(),
                Modifier.padding(top = 12.dp),
            ) {
                if (!ready()) return@Cta
                checking = true
                checks.launch {
                    val latest = try {
                        client.readReviewDiff(cwd, mode, m.info, baseRef).verifiedContexts(sent, contexts)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        m.report(e)
                        return@launch
                    } finally {
                        checking = false
                    }
                    ensureActive()
                    if (!ready()) return@launch
                    summary = false
                    if (latest == null) {
                        m.error = ui("改动已变化，请刷新后重新确认")
                        refresh()
                        return@launch
                    }
                    m.send(
                        message,
                        JSONArray(),
                        JSONArray().put(scope.attachment(sent, latest)),
                        if (m.agent?.busy == true) "queue" else "interrupt",
                    ) { receipt ->
                        draft.remove(sent)
                        if (m.daemon === client && scope == m.reviewKey(mode, baseRef))
                            m.error = if (receipt.queued) ui("审阅反馈已加入队列") else ui("主机已接收审阅反馈")
                    }
                }
            }
        }
    }
    discard?.let { file ->
        val paths = discardPaths(m.info, mode, file) ?: return@let
        var versions by remember(file) {
            mutableStateOf<Map<String, DiscardVersion>?>(if (file.needsDiscardRevision()) null else emptyMap())
        }
        val expected = versions
        if (expected == null) {
            Sheet(ui("正在核对文件版本…"), { discard = null }) {
                Hint(paths.joinToString("\n"))
                BusyLine(Modifier.fillMaxWidth())
            }
            LaunchedEffect(file, client) {
                try {
                    versions = client.discardVersions(cwd, paths)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    discard = null
                    m.error = ui("无法核对文件版本，请在主机上检查后再放弃改动")
                }
            }
            return@let
        }
        Confirm(
            ui("放弃此文件的改动？"),
            paths.joinToString("\n", prefix = "$cwd\n") +
                ui("\n\n将移除暂存和未暂存的改动，新增文件会被删除。此操作无法撤销。"),
            { discard = null },
            ui("放弃改动"),
            dangerous = true,
        ) {
            fun current() = m.daemon === client && scope == m.reviewKey(mode, baseRef)
            if (!current() || scope.owner in m.explorer.gitWrites) return@Confirm
            m.explorer.gitWrites[scope.owner] = true
            m.act {
                try {
                    val fresh = client.readReviewDiff(cwd, mode, m.info)
                    if (!current()) return@act
                    val actual = if (expected.isEmpty()) expected else client.discardVersions(cwd, paths)
                    if (!current()) return@act
                    // Recheck the diff and revisions immediately before the destructive write.
                    client.discardReviewedFile(verifiedDiscard(m.info, scope, file, fresh, expected, actual))
                    if (current()) m.error = ui("已放弃所选文件的改动")
                } finally {
                    m.explorer.gitWrites.remove(scope.owner)
                    if (current()) refresh()
                }
            }
        }
    }
}

private val reviewTop = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
private val reviewBottom = RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp)

internal class ReviewDiff(val lines: List<ReviewLine>) {
    val horizontal = ScrollState(0)
    val digits = maxOf(3, (lines.maxOfOrNull { it.number ?: 0 } ?: 0).toString().length)
    val columns = lines.maxOfOrNull { blockUnits(it.content) } ?: 0
}

internal fun LazyListScope.reviewRows(
    diff: ReviewDiff,
    comments: Map<ReviewLine, ReviewComment>,
    enabled: Boolean,
    edit: (ReviewLine) -> Unit,
) {
    itemsIndexed(diff.lines, key = { index, line -> "row:$index:${line.path}" }) { index, line ->
        ReviewRow(diff, line, comments[line], enabled, index == diff.lines.lastIndex) { edit(line) }
    }
}

@Composable
private fun LazyItemScope.ReviewRow(
    diff: ReviewDiff,
    line: ReviewLine,
    comment: ReviewComment?,
    enabled: Boolean,
    last: Boolean,
    edit: () -> Unit,
) {
    val (marker, tint) = when (line.type) {
        "add" -> "+" to green
        "remove" -> "−" to palette.error
        "context" -> " " to ink
        else -> " " to muted
    }
    val number = line.number
    // All lazy rows must report the same scroll bounds, including short and unnumbered lines.
    // Soft-wrap exceptional minified lines before exceeding Android's layout/texture limits.
    val width = with(LocalDensity.current) {
        ((diff.columns * .63f * 12.sp.toPx()) + 12.dp.toPx()).coerceAtMost(8192f).toDp()
    }
    val gutter = with(LocalDensity.current) { 12.sp.toDp() * (.63f * (diff.digits + 3)) + 2.dp }
    val bg = when (line.type) {
        "context" -> palette.surface
        "header" -> palette.surfaceVariant
        else -> tint.copy(alpha = .09f)
    }
    Column(
        Modifier.navigationRow(this).fillMaxWidth()
            .then(if (last) Modifier.clip(reviewBottom) else Modifier)
            .background(palette.surface).background(bg)
            .clickable(enabled && number != null, onClickLabel = ui("评论此行"), onClick = edit)
            .padding(start = 9.dp, end = 9.dp, top = 4.dp, bottom = if (last) 11.dp else 4.dp),
    ) {
        Row(Modifier.fillMaxWidth()) {
            Text(
                number?.toString().orEmpty().padStart(diff.digits) + " $marker ",
                Modifier.width(gutter),
                color = if (line.type == "context") muted else tint,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                lineHeight = 19.sp,
                letterSpacing = 0.sp,
            )
            SelectionContainer(
                Modifier.weight(1f).keepPanelStill()
                    .horizontalScroll(diff.horizontal, overscrollEffect = null).width(width),
            ) {
                Text(
                    line.content,
                    color = tint,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 19.sp,
                    letterSpacing = 0.sp,
                )
            }
        }
        if (comment != null)
            Text(
                ui("评论 {0}", comment.body), Modifier.padding(vertical = 5.dp),
                color = accent, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
    }
}
