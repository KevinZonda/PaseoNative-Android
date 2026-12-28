package com.kevinzonda.paseo

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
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
import com.itos.coui.shape.CouiShape
import kotlinx.coroutines.*

@Composable
fun FilesScreen(m: PaseoModel, previewPath: String? = null, onExit: () -> Unit = { m.back() }) {
    val cwd = m.space?.cwd ?: m.agent?.cwd ?: return
    key(m.active?.uid, m.workspaceId, cwd, previewPath) {
        FilesContent(m, cwd, previewPath, onExit)
    }
}

@Composable
private fun WorkspaceFileMedia(m: PaseoModel, target: RichTarget) {
    val label = target.path.substringAfterLast('/')
    if (target.kind == RichKind.IMAGE) {
        FileImagePreview(m, target, label, Modifier.fillMaxSize().padding(12.dp))
    } else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        RichMedia(m, target, label, showDownload = false)
    }
}

@Composable
internal fun FilesContent(m: PaseoModel, cwd: String, previewPath: String?, onExit: () -> Unit) {
    var path by rememberSaveable(cwd, previewPath) { mutableStateOf(previewPath ?: ".") }
    var file by rememberSaveable(cwd, previewPath) { mutableStateOf(previewPath != null) }
    var version by remember { mutableIntStateOf(0) }
    var target by remember { mutableStateOf<Json?>(null) }
    var oversized by remember(cwd) { mutableStateOf<String?>(null) }
    oversized?.let { DownloadInstead(m, cwd, it) { oversized = null } }
    var creating by remember { mutableStateOf("") }
    val editKey = WorkspaceKey(m.active?.uid.orEmpty(), m.workspaceId, cwd) to path
    val edits = m.explorer.edits
    val draft = if (file) edits[editKey] else null
    val dirty = draft?.dirty == true
    val saving = draft?.saving == true
    var numbers by rememberSaveable(path) { mutableStateOf(true) }
    var offlinePreview by remember(editKey, m.daemon) { mutableStateOf<Json?>(null) }
    fun finishEdit() {
        if (draft != null && edits[editKey] === draft) edits.remove(editKey)
    }
    fun cancelEdit() {
        if (draft != null && m.daemon == null && !m.rich.refused)
            offlinePreview = json("file" to draft.base)
        finishEdit()
    }
    DisposableEffect(editKey, draft) {
        onDispose { if (draft != null && !draft.dirty && !draft.saving) finishEdit() }
    }
    var discard by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    fun up() {
        finishEdit()
        if (path == "." || previewPath != null) onExit()
        else {
            path = path.replace('\\', '/').substringBeforeLast('/', ".")
            file = false
            search = ""
        }
    }
    fun leave() {
        if (saving) return
        if (dirty) discard = true else up()
    }
    val local = previewPath == null && path != "."
    BackHandler(LocalPageActive.current && dirty) { leave() }
    Column(
        Modifier.fillMaxSize().paneBack(local && !dirty, ::leave)
            .statusBarsPadding().navigationBarsPadding().imePadding()
    ) {
        Row(Modifier.fillMaxWidth().padding(9.dp), verticalAlignment = Alignment.CenterVertically) {
            Action(I.ArrowBack, if (previewPath != null) ui("返回文件树") else ui("上一级")) { leave() }
            Column(Modifier.weight(1f)) {
                Text(
                    if (file) path.substringAfterLast('/') else ui("文件"),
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
            if (previewPath != null) FilePanelWidthAction()
            if (!file) {
                Action(I.CreateNewFolder, ui("新建文件夹")) { creating = "directory" }
                Action(I.NoteAdd, ui("新建文件")) { creating = "file" }
                Action(I.Refresh, ui("刷新")) { version++ }
            } else if (!dirty && m.daemon != null && !m.rich.refused) {
                Action(I.Download, ui("下载文件")) { m.downloadFile(cwd, path) }
            }
        }
        // Both standalone browsing and command search enter here. Known media must
        // go through the bounded authenticated binary transport before any text RPC.
        val media = remember(cwd, path, file) { if (file) workspaceMediaTarget(path, cwd) else null }
        if (media != null) {
            WorkspaceFileMedia(m, media)
            return@Column
        }
        suspend fun readEntry(c: Daemon): Json =
            try {
                c.rpc(
                    "file_explorer_request",
                    json(
                        "cwd" to cwd,
                        "path" to path,
                        "mode" to if (file) "file" else "list",
                        "acceptBinary" to false,
                        "maxBytes" to FILE_PREVIEW_LIMIT,
                    ),
                )
            } catch (e: java.io.IOException) {
                if (!file || e.message?.contains("too large", ignoreCase = true) != true) throw e
                json("tooLarge" to true)
            }
        val display: @Composable (Json) -> Unit = display@ { result ->
            if (!file) {
                val entries = remember(result, cwd, path) {
                    normalizeEntries(result.obj("directory").rows("entries"), cwd, path)
                        .sortedWith(compareBy<ExplorerEntry> { !it.directory }.thenBy { it.name.lowercase() })
                }
                val list = entries.filter { it.name.contains(search, true) }
                SearchField(search, ui("筛选当前目录")) { search = it }
                LazyColumn(Modifier.fillMaxSize().padding(top = 10.dp)) {
                    items(list, key = { it.path }) { entry ->
                        val folder = entry.directory
                        Line(
                            if (folder) I.Folder else I.Description,
                            entry.name,
                            color = if (folder) accent else ink,
                            end = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (!folder) Hint(sizeLabel(entry.size))
                                    Action(I.MoreHoriz, ui("文件操作"), Modifier.size(44.dp), muted) {
                                        target = entry.asJson()
                                    }
                                }
                            },
                        ) {
                            if (!folder && exceedsPreview(entry.size)) {
                                oversized = entry.path
                            } else {
                                file = !folder
                                path = entry.path
                                search = ""
                            }
                        }
                    }
                    if (list.isEmpty()) item { Empty(I.FolderOpen, ui("没有文件")) }
                }
            } else {
                var snapshot by remember(result) { mutableStateOf(result) }
                val data = snapshot.obj("file")
                val html = isHtmlDocument(path, data.str("mimeType"))
                var reload by remember(result) { mutableIntStateOf(0) }
                if (html && draft == null && !m.rich.refused) {
                    val client = m.daemon
                    WatchHtmlFile(client, cwd, path, data) { reload++ }
                    LaunchedEffect(reload) {
                        if (reload == 0 || client == null) return@LaunchedEffect
                        try {
                            val next = readEntry(client)
                            if (client === m.daemon && edits[editKey] == null && !m.rich.refused) snapshot = next
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (client === m.daemon) m.report(e)
                        }
                    }
                }
                if (snapshot.optBoolean("tooLarge") || exceedsPreview(data.optLong("size"))) {
                    Line(I.Download, ui("下载文件"), ui("文件超过 2 MB，不支持预览")) {
                        m.downloadFile(cwd, path)
                    }
                    return@display
                }
                val typed = remember(data) { workspaceMediaTarget(path, cwd, data.str("mimeType")) }
                if (typed != null) {
                    WorkspaceFileMedia(m, typed)
                    return@display
                }
                when (data.str("kind")) {
                    "text" -> {
                        val text = data.optString("content", "")
                        val lines = remember(text) { BlockLines(text, splitLong = true) }
                        val position = rememberFilePosition(m, path, 0, lines.count)
                        var save by remember(m.daemon) { mutableStateOf(false) }
                        var cancel by remember { mutableStateOf(false) }
                        val editing = draft
                        val canEdit = !data.isNull("content") && !data.optBoolean("truncated") &&
                            text.length < 400000 && data.str("modifiedAt").isNotEmpty()
                        val sourceView: @Composable () -> Unit = {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)
                                    .clip(CouiShape(22.dp)).background(palette.surface)
                                    .padding(start = 14.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    when {
                                        saving -> ui("正在保存…")
                                        dirty -> ui("未保存")
                                        editing != null -> ui("编辑文件")
                                        else -> sizeLabel(data.optLong("size"))
                                    },
                                    Modifier.weight(1f), color = if (dirty) accent else muted,
                                    fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                BlockButton(BlockGlyph.Numbers, numbers) { numbers = !numbers }
                                FileTextExport(m, path, text, editing)
                                if (editing == null) {
                                    if (canEdit && offlinePreview == null) Action(I.Edit, ui("编辑文件"), tint = accent) {
                                        val row = position.firstVisibleItemIndex.coerceIn(0, lines.count - 1)
                                        edits[editKey] = FileDraft(data, lines.start(row))
                                    }
                                } else if (!saving) {
                                    Action(I.Close, ui("取消")) {
                                        if (dirty) cancel = true else cancelEdit()
                                    }
                                    LinkButton(
                                        enabled = dirty && m.daemon != null && !m.rich.refused,
                                        onClick = { save = true },
                                    ) { Text(ui("保存")) }
                                }
                            }
                            if (editing == null) {
                                if (m.daemon == null) Hint(ui("已离线，状态可能已变化"), Modifier.padding(horizontal = 14.dp))
                                if (data.optBoolean("truncated")) Hint(ui("文件较大，仅显示部分内容。"))
                                FileTextReader(
                                    position, lines.count, Modifier.fillMaxSize().background(palette.surface),
                                    numbers = numbers, lineNumber = lines::lineNumber, line = lines::text,
                                )
                            } else {
                                if (m.daemon == null) Hint(ui("主机已离线"), Modifier.padding(horizontal = 14.dp))
                                FileTextEditor(editing, numbers, saving)
                                if (cancel)
                                    Confirm(ui("放弃未保存的修改？"), path, { cancel = false }, ui("放弃"),
                                        dangerous = true) { cancelEdit() }
                                if (save)
                                    Confirm(ui("保存到主机？"), path, { save = false }, ui("保存")) {
                                        val client = m.daemon
                                        if (client == null || m.rich.refused || client.host.uid != editKey.first.host ||
                                            m.active?.uid != editKey.first.host || m.workspaceId != editKey.first.workspace ||
                                            m.richCwd != cwd || edits[editKey] !== editing || editing.saving) {
                                            m.error = ui("请先连接并授权当前主机")
                                            return@Confirm
                                        }
                                        val request = editing.writeRequest(cwd, editKey.second)
                                        editing.saving = true
                                        m.act {
                                            try {
                                                client.rpc("fs.file.write.request", request)
                                                finishEdit()
                                            } finally {
                                                editing.saving = false
                                            }
                                        }
                                    }
                            }
                        }
                        if (html && editing == null && offlinePreview == null &&
                            !data.optBoolean("truncated") && !data.isNull("content"))
                            HtmlViewer(
                                text, path.substringAfterLast('/'),
                                refresh = { reload++ }, sourceContent = sourceView,
                            )
                        else sourceView()
                    }
                    "image" -> {
                        val bmp = remember(data) { decodePreview(data) }
                        if (bmp != null) {
                            var controls by remember(data) { mutableStateOf(true) }
                            ZoomableImage(toggle = { controls = !controls }, chromeVisible = controls) { image, aspect ->
                                LaunchedEffect(bmp) { aspect(bmp.width.toFloat() / bmp.height) }
                                Image(bmp, path, image)
                            }
                        } else Empty(I.Image, ui("无法预览图片"))
                    }
                    else -> Empty(I.InsertDriveFile, ui("无法预览二进制文件"), data.str("mimeType"))
                }
            }
        }
        // The draft remains editable and copyable even if the host or original file disappears.
        // Only a cancelled offline edit falls back to its original, read-only snapshot.
        // Changing paths, reconnecting or successfully saving always starts a fresh read.
        val fallback = offlinePreview?.takeIf { m.daemon == null && !m.rich.refused }
        when {
            draft != null -> display(remember(draft) { json("file" to draft.base) })
            fallback != null -> display(fallback)
            else -> Request(m, cwd, path, file, version, hold = file, load = ::readEntry, body = display)
        }
    }
    target?.let { entry ->
        FileOperations(m, cwd, entry, { target = null }, { m.back() }) { version++ }
    }
    if (creating.isNotEmpty()) CreateEntry(m, cwd, path, creating, { creating = "" }) { version++ }
    if (discard)
        Confirm(ui("放弃未保存的修改？"), path, { discard = false }, ui("放弃"), dangerous = true) {
            up()
        }
}

@Composable
internal fun FileTextExport(m: PaseoModel, path: String, text: String, draft: FileDraft?) {
    val content = draft?.field?.text ?: text
    if (content.length <= BLOCK_CLIP_LIMIT) {
        val copy = rememberBlockCopy(content.toString())
        Action(I.ContentCopy, ui("复制")) { copy(BlockCopyFormat.Markdown) }
        return
    }
    // The editor accepts more text than the Android clipboard can safely transfer.
    // Freeze exactly what was visible on tap. Exporting never clears the pending host edit.
    val resolver = LocalContext.current.contentResolver
    val name = path.safeAttachmentName()
    var pending by remember(path, draft) { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val source = pending
        pending = null
        if (source != null && uri != null) m.act {
            withContext(Dispatchers.IO) {
                resolver.saveDocument(name, DownloadDestination.Document("text/plain") { uri }) {
                    it.write(source.toByteArray(Charsets.UTF_8))
                }
            }
            m.notice = AppNotice(ui("已保存"))
        }
    }
    Action(I.Download, ui("另存为副本"), enabled = pending == null) {
        pending = content.toString()
        runCatching { save.launch(name) }.onFailure {
            pending = null
            m.error = ui("无法打开保存位置")
        }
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
        "editor" -> RemoteEditorPicker(m, cwd, selectedPath, close)
        "rename" -> Prompt(ui("重命名"), name, close = close) { apply("rename", it) }
        "delete" ->
            Confirm(ui("删除主机上的文件或目录？"), ui("此操作会删除 ") + selectedPath + ui(" 及其内容，无法在这里撤销。"), close, ui("删除"), dangerous = true) {
                apply("delete")
            }
        else ->
            Sheet(name, close) {
                if (m.info.canUseRemoteEditor())
                    Line(I.Computer, ui("在主机编辑器中打开")) { op = "editor" }
                if (entry.str("kind") == "file")
                    Line(I.Download, ui("下载文件")) {
                        close()
                        m.downloadFile(cwd, selectedPath)
                    }
                if (m.agent != null)
                    Line(I.AlternateEmail, ui("插入聊天")) {
                        m.insertText = "@" + selectedPath + " "
                        close()
                        toChat()
                    }
                Line(I.Edit, ui("重命名")) { op = "rename" }
                Line(I.ContentCopy, ui("创建副本")) {
                    apply("duplicate")
                    close()
                }
                Line(I.DeleteOutline, ui("删除"), color = palette.error) { op = "delete" }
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
        (if (creating == "file") ui("新建文件") else ui("新建文件夹")) + if (path == ".") "" else "  $path",
        placeholder = ui("名称"),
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
    key(m.daemon, m.workspaceId, cwd) { GitDetails(m, cwd) }
}

internal class PrDraft {
    var title by mutableStateOf("")
    var body by mutableStateOf("")
    var base by mutableStateOf("")

    fun clear() {
        title = ""
        body = ""
        base = ""
    }
}

@Composable
private fun GitDetails(m: PaseoModel, cwd: String) {
    var refresh by remember { mutableIntStateOf(0) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val owner = WorkspaceKey(m.active?.uid.orEmpty(), m.workspaceId, cwd)
    val busy = owner in m.explorer.gitWrites
    var fileDiff by remember { mutableStateOf<Pair<String, String>?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    Screen(m, ui("Git 与改动"), buttons = {
        if (refreshing) Spinner(Modifier.size(22.dp), strokeWidth = 2.dp)
        else Action(I.Refresh, ui("刷新")) {
            val client = m.daemon
            if (client == null || !m.info.obj("features").optBoolean("checkoutRefresh")) refresh++
            else {
                refreshing = true
                m.act {
                    try {
                        client.refreshGit(cwd)
                        refresh++
                    } finally {
                        refreshing = false
                    }
                }
            }
        }
    }) {
        Request(
            m,
            cwd,
            refresh,
            busy,
            m.space?.str("baseBranch"),
            m.space?.str("branch"),
            load = { it.rpc("checkout_status_request", json("cwd" to cwd)) },
        ) { status ->
            if (!status.optBoolean("isGit")) {
                Empty(I.Folder, ui("当前目录不是 Git 仓库"))
                return@Request
            }
            val submit: (GitWrite) -> Unit = { write ->
                m.writeGit(owner, status, write) { refresh++ }
            }
            val drafts = m.explorer.gitDraft(owner, status.str("currentBranch"))
            Panel(Modifier.padding(horizontal = 14.dp)) {
                Line(
                    I.AccountTree,
                    status.str("currentBranch", "Detached HEAD"),
                    status.str("upstreamRef", cwd),
                    end = { Tag(if (status.optBoolean("isDirty")) ui("有改动") else ui("干净")) },
                )
                GitActions(m, cwd, status, busy, drafts.commit, submit)
            }
            if (busy) BusyLine(Modifier.fillMaxWidth())
            SelectRow(ui("对比"), listOf(ui("本地"), ui("基线"), ui("历史"), "PR"), tab) { tab = it }
            if (tab == 3) {
                PullRequest(m, cwd, refresh, status, drafts.pr, busy, submit)
                return@Request
            }
            val mode = if (tab == 1) "base" else "uncommitted"
            val baseRef = if (tab == 1) status.reviewBaseRef() else null
            if (tab == 1) {
                m.space?.let { work ->
                    WorkspaceBaseEntry(m, work, busy || refreshing, status) { refresh++ }
                }
                if (status.has("comparisonBaseRef") && baseRef == null) {
                    Empty(I.AccountTree, ui("无法对比，请选择有效的基准分支"))
                    return@Request
                }
            }
            Request(
                m,
                cwd,
                tab,
                baseRef,
                refresh,
                load = { c ->
                    if (tab == 2) c.rpc("checkout.commits.list.request", json("cwd" to cwd))
                    else c.readReviewDiff(cwd, mode, m.info, baseRef)
                },
            ) { result ->
                if (tab != 2) {
                    if (result.optBoolean("diffTooLarge"))
                        Empty(I.ErrorOutline, ui("改动过大，主机无法返回完整差异"))
                    else
                        ReviewFiles(m, cwd, mode, remember(result) { result.rows("files") }, baseRef = baseRef) {
                            refresh++
                        }
                } else
                    LazyColumn(
                        Modifier.fillMaxSize().padding(horizontal = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val commits = result.rows("commits")
                        if (commits.isEmpty()) item { Empty(I.History, ui("没有提交记录")) }
                        items(commits, key = { it.str("sha") }) { commit ->
                            var expanded by remember(commit) { mutableStateOf(false) }
                            Panel(Modifier.navigationRow(this)) {
                                Line(
                                    I.Commit,
                                    commit.str("subject"),
                                    commit.str("shortSha") + "  " + commit.str("authorName"),
                                ) {
                                    expanded = !expanded
                                }
                                NavigationDetails(expanded) {
                                    commit.rows("files").forEach { f ->
                                        Line(
                                            I.Description,
                                            f.str("path"),
                                            gitLineCounts(f),
                                        ) { fileDiff = commit.str("sha") to f.str("path") }
                                    }
                                }
                            }
                        }
                    }
            }
        }
    }
    fileDiff?.let { (sha, path) ->
        PaseoSheet({ fileDiff = null }, sha.take(8)) {
            Request(m, cwd, sha, path, load = {
                it.rpc("checkout.commits.file_diff.request", json("cwd" to cwd, "sha" to sha, "path" to path))
            }) { result ->
                val file = result.optJSONObject("file")
                if (file == null) Empty(I.Description, ui("没有文本差异"), path)
                else ReviewFiles(m, cwd, "commit:$sha", listOf(file), readOnly = true) {}
            }
        }
    }
}

@Composable
private fun PullRequest(
    m: PaseoModel,
    cwd: String,
    version: Int,
    checkout: Json,
    draft: PrDraft,
    busy: Boolean,
    submit: (GitWrite) -> Unit,
) {
    var confirm by remember { mutableStateOf(false) }
    Request(m, cwd, version, load = { it.rpc("checkout_pr_status_request", json("cwd" to cwd)) }) {
        p ->
        val status = p.optJSONObject("status")
        Form {
            if (status != null) {
                PrDetails(m, cwd, checkout, status, p.optBoolean("githubFeaturesEnabled") && !busy, submit)
            } else if (p.optBoolean("githubFeaturesEnabled") && !m.info.reviewWriteAllowed()) {
                Empty(I.Merge, ui("当前连接仅可查看改动"))
            } else if (p.optBoolean("githubFeaturesEnabled")) {
                Section(ui("创建拉取请求"))
                Field(draft.title, ui("标题")) { draft.title = it }
                Field(draft.base, ui("目标分支（可选）"), Modifier.padding(vertical = 12.dp)) { draft.base = it }
                Field(draft.body, ui("说明"), multi = true) { draft.body = it }
                Cta(
                    if (busy) ui("正在创建…") else ui("创建 PR"),
                    !busy && draft.title.isNotBlank(),
                    Modifier.padding(top = 12.dp),
                ) {
                    confirm = true
                }
            } else Empty(I.Merge, ui("主机尚未启用拉取请求"), p.str("authState", ui("请检查远程仓库和主机授权")))
        }
    }
    if (confirm)
        Confirm(ui("发布拉取请求？"), ui("主机可能会推送当前分支并在远程仓库创建 PR。\n{0}", draft.title), { confirm = false }, ui("发布")) {
            submit(
                GitWrite(
                    "checkout_pr_create_request",
                    json(
                        "title" to draft.title,
                        "body" to draft.body.ifBlank { null },
                        "baseRef" to draft.base.trim().ifBlank { null },
                    ),
                    creating = draft,
                )
            )
        }
}
