package com.kevinzonda.paseo

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

@Composable
fun FilesScreen(m: PaseoModel, previewPath: String? = null, onExit: () -> Unit = { m.back() }) {
    val cwd = m.space?.cwd ?: m.agent?.cwd ?: return
    var path by rememberSaveable(cwd, previewPath) { mutableStateOf(previewPath ?: ".") }
    var file by rememberSaveable(cwd, previewPath) { mutableStateOf(previewPath != null) }
    var version by remember { mutableIntStateOf(0) }
    var target by remember { mutableStateOf<Json?>(null) }
    var creating by remember { mutableStateOf("") }
    var dirty by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    fun up() {
        if (path == "." || previewPath != null) onExit()
        else {
            path = path.replace('\\', '/').substringBeforeLast('/', ".")
            file = false
            search = ""
        }
    }
    fun leave() {
        if (dirty) discard = true else up()
    }
    BackHandler { leave() }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(9.dp), verticalAlignment = Alignment.CenterVertically) {
            Action(I.ArrowBack, if (previewPath != null) "返回文件树" else "上一级") { leave() }
            Column(Modifier.weight(1f)) {
                Text(
                    if (file) path.substringAfterLast('/') else "文件",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 20.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (path == ".") cwd else path,
                    color = muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 12.sp,
                )
            }
            if (!file) {
                Action(I.CreateNewFolder, "新建文件夹") { creating = "directory" }
                Action(I.NoteAdd, "新建文件") { creating = "file" }
                Action(I.Refresh, "刷新") { version++ }
            }
        }
        Request(
            m,
            cwd,
            path,
            file,
            version,
            hold = file,
            load = { c ->
                c.rpc(
                    "file_explorer_request",
                    json(
                        "cwd" to cwd,
                        "path" to path,
                        "mode" to if (file) "file" else "list",
                        "acceptBinary" to false,
                        "maxBytes" to 4194304,
                    ),
                )
            },
        ) { result ->
            if (!file) {
                val list =
                    result
                        .obj("directory")
                        .rows("entries")
                        .filter { it.str("name").contains(search, true) }
                        .sortedWith(
                            compareBy<Json> { it.str("kind") != "directory" }
                                .thenBy { it.str("name").lowercase() }
                        )
                Field(search, "筛选当前目录", Modifier.padding(horizontal = 16.dp)) { search = it }
                LazyColumn(Modifier.fillMaxSize().padding(top = 10.dp)) {
                    items(list, key = { it.str("path") }) { entry ->
                        val folder = entry.str("kind") == "directory"
                        Line(
                            if (folder) I.Folder else I.Description,
                            entry.str("name"),
                            color = if (folder) accent else ink,
                            end = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (!folder) Hint(sizeLabel(entry.optLong("size")))
                                    Action(I.MoreHoriz, "文件操作", Modifier.size(35.dp), muted) {
                                        target = entry
                                    }
                                }
                            },
                        ) {
                            file = !folder
                            path = entry.getString("path")
                            search = ""
                        }
                    }
                    if (list.isEmpty()) item { Empty(I.FolderOpen, "没有文件") }
                }
            } else {
                val data = result.obj("file")
                when (data.str("kind")) {
                    "text" -> {
                        val text = data.optString("content", "")
                        var editing by remember(data) { mutableStateOf(false) }
                        var content by remember(data) { mutableStateOf(text) }
                        var save by remember { mutableStateOf(false) }
                        val clip = LocalClipboardManager.current
                        Row(
                            Modifier.padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Hint(sizeLabel(data.optLong("size")), Modifier.weight(1f))
                            Action(I.ContentCopy, "复制") {
                                clip.setText(AnnotatedString(content))
                                m.error = "已复制"
                            }
                            if (
                                !editing &&
                                    !data.isNull("content") &&
                                    !data.optBoolean("truncated") &&
                                    text.length < 400000 &&
                                    data.str("modifiedAt").isNotEmpty()
                            )
                                Action(I.Edit, "编辑文件") { editing = true }
                            if (editing)
                                LinkButton(
                                    enabled = dirty && m.daemon != null,
                                    onClick = { save = true },
                                ) {
                                    Text("保存")
                                }
                        }
                        if (editing) {
                            BasicTextField(
                                content,
                                {
                                    content = it
                                    dirty = it != text
                                },
                                Modifier.fillMaxSize().background(palette.surface).padding(14.dp),
                                textStyle =
                                    TextStyle(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 14.sp,
                                        color = ink,
                                    ),
                                cursorBrush = SolidColor(accent),
                            )
                        } else {
                            if (data.optBoolean("truncated")) Hint("文件较大，仅显示部分内容。")
                            val lines = remember(text) { text.lines() }
                            SelectionContainer {
                                LazyColumn(
                                    Modifier.fillMaxSize()
                                        .background(palette.surface)
                                        .padding(horizontal = 10.dp)
                                ) {
                                    itemsIndexed(lines) { i, line ->
                                        Row {
                                            Text(
                                                (i + 1).toString(),
                                                Modifier.width(41.dp),
                                                color = muted,
                                                fontSize = 12.sp,
                                                fontFamily = FontFamily.Monospace,
                                            )
                                            Text(
                                                line,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 13.sp,
                                                lineHeight = 19.sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (save)
                            Confirm("保存到主机？", path, { save = false }, "保存") {
                                m.act {
                                    m.client()
                                        .rpc(
                                            "fs.file.write.request",
                                            json(
                                                "cwd" to cwd,
                                                "path" to path,
                                                "content" to content,
                                                "expectedModifiedAt" to data.str("modifiedAt"),
                                                "expectedRevision" to
                                                    data.str("revision").ifBlank { null },
                                            ),
                                        )
                                    editing = false
                                    dirty = false
                                    version++
                                }
                            }
                    }
                    "image" -> {
                        val bmp = remember(data) { decodePreview(data) }
                        if (bmp != null) Image(bmp, path, Modifier.fillMaxSize())
                        else Empty(I.Image, "无法预览图片")
                    }
                    else -> Empty(I.InsertDriveFile, "无法预览二进制文件", data.str("mimeType"))
                }
            }
        }
    }
    target?.let { entry ->
        FileOperations(m, cwd, entry, { target = null }, { m.back() }) { version++ }
    }
    if (creating.isNotEmpty()) CreateEntry(m, cwd, path, creating, { creating = "" }) { version++ }
    if (discard)
        Confirm("放弃未保存的修改？", path, { discard = false }, "放弃") {
            dirty = false
            up()
        }
}

@Composable
internal fun FileOperations(
    m: PaseoModel,
    cwd: String,
    entry: Json,
    dismiss: () -> Unit,
    toChat: () -> Unit,
    onChanged: () -> Unit,
) {
    var op by remember { mutableStateOf("") }
    val name = entry.str("name")
    val selectedPath = entry.str("path")
    val close = {
        dismiss()
        op = ""
    }
    fun apply(operation: String, newName: String? = null) {
        m.act {
            m.client()
                .rpc(
                    "fs.entry.$operation.request",
                    json("cwd" to cwd, "path" to selectedPath, "name" to newName),
                )
            onChanged()
        }
    }
    when (op) {
        "rename" -> Prompt("重命名", name, close = close) { apply("rename", it) }
        "delete" ->
            Confirm("删除主机上的文件或目录？", "此操作会删除 " + selectedPath + " 及其内容，无法在这里撤销。", close, "删除") {
                apply("delete")
            }
        else ->
            Sheet(name, close) {
                if (m.agent != null)
                    Line(I.AlternateEmail, "插入聊天") {
                        m.insertText = "@" + selectedPath + " "
                        close()
                        toChat()
                    }
                Line(I.Edit, "重命名") { op = "rename" }
                Line(I.ContentCopy, "创建副本") {
                    apply("duplicate")
                    close()
                }
                Line(I.DeleteOutline, "删除", color = palette.error) { op = "delete" }
            }
    }
}

@Composable
internal fun CreateEntry(
    m: PaseoModel,
    cwd: String,
    path: String,
    creating: String,
    dismiss: () -> Unit,
    onChanged: () -> Unit,
) {
    Prompt(
        (if (creating == "file") "新建文件" else "新建文件夹") + if (path == ".") "" else " · $path",
        placeholder = "名称",
        close = dismiss,
    ) { name ->
        val kind = creating
        m.act {
            m.client()
                .rpc(
                    "fs.entry.create.request",
                    json("cwd" to cwd, "parentPath" to path, "kind" to kind, "name" to name),
                )
            onChanged()
        }
    }
}

fun decodePreview(data: Json): ImageBitmap? = runCatching {
    require(data.str("kind") == "image")
    val bytes = data.getString("content").bytes64()
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    opts.inJustDecodeBounds = false
    while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize.coerceAtLeast(1) > 1800) opts
        .inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts).asImageBitmap()
}
    .getOrNull()

fun sizeLabel(bytes: Long) =
    when {
        bytes >= 1048576 -> "%.1f MB".format(bytes / 1048576.0)
        bytes >= 1024 -> "%.1f KB".format(bytes / 1024.0)
        else -> "$bytes B"
    }

@Composable
fun GitScreen(m: PaseoModel) {
    val cwd = m.space?.cwd ?: m.agent?.cwd ?: return
    var refresh by remember { mutableIntStateOf(0) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var action by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun run(op: String, message: String = "") {
        busy = true
        m.act {
            try {
                val fields = json("cwd" to cwd)
                if (op == "commit") fields.put("message", message).put("addAll", true)
                m.client().rpc("checkout_" + op + "_request", fields, 180000)
                m.error = "Git 操作完成"
                refresh++
            } finally {
                busy = false
            }
        }
    }
    Screen(m, "Git 与改动", buttons = { Action(I.Refresh, "刷新") { refresh++ } }) {
        Request(
            m,
            cwd,
            refresh,
            load = { it.rpc("checkout_status_request", json("cwd" to cwd)) },
        ) { status ->
            if (!status.optBoolean("isGit")) {
                Empty(I.Folder, "当前目录不是 Git 仓库")
                return@Request
            }
            Panel(Modifier.padding(horizontal = 14.dp)) {
                Line(
                    I.AccountTree,
                    status.str("currentBranch", "Detached HEAD"),
                    status.str("upstreamRef", cwd),
                    end = { Tag(if (status.optBoolean("isDirty")) "有改动" else "干净") },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    listOf("commit" to "提交", "pull" to "拉取", "push" to "推送").forEach { (op, title)
                        ->
                        LinkButton(
                            onClick = { action = op },
                            enabled =
                                !busy &&
                                    (if (op == "commit") status.optBoolean("isDirty")
                                    else status.optBoolean("hasRemote")),
                        ) {
                            Text(title)
                        }
                    }
                }
            }
            if (busy) BusyLine(Modifier.fillMaxWidth())
            SelectRow("对比", listOf("本地", "基线", "历史", "PR"), tab) { tab = it }
            if (tab == 3) {
                PullRequest(m, cwd, refresh) { refresh++ }
                return@Request
            }
            Request(
                m,
                cwd,
                tab,
                refresh,
                load = { c ->
                    if (tab == 2) c.rpc("checkout.commits.list.request", json("cwd" to cwd))
                    else {
                        val result =
                            c.rpc(
                                "subscribe_checkout_diff_request",
                                json(
                                    "cwd" to cwd,
                                    "compare" to
                                        json("mode" to if (tab == 1) "base" else "uncommitted"),
                                ),
                            )
                        result
                            .optString("subscriptionId")
                            .takeIf { it.isNotBlank() }
                            ?.let { sub ->
                                m.act {
                                    c.rpc(
                                        "subscription.release.request",
                                        json("subscriptionId" to sub),
                                    )
                                }
                            }
                        result
                    }
                },
            ) { result ->
                LazyColumn(
                    Modifier.fillMaxSize().padding(horizontal = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (tab == 2) {
                        val commits = result.rows("commits")
                        if (commits.isEmpty()) item { Empty(I.History, "没有提交记录") }
                        items(commits) { commit ->
                            var expanded by remember(commit) { mutableStateOf(false) }
                            Panel {
                                Line(
                                    I.Commit,
                                    commit.str("subject"),
                                    commit.str("shortSha") + " · " + commit.str("authorName"),
                                ) {
                                    expanded = !expanded
                                }
                                if (expanded)
                                    commit.rows("files").forEach { f ->
                                        Line(
                                            I.Description,
                                            f.str("path"),
                                            "+${f.optInt("additions")}  −${f.optInt("deletions")}",
                                        )
                                    }
                            }
                        }
                    } else {
                        val files = result.rows("files")
                        if (files.isEmpty()) item { Empty(I.DoneAll, "没有改动") }
                        files.forEachIndexed { i, f ->
                            item(f.str("path")) { DiffFile(f, i == 0) }
                        }
                    }
                }
            }
        }
    }
    if (action == "commit")
        Prompt("暂存并提交全部改动", placeholder = "提交说明", close = { action = "" }) { run("commit", it) }
    if (action == "pull" || action == "push") {
        val selected = action
        Confirm(if (selected == "pull") "拉取远端更新？" else "推送当前分支？", cwd, { action = "" }) {
            run(selected)
        }
    }
}

@Composable
private fun PullRequest(m: PaseoModel, cwd: String, version: Int, refresh: () -> Unit) {
    val handler = LocalUriHandler.current
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var base by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    Request(m, cwd, version, load = { it.rpc("checkout_pr_status_request", json("cwd" to cwd)) }) {
        p ->
        val status = p.optJSONObject("status")
        Form {
            if (status != null) {
                Panel {
                    Line(
                        I.Merge,
                        status.str("title"),
                        status.str("headRefName") + " → " + status.str("baseRefName"),
                        end = { Tag(status.str("state")) },
                    )
                    Line(I.OpenInNew, "在浏览器中打开", status.str("url")) {
                        val url = status.str("url")
                        if (url.startsWith("https://"))
                            runCatching { handler.openUri(url) }.onFailure { m.error = "无法打开链接" }
                    }
                }
                Section("检查 · " + status.str("checksStatus", status.str("mergeable")))
                Panel {
                    status.rows("checks").forEach { check ->
                        Line(I.TaskAlt, check.str("name"), check.str("status"))
                    }
                }
            } else if (p.optBoolean("githubFeaturesEnabled")) {
                Section("创建拉取请求")
                Field(title, "标题") { title = it }
                Field(base, "目标分支（可选）", Modifier.padding(vertical = 12.dp)) { base = it }
                Field(body, "说明", multi = true) { body = it }
                Cta(
                    if (busy) "正在创建…" else "创建 PR",
                    !busy && title.isNotBlank(),
                    Modifier.padding(top = 12.dp),
                ) {
                    confirm = true
                }
            } else Empty(I.Merge, "主机尚未启用拉取请求", p.str("authState", "请检查远程仓库和主机授权"))
        }
    }
    if (confirm)
        Confirm("发布拉取请求？", "主机可能会推送当前分支并在远程仓库创建 PR。\n$title", { confirm = false }, "发布") {
            busy = true
            m.act {
                try {
                    val p =
                        m.client()
                            .rpc(
                                "checkout_pr_create_request",
                                json(
                                    "cwd" to cwd,
                                    "title" to title,
                                    "body" to body.ifBlank { null },
                                    "baseRef" to base.trim().ifBlank { null },
                                ),
                                120000,
                            )
                    m.error = p.str("url", "已创建 PR")
                    refresh()
                } finally {
                    busy = false
                }
            }
        }
}

@Composable
fun DiffFile(f: Json, initial: Boolean) {
    var open by remember(f.str("path")) { mutableStateOf(initial) }
    Panel {
        Line(
            if (open) I.ExpandMore else I.ChevronRight,
            f.str("path"),
            end = { Tag("+${f.optInt("additions")}  −${f.optInt("deletions")}", green) },
        ) {
            open = !open
        }
        if (open) {
            val hunks = f.rows("hunks")
            if (hunks.isEmpty())
                Hint(
                    when (f.str("status")) {
                        "binary" -> "二进制文件"
                        "too_large" -> "文件过大，无法显示文本差异"
                        else -> "无文本差异"
                    },
                    Modifier.padding(14.dp),
                )
            val fg = ink
            val plus = green
            val minus = palette.error
            val head = muted
            val lines =
                remember(f, fg) {
                    buildAnnotatedString {
                        var count = 0
                        for (hunk in hunks) for (line in hunk.rows("lines")) {
                            if (++count > 1600) {
                                append("… 仅显示前 1600 行")
                                return@buildAnnotatedString
                            }
                            val (prefix, tint) =
                                when (line.str("type")) {
                                    "add" -> "+ " to plus
                                    "del",
                                    "remove",
                                    "delete" -> "− " to minus
                                    "header" -> "" to head
                                    else -> "  " to fg
                                }
                            withStyle(
                                SpanStyle(
                                    color = tint,
                                    background =
                                        if (tint == fg) Color.Transparent
                                        else tint.copy(alpha = .08f),
                                )
                            ) {
                                append(prefix + line.str("content").take(4000) + "\n")
                            }
                        }
                    }
                }
            SelectionContainer {
                Text(
                    lines,
                    Modifier.padding(12.dp)
                        .keepPanelStill()
                        .horizontalScroll(rememberScrollState()),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 19.sp,
                )
            }
        }
    }
}
