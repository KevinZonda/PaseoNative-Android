package com.kevinzonda.paseo.feature.files

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.AppNotice
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.bytes64
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.*
import com.kevinzonda.paseo.cwd
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.composer.safeAttachmentName
import com.kevinzonda.paseo.feature.media.*
import com.kevinzonda.paseo.feature.workspace.RemoteEditorPicker
import com.kevinzonda.paseo.navigation.FilePanelWidthAction
import com.kevinzonda.paseo.navigation.LocalPageActive
import com.kevinzonda.paseo.navigation.paneBack
import com.kevinzonda.paseo.ui
import com.kevinzonda.paseo.ui.Request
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
    var offlinePreview by remember(editKey, m.daemon) { mutableStateOf<WorkspaceFileSnapshot?>(null) }
    fun finishEdit() {
        if (draft != null && edits[editKey] === draft) edits.remove(editKey)
    }
    fun cancelEdit() {
        if (draft != null && m.daemon == null && !m.rich.refused)
            offlinePreview = WorkspaceFileSnapshot(draft.base)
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
        if (!file) {
            Request(m, cwd, path, version, load = { it.listWorkspaceEntries(cwd, path, tree = false) }) { rows ->
                val entries = remember(rows) {
                    rows.sortedWith(compareBy<ExplorerEntry> { !it.directory }.thenBy { it.name.lowercase() })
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
            }
            return@Column
        }
        val display: @Composable (WorkspaceFileSnapshot) -> Unit = display@ { result ->
            var snapshot by remember(result) { mutableStateOf(result) }
            val data = snapshot.data
            val markdown = isMarkdownDocument(path, snapshot.mimeType)
            val document = markdown || isHtmlDocument(path, snapshot.mimeType)
            var reload by remember(result) { mutableIntStateOf(0) }
            if (document && draft == null && !m.rich.refused) {
                val client = m.daemon
                WatchHtmlFile(client, cwd, path, data) { reload++ }
                LaunchedEffect(reload) {
                    if (reload == 0 || client == null) return@LaunchedEffect
                    try {
                        val next = client.readWorkspaceFile(cwd, path)
                        if (client === m.daemon && edits[editKey] == null && !m.rich.refused) snapshot = next
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (client === m.daemon) m.report(e)
                    }
                }
            }
            if (snapshot.tooLarge) {
                Line(I.Download, ui("下载文件"), ui("文件超过 2 MB，不支持预览")) {
                    m.downloadFile(cwd, path)
                }
                return@display
            }
            val typed = remember(data) { workspaceMediaTarget(path, cwd, snapshot.mimeType) }
            if (typed != null) {
                WorkspaceFileMedia(m, typed)
                return@display
            }
            when (snapshot.kind) {
                "text" -> {
                    val text = snapshot.text
                    var save by remember(m.daemon) { mutableStateOf(false) }
                    var cancel by remember { mutableStateOf(false) }
                    val editing = draft
                    val sourceView: @Composable () -> Unit = source@ {
                        val lines = if (editing == null) rememberFileLines(text) else null
                        if (editing == null && lines == null) {
                            BusyLine(Modifier.fillMaxWidth())
                            return@source
                        }
                        val position = lines?.let { rememberFilePosition(m, path, 0, it.count) }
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
                                    else -> sizeLabel(snapshot.size)
                                },
                                Modifier.weight(1f), color = if (dirty) accent else muted,
                                fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            BlockButton(BlockGlyph.Numbers, numbers) { numbers = !numbers }
                            FileTextExport(m, path, text, editing)
                            if (lines != null && position != null) {
                                if (snapshot.editable && offlinePreview == null) Action(I.Edit, ui("编辑文件"), tint = accent) {
                                    val row = position.firstVisibleItemIndex.coerceIn(0, lines.count - 1)
                                    edits[editKey] = FileDraft(data, lines.start(row), lines.count)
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
                        if (lines != null && position != null) {
                            if (m.daemon == null) Hint(ui("已离线，状态可能已变化"), Modifier.padding(horizontal = 14.dp))
                            if (snapshot.truncated) Hint(ui("文件较大，仅显示部分内容。"))
                            FileTextReader(
                                position, lines.count, Modifier.fillMaxSize().background(palette.surface),
                                numbers = numbers, lineNumber = lines::lineNumber, line = lines::text,
                            )
                        } else if (editing != null) {
                            if (m.daemon == null) Hint(ui("主机已离线"), Modifier.padding(horizontal = 14.dp))
                            FileTextEditor(editing, numbers, saving)
                            if (cancel)
                                Confirm(ui("放弃未保存的修改？"), path, { cancel = false }, ui("放弃"),
                                    dangerous = true) { cancelEdit() }
                            if (save)
                                Confirm(ui("保存到主机？"), path, { save = false }, ui("保存")) {
                                    m.saveWorkspaceFile(editKey, editing)
                                }
                        }
                    }
                    if (document && editing == null && offlinePreview == null && snapshot.completeText)
                        DocumentViewer(
                            text, path.substringAfterLast('/'),
                            state = rememberDocumentPreview(m, path, initialSource = false),
                            previewContent = if (markdown) ({ MarkdownFilePreview(m, path, text) }) else null,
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
                else -> Empty(I.InsertDriveFile, ui("无法预览二进制文件"), snapshot.mimeType)
            }
        }
        // The draft remains editable and copyable even if the host or original file disappears.
        // Only a cancelled offline edit falls back to its original, read-only snapshot.
        // Changing paths, reconnecting or successfully saving always starts a fresh read.
        val fallback = offlinePreview?.takeIf { m.daemon == null && !m.rich.refused }
        when {
            draft != null -> display(remember(draft) { WorkspaceFileSnapshot(draft.base) })
            fallback != null -> display(fallback)
            else -> Request(m, cwd, path, version, hold = true, load = { it.readWorkspaceFile(cwd, path) }, body = display)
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
    fun apply(operation: EntryOperation, newName: String? = null) {
        m.act {
            m.client().changeWorkspaceEntry(cwd, selectedPath, operation, newName)
            onChanged()
        }
    }
    when (op) {
        "editor" -> RemoteEditorPicker(m, cwd, selectedPath, close)
        "rename" -> Prompt(ui("重命名"), name, close = close) { apply(EntryOperation.Rename, it) }
        "delete" ->
            Confirm(ui("删除主机上的文件或目录？"), ui("此操作会删除 ") + selectedPath + ui(" 及其内容，无法在这里撤销。"), close, ui("删除"), dangerous = true) {
                apply(EntryOperation.Delete)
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
                    apply(EntryOperation.Duplicate)
                    close()
                }
                Line(I.DeleteOutline, ui("删除"), dangerous = true) { op = "delete" }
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
            m.client().createWorkspaceEntry(cwd, path, kind, name)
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
