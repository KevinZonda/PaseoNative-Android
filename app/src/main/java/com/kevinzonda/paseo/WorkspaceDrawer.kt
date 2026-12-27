package com.kevinzonda.paseo

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.itos.coui.shape.CouiShape
import kotlinx.coroutines.*

@Composable
internal fun WorkspaceDrawer(m: PaseoModel, close: () -> Unit) {
    val cwd = m.space?.cwd ?: m.agent?.cwd.orEmpty()
    val owner = WorkspaceKey(m.active?.uid.orEmpty(), m.workspaceId, cwd)
    val client = m.daemon
    Box(Modifier.fillMaxSize().background(palette.background)) {
        key(owner) {
            val position = remember { m.explorer.position(owner) }
            var preview by rememberSaveable { mutableStateOf<String?>(null) }
            val file = preview
            if (file != null) {
                // A swipe must never bypass the editor's unsaved changes confirmation.
                Box(Modifier.fillMaxSize().keepPanelStill()) {
                    WorkspacePreview(m, file) { preview = null }
                }
            } else
                Column(
                    Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()
                ) {
                    var revision by remember { mutableIntStateOf(0) }
                    var changes by remember(client, revision) { mutableStateOf(ExplorerChanges()) }
                    val lifecycle = LocalLifecycleOwner.current.lifecycle
                    LaunchedEffect(client, revision, lifecycle) {
                        if (client == null || cwd.isBlank()) return@LaunchedEffect
                        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                            val feed = ExplorerChanges()
                            changes = feed
                            m.explorer.feed = feed
                            try {
                                feed.watch(client, cwd)
                            } finally {
                                if (m.explorer.feed === feed) m.explorer.feed = null
                            }
                        }
                    }
                    val focus = LocalFocusManager.current
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        @Composable
                        fun Tab(
                            tab: ExplorerTab,
                            icon: ImageVector,
                            text: String,
                            count: Int? = null,
                        ) {
                            val active = position.tab == tab
                            val bg by
                                animateColorAsState(
                                    if (active) palette.surfaceVariant else Color.Transparent,
                                    if (LocalMotion.current) tween(160) else snap(),
                                    label = "workspace tab",
                                )
                            val tint = if (active) ink else muted
                            Row(
                                Modifier.clip(CouiShape(15.dp))
                                    .background(bg)
                                    .semantics { selected = active }
                                    .clickable(role = Role.Tab) {
                                        focus.clearFocus()
                                        position.tab = tab
                                    }
                                    .heightIn(min = 44.dp)
                                    .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(icon, null, Modifier.size(18.dp), tint)
                                Text(
                                    text,
                                    fontWeight =
                                        if (active) FontWeight.SemiBold else FontWeight.Medium,
                                    color = tint,
                                    maxLines = 1,
                                    fontSize = 16.sp,
                                )
                                if (count != null && count > 0)
                                    Text(
                                        count.toString(),
                                        color = accent,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                            }
                        }
                        Tab(ExplorerTab.Files, I.FolderOpen, "文件")
                        Tab(ExplorerTab.Changes, I.Difference, "改动", changes.files?.size)
                        Spacer(Modifier.weight(1f))
                        Action(I.Close, "关闭文件面板", tint = muted, click = close)
                    }
                    Box(
                        Modifier.fillMaxWidth()
                            .height(1.dp)
                            .background(palette.outlineVariant.copy(alpha = .45f))
                    )
                    when {
                        client == null -> {
                            Empty(I.CloudOff, "主机离线", "连接后可以浏览文件和改动。")
                            LinkButton(
                                onClick = { m.retry() },
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                            ) {
                                Text("重新连接")
                            }
                        }
                        cwd.isBlank() -> Empty(I.FolderOff, "此会话没有工作目录")
                        position.tab == ExplorerTab.Files ->
                            key(client) {
                                ExplorerFiles(m, client, cwd, position, close) { preview = it }
                            }
                        else -> ExplorerDiff(m, changes, position) { revision++ }
                    }
                }
        }
    }
}

@Composable
private fun ExplorerDiff(
    m: PaseoModel,
    changes: ExplorerChanges,
    state: ExplorerPosition,
    refresh: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(I.AccountTree, null, Modifier.padding(start = 4.dp).size(18.dp), muted)
        Text(
            changes.branch.ifBlank { "本地改动" },
            Modifier.weight(1f).padding(horizontal = 9.dp),
            color = muted,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (changes.git == true) LinkButton(onClick = { m.navigate(Page.Git) }) { Text("Git 详情") }
        Action(I.Refresh, "刷新改动", tint = muted, click = refresh)
    }
    val files = changes.files
    when {
        changes.error != null -> Empty(I.ErrorOutline, "无法读取改动", changes.error.orEmpty())
        changes.git == false -> Empty(I.FolderOpen, "当前目录不是 Git 仓库")
        files == null -> BusyLine()
        files.isEmpty() -> Empty(I.DoneAll, "没有本地改动")
        else -> {
            val list = savedScroll(state.changesScroll) { state.changesScroll = it }
            Row(
                Modifier.padding(start = 18.dp, end = 16.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Hint("已更改 ${files.size} 个文件", Modifier.weight(1f))
                Text("+${files.sumOf { it.optLong("additions") }}", color = green, fontSize = 13.sp)
                Text(
                    "−${files.sumOf { it.optLong("deletions") }}",
                    color = palette.error,
                    fontSize = 13.sp,
                )
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                state = list,
                contentPadding = PaddingValues(12.dp, 6.dp, 12.dp, 24.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                items(files, key = { it.str("path") }) { file -> DiffFile(file, files.size == 1) }
            }
        }
    }
}

@Composable
private fun savedScroll(position: PanelPosition, save: (PanelPosition) -> Unit): LazyListState {
    val list = rememberLazyListState(position.index, position.offset)
    DisposableEffect(list) {
        onDispose {
            save(PanelPosition(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset))
        }
    }
    return list
}

@Composable
private fun ExplorerFiles(
    m: PaseoModel,
    client: Daemon,
    cwd: String,
    state: ExplorerPosition,
    close: () -> Unit,
    preview: (String) -> Unit,
) {
    val focus = LocalFocusManager.current
    var revision by remember { mutableIntStateOf(0) }
    val tree = remember(revision) { WorkspaceTree(client, cwd) }
    var query by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf("") }
    var target by remember { mutableStateOf<ExplorerEntry?>(null) }
    var reveal by remember { mutableStateOf("") }
    val rows by remember(tree) { derivedStateOf { tree.visibleRows(state) } }
    LaunchedEffect(tree, state.expanded, state.hidden) {
        tree.load(state.expanded, state.hidden)
        if (
            !tree.canCreateAt(state.selected) ||
                state.selected != "." &&
                    rows.none {
                        it is TreeRow.Item && it.entry.path == state.selected
                    }
        )
            state.selected = "."
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f)
                .tactile { menu = true }
                .heightIn(min = 44.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(state.sort.label, color = muted, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Icon(
                if (state.descending) I.ArrowDownward else I.ArrowUpward,
                "排序",
                Modifier.size(16.dp),
                muted,
            )
        }
        Action(I.NoteAdd, "新建文件", tint = muted) { creating = "file" }
        Action(I.CreateNewFolder, "新建文件夹", tint = muted) { creating = "directory" }
        Action(
            if (state.hidden) I.Visibility else I.VisibilityOff,
            if (state.hidden) "隐藏点文件" else "显示隐藏文件",
            tint = if (state.hidden) accent else muted,
        ) {
            state.hidden = !state.hidden
        }
        Action(I.Refresh, "刷新文件", tint = muted) { revision++ }
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).keepPanelStill()) {
        Field(query, "搜索工作区文件", Modifier.fillMaxWidth()) { query = it }
        if (query.isNotEmpty())
            Action(I.Close, "清空文件搜索", Modifier.align(Alignment.CenterEnd), muted) {
                query = ""
                focus.clearFocus()
            }
    }
    Spacer(Modifier.height(8.dp))
    val rootName = cwd.replace('\\', '/').trimEnd('/').substringAfterLast('/').ifBlank { cwd }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(36.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (query.isNotBlank()) {
            Hint("搜索范围 · " + rootName)
        } else {
            val selected = state.selected != "."
            val tint = if (selected) accent else muted
            Icon(I.FolderOpen, null, Modifier.size(16.dp), tint)
            Spacer(Modifier.width(7.dp))
            Text(
                rootName + if (selected) "   /   " + state.selected.replace("/", "   /   ") else "",
                Modifier.weight(1f).semantics { contentDescription = "新建位置 " + state.selected },
                fontSize = 13.sp,
                color = tint,
                maxLines = 1,
                overflow = TextOverflow.StartEllipsis,
            )
            if (selected)
                Action(I.Close, "改为根目录", Modifier.size(36.dp), muted) { state.selected = "." }
        }
    }
    if (query.isNotBlank()) {
        SearchFiles(client, cwd, query.trim(), revision, state.hidden, { target = it }) {
            if (it.directory) {
                state.reveal(it.path)
                reveal = it.path
                query = ""
                focus.clearFocus()
            } else preview(it.path)
        }
    } else if (!tree.ready) BusyLine()
    else {
        val list = savedScroll(state.treeScroll) { state.treeScroll = it }
        LaunchedEffect(reveal, rows) {
            if (reveal.isNotBlank()) {
                val found = rows.indexOfFirst { it.key == reveal }
                if (found >= 0) {
                    list.scrollToItem(found)
                    reveal = ""
                }
            }
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = PaddingValues(bottom = 28.dp),
        ) {
            items(rows, key = { it.key }, contentType = { it::class }) { row ->
                when (row) {
                    is TreeRow.Item -> {
                        val entry = row.entry
                        ExplorerLine(
                            entry,
                            row.depth,
                            entry.path in state.expanded,
                            state.selected == entry.path,
                            false,
                            { target = entry },
                        ) {
                            if (entry.directory) state.toggle(entry.path) else preview(entry.path)
                        }
                    }
                    is TreeRow.Status -> {
                        if (row.retry) Line(I.Refresh, "重试", row.message) { revision++ }
                        else
                            Hint(
                                row.message,
                                Modifier.padding(
                                    start = (row.depth.coerceAtMost(8) * 16 + 36).dp,
                                    top = 10.dp,
                                    bottom = 10.dp,
                                ),
                            )
                    }
                }
            }
        }
    }
    if (menu)
        Sheet("文件排序", { menu = false }) {
            ExplorerSort.entries.forEach { order ->
                Line(if (state.sort == order) I.Check else I.Sort, order.label) {
                    state.descending =
                        if (state.sort == order) !state.descending else order != ExplorerSort.Name
                    state.sort = order
                    menu = false
                }
            }
            Line(
                if (state.descending) I.ArrowUpward else I.ArrowDownward,
                if (state.descending) "升序" else "降序",
            ) {
                state.descending = !state.descending
                menu = false
            }
            Line(I.UnfoldLess, "折叠所有目录") {
                state.expanded = emptySet()
                state.selected = "."
                menu = false
            }
        }
    if (creating.isNotEmpty()) {
        val parent = remember { state.selected }
        CreateEntry(m, cwd, parent, creating, { creating = "" }) {
            query = ""
            revision++
        }
    }
    target?.let { entry ->
        FileOperations(m, cwd, entry.asJson(), { target = null }, close) { revision++ }
    }
}

@Composable
private fun SearchFiles(
    client: Daemon,
    cwd: String,
    query: String,
    revision: Int,
    hidden: Boolean,
    menu: (ExplorerEntry) -> Unit,
    open: (ExplorerEntry) -> Unit,
) {
    var result by remember(query, revision) { mutableStateOf<List<ExplorerEntry>?>(null) }
    var error by remember(query, revision) { mutableStateOf<String?>(null) }
    LaunchedEffect(query, revision) {
        delay(180)
        try {
            result = client.findWorkspaceFiles(cwd, query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "搜索失败"
        }
    }
    val matches = result?.filter { hidden || !it.hidden }
    when {
        error != null -> Empty(I.ErrorOutline, "搜索失败", error.orEmpty())
        matches == null -> BusyLine()
        matches.isEmpty() -> Empty(I.SearchOff, "没有匹配的文件")
        else ->
            key(query) {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(matches, key = { it.path }) { item ->
                        ExplorerLine(item, 0, false, false, true, { menu(item) }) { open(item) }
                    }
                }
            }
    }
}

@Composable
private fun ExplorerLine(
    entry: ExplorerEntry,
    depth: Int,
    expanded: Boolean,
    selected: Boolean,
    search: Boolean,
    more: () -> Unit,
    open: () -> Unit,
) {
    val color = if (selected) accent else ink
    val (icon, tint) =
        if (entry.directory) {
            (if (expanded) I.FolderOpen else I.Folder) to accent
        } else
            when (entry.name.substringAfterLast('.', "").lowercase()) {
                "kt",
                "kts",
                "java",
                "swift",
                "dart" -> I.Code to Color(0xFF9570DA)
                "ts",
                "tsx",
                "js",
                "jsx",
                "py",
                "sh",
                "rs",
                "go",
                "cpp",
                "c",
                "h" -> I.Code to Color(0xFF4386DE)
                "xml",
                "html",
                "css",
                "json",
                "toml",
                "yaml",
                "yml",
                "gradle",
                "properties" -> I.DataObject to Color(0xFFBD8939)
                "jpg",
                "png",
                "jpeg",
                "webp",
                "heic",
                "gif",
                "svg" -> I.Image to green
                "mp4",
                "avi",
                "webm",
                "mov" -> I.Movie to green
                "md",
                "mdx",
                "txt",
                "pdf" -> I.Description to muted
                "apk",
                "zip",
                "gz",
                "jar",
                "tar" -> I.Inventory2 to muted
                else -> I.InsertDriveFile to muted
            }
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(CouiShape(14.dp))
            .background(if (selected) accent.copy(alpha = .09f) else Color.Transparent)
            .combinedClickable(onClick = open, onLongClick = more, onLongClickLabel = "文件操作")
            .padding(start = (depth.coerceAtMost(8) * 16 + 6).dp, end = 2.dp)
            .heightIn(min = 45.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (entry.directory) {
            val angle by
                animateFloatAsState(
                    if (expanded) 90f else 0f,
                    if (LocalMotion.current) tween(170) else snap(),
                    label = "directory",
                )
            Icon(
                I.ChevronRight,
                if (expanded) "折叠目录" else "展开目录",
                Modifier.size(18.dp).rotate(angle),
                muted,
            )
        } else Spacer(Modifier.width(18.dp))
        Icon(icon, null, Modifier.size(19.dp), tint)
        Column(Modifier.weight(1f).padding(horizontal = 9.dp, vertical = 7.dp)) {
            Text(
                entry.name,
                fontSize = 15.sp,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (search && entry.parent != ".")
                Text(
                    entry.parent,
                    fontSize = 12.sp,
                    color = muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
        }
        Action(I.MoreHoriz, "文件操作", Modifier.size(40.dp), muted, more)
    }
}

@Composable
private fun WorkspacePreview(m: PaseoModel, path: String, exit: () -> Unit) {
    val target =
        remember(path, m.richCwd) { resolveRichTarget("./$path", m.richCwd, explicit = false) }
    // Use the media stack only for an exact, local workspace match. File names are
    // not Markdown links. They may contain literal %, #, or URL-like characters.
    if (
        target.external ||
            target.outside ||
            target.path != path ||
            target.kind !in listOf(RichKind.IMAGE, RichKind.PDF, RichKind.AUDIO, RichKind.VIDEO)
    ) {
        FilesScreen(m, path, exit)
        return
    }
    androidx.activity.compose.BackHandler(onBack = exit)
    val label = path.substringAfterLast('/')
    Column(
        Modifier.fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp)
    ) {
        Row(Modifier.height(60.dp), verticalAlignment = Alignment.CenterVertically) {
            Action(I.ArrowBack, "返回文件树", click = exit)
            Text(
                label,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (target.kind == RichKind.IMAGE) RichImage(m, target, label)
        else RichMedia(m, target, label)
    }
}
