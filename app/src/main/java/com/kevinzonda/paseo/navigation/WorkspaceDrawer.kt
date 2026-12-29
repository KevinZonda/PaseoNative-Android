package com.kevinzonda.paseo.navigation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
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
import com.itos.coui.segmentbutton.SegmentedControl
import com.itos.coui.shape.CouiShape
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.protocol.ExplorerEntry
import com.kevinzonda.paseo.core.protocol.exceedsPreview
import com.kevinzonda.paseo.core.protocol.findWorkspaceFiles
import com.kevinzonda.paseo.core.protocol.workspaceAllows
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.files.*
import com.kevinzonda.paseo.feature.git.ReviewFiles
import com.kevinzonda.paseo.feature.media.*
import com.kevinzonda.paseo.ui.keepPanelStill
import kotlinx.coroutines.*

@Composable
internal fun FilePanelWidthAction() {
    if (LocalTabletPaneTabs.current || LocalWorkspaceLayout.current.hingeGap != null) return
    val expanded = LocalExpandPanel.current ?: return
    Action(
        if (expanded.value) I.CloseFullscreen else I.OpenInFull,
        if (expanded.value) ui("还原文件栏") else ui("加宽文件栏"),
        tint = muted,
    ) { expanded.value = !expanded.value }
}

@Composable
internal fun WorkspaceDrawer(
    m: PaseoModel,
    close: () -> Unit,
) {
    val space = m.space
    val cwd = space?.cwd ?: m.agent?.cwd.orEmpty()
    val owner = WorkspaceKey(m.active?.uid.orEmpty(), m.workspaceId, cwd)
    val client = m.daemon
    if (m.rich.refused || owner.host.isBlank() || m.hosts.none { it.uid == owner.host } ||
        client != null && client.host.uid != owner.host || !m.info.workspaceAllows("workspace.read")
    ) {
        LaunchedEffect(owner) {
            m.explorer.clearSnapshots(owner.host)
        }
        Empty(I.CloudOff, ui("请先连接并授权当前主机"))
        return
    }
    Box(Modifier.fillMaxSize().background(palette.background)) {
        key(owner) {
            val position = remember { m.explorer.position(owner) }
            val snapshot = remember { m.explorer.snapshot(owner) }
            // Keep an open tablet file (including a draft) when rotation narrows the
            // window below the split breakpoint. Phone-only drawers stay independent.
            val tabletFile = position.tabletPreview
            var preview by if (LocalExpandPanel.current != null || tabletFile.value != null)
                tabletFile else rememberSaveable { mutableStateOf<String?>(null) }
            FileNavigation(preview, { preview = null }, { file ->
                Box(Modifier.fillMaxSize().keepPanelStill()) {
                    WorkspacePreview(m, file) { preview = null }
                }
            }) {
                DrawerBody { cramped ->
                    val compact = cramped && position.tab == ExplorerTab.Files && cwd.isNotBlank()
                    var revision by remember { mutableIntStateOf(0) }
                    val changes = snapshot.changes
                    val target = position.tab.diffTarget(cwd, LocalPageActive.current)
                    if (client != null && target != null) {
                        val lifecycle = LocalLifecycleOwner.current.lifecycle
                        LaunchedEffect(client, target, revision, lifecycle) {
                            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                                val feed = ExplorerChanges(snapshot.changes)
                                snapshot.changes = feed
                                m.explorer.feed = feed
                                try {
                                    feed.watch(client, target)
                                } finally {
                                    if (m.explorer.feed === feed) m.explorer.feed = null
                                }
                            }
                        }
                    }
                    val focus = LocalFocusManager.current
                    val tablet = LocalWorkspaceLayout.current.split
                    if (!compact) Row(
                        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = if (tablet) 4.dp else 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val badge = if (client == null || cwd.isBlank()) "" else position.tab.diffBadge(space, changes)
                        val labels = listOf(ui("文件"), ui("改动") + badge)
                        val select: (Int) -> Unit = {
                            focus.clearFocus()
                            position.tab = ExplorerTab.entries[it]
                        }
                        if (tablet) SegmentedControl(
                            modifier = Modifier.weight(1f).padding(end = if (LocalTabletPaneTabs.current) 0.dp else 6.dp),
                            labels = labels,
                            selectedIndex = position.tab.ordinal,
                            onSelected = select,
                            commitOnRelease = true,
                            small = true,
                            containerColor = palette.surfaceVariant,
                            indicatorColor = if (LocalDark.current) palette.outlineVariant else palette.surface,
                        ) else FilterTabs(labels, position.tab.ordinal, Modifier.weight(1f), select)
                        if (!LocalTabletPaneTabs.current) {
                            FilePanelWidthAction()
                            Action(I.Close, ui("关闭文件面板"), tint = muted, click = close)
                        }
                    }
                    if (!compact && !tablet) Box(
                        Modifier.fillMaxWidth()
                            .height(1.dp)
                            .background(palette.outlineVariant.copy(alpha = .45f))
                    )
                    when {
                        cwd.isBlank() -> Empty(I.FolderOff, ui("此会话没有工作目录"))
                        position.tab == ExplorerTab.Files ->
                            ExplorerFiles(m, client, cwd, snapshot, position, close, compact) { preview = it }
                        else -> ExplorerDiff(m, cwd, changes, position, client == null || target == null || !changes.fresh) {
                            if (client == null) m.retry() else revision++
                        }
                    }
                }
            }
        }
    }
}

// The directory already supplies the working tree's dirty bit. diffStat may include
// committed lines since the merge base, so only a live diff can supply a file count.
internal fun ExplorerTab.diffBadge(workspace: Json?, changes: ExplorerChanges): String = when (this) {
    ExplorerTab.Files -> if (workspace?.optJSONObject("gitRuntime")?.opt("isDirty") == true) " •" else ""
    ExplorerTab.Changes -> changes.files?.size?.takeIf { changes.fresh && it > 0 }
        ?.let { " ${displayCount(it)}" }.orEmpty()
}

// Keep the search field mounted while the IME animates. At landscape heights, the tabs,
// toolbar and breadcrumb together can otherwise consume every pixel of the results list.
@Composable
private fun DrawerBody(content: @Composable (Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        val cramped = maxHeight < 260.dp && WindowInsets.isImeVisible
        Column(Modifier.fillMaxSize()) { content(cramped) }
    }
}

@Composable
private fun ExplorerDiff(
    m: PaseoModel,
    cwd: String,
    changes: ExplorerChanges,
    state: ExplorerPosition,
    readOnly: Boolean,
    refresh: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(I.AccountTree, null, Modifier.padding(start = 4.dp).size(18.dp), muted)
        Text(
            changes.branch.ifBlank { ui("本地改动") },
            Modifier.weight(1f).padding(horizontal = 9.dp),
            color = muted,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (changes.git == true)
            LinkButton(onClick = { m.navigate(Page.Git) }, enabled = !readOnly) { Text(ui("Git 详情")) }
        Action(I.Refresh, if (m.daemon == null) ui("重新连接") else ui("刷新改动"), tint = muted, click = refresh)
    }
    val files = changes.files
    when {
        m.daemon == null && files == null && changes.git != false -> Empty(I.CloudOff, ui("已离线，暂无缓存"))
        changes.error != null -> Empty(I.ErrorOutline, ui("无法读取改动"), changes.error.orEmpty())
        changes.git == false -> Empty(I.FolderOpen, ui("当前目录不是 Git 仓库"))
        files == null -> BusyLine()
        else -> {
            val list = savedScroll(state.changesScroll) { state.changesScroll = it }
            Row(
                Modifier.padding(start = 18.dp, end = 16.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Hint(ui("已更改 {0} 个文件", displayCount(files.size)), Modifier.weight(1f))
                Text("+${displayCount(files.sumOf { it.optLong("additions") })}", color = green, fontSize = 13.sp)
                Text(
                    "−${displayCount(files.sumOf { it.optLong("deletions") })}",
                    color = palette.error,
                    fontSize = 13.sp,
                )
            }
            ReviewFiles(m, cwd, "uncommitted", files, drawerList = list, position = state,
                readOnly = readOnly, refresh = refresh)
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
    client: Daemon?,
    cwd: String,
    snapshot: ExplorerSnapshot,
    state: ExplorerPosition,
    close: () -> Unit,
    compact: Boolean,
    preview: (String) -> Unit,
) {
    val focus = LocalFocusManager.current
    var revision by remember { mutableIntStateOf(0) }
    val tree = remember(client, revision) { WorkspaceTree(client, cwd, snapshot) }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var creating by remember(client) { mutableStateOf("") }
    var target by remember(client) { mutableStateOf<ExplorerEntry?>(null) }
    var oversized by remember(client) { mutableStateOf<String?>(null) }
    oversized?.let { DownloadInstead(m, cwd, it) { oversized = null } }
    fun open(entry: ExplorerEntry) {
        if (client == null) {
            val raw = "./" + entry.path.replace("%", "%25").replace("#", "%23")
            val link = resolveRichTarget(raw, cwd)
            if (link.path == entry.path && !link.outside && !link.external) openRichLink(m, link)
            else m.error = ui("主机已离线")
        } else if (exceedsPreview(entry.size)) oversized = entry.path else preview(entry.path)
    }
    fun more(entry: ExplorerEntry) {
        if (client == null) m.error = ui("主机已离线") else target = entry
    }
    fun refresh() {
        if (client == null) m.retry() else revision++
    }
    var reveal by remember { mutableStateOf("") }
    val rows by remember(tree) { derivedStateOf { tree.visibleRows(state) } }
    LaunchedEffect(tree, state.expanded, state.hidden) {
        if (client == null) return@LaunchedEffect
        tree.load(state.expanded, state.hidden)
        // A failed but still visible folder must not silently redirect new files to the root.
        if (state.selected != "." && rows.none {
                it is TreeRow.Item && it.entry.directory && it.entry.path == state.selected
            })
            state.selected = "."
    }
    val tablet = LocalWorkspaceLayout.current.split
    val writable = m.info.workspaceAllows("workspace.write")
    val canCreate = writable && client != null && tree.canCreateAt(state.selected)
    if (tablet) {
        TabletFileToolbar(
            cwd, state, compact, writable, canCreate, client == null,
            query = query,
            searching = searching || query.isNotEmpty(),
            showSearch = { searching = it },
            change = { query = it },
            create = { creating = it },
            refresh = ::refresh,
        )
    } else if (!compact) Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ExplorerSortMenu(state, Modifier.weight(1f))
        if (writable) {
            Action(I.NoteAdd, ui("新建文件"), tint = muted, enabled = canCreate) {
                creating = "file"
            }
            Action(I.CreateNewFolder, ui("新建文件夹"), tint = muted, enabled = canCreate) {
                creating = "directory"
            }
        }
        Action(
            if (state.hidden) I.Visibility else I.VisibilityOff,
            if (state.hidden) ui("隐藏点文件") else ui("显示隐藏文件"),
            tint = if (state.hidden) accent else muted,
        ) {
            state.hidden = !state.hidden
        }
        Action(I.Refresh, if (client == null) ui("重新连接") else ui("刷新文件"), tint = muted, click = ::refresh)
    }
    if (!tablet) ExplorerSearch(query, cwd, state, compact) {
        query = it
        searching = it.isNotEmpty()
    }
    if (query.isNotBlank()) {
        SearchFiles(client, cwd, tree, query.trim(), revision, state.hidden, ::more) {
            if (it.directory) {
                state.reveal(it.path)
                reveal = it.path
                query = ""
                searching = false
                focus.clearFocus()
            } else open(it)
        }
    } else if (!tree.ready && client == null) Empty(I.CloudOff, ui("已离线，暂无缓存"))
    else if (!tree.ready) BusyLine()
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
                            { more(entry) },
                        ) {
                            if (entry.directory) state.toggle(entry.path) else open(entry)
                        }
                    }
                    is TreeRow.Status -> ExplorerStatus(row, ::refresh)
                }
            }
        }
    }
    if (creating.isNotEmpty()) {
        val parent = remember { state.selected }
        CreateEntry(m, cwd, parent, creating, { creating = "" }) {
            query = ""
            searching = false
            revision++
        }
    }
    target?.let { entry ->
        FileOperations(m, cwd, entry.asJson(), { target = null }, close) { revision++ }
    }
}

@Composable
internal fun ExplorerSearch(
    query: String, cwd: String, state: ExplorerPosition, compact: Boolean = false, change: (String) -> Unit,
) {
    val focus = LocalFocusManager.current
    SearchField(
        query,
        ui("搜索工作区文件"),
        Modifier.fillMaxWidth().padding(horizontal = 14.dp).keepPanelStill(),
        clearDescription = ui("清空文件搜索"),
        onClearClick = { focus.clearFocus() },
        change = change,
    )
    if (compact) return
    Spacer(Modifier.height(8.dp))
    ExplorerLocation(query, cwd, state, Modifier.fillMaxWidth().padding(horizontal = 16.dp))
}

@Composable
internal fun ExplorerLocation(query: String, cwd: String, state: ExplorerPosition, modifier: Modifier) {
    val rootName = cwd.replace('\\', '/').trimEnd('/').substringAfterLast('/').ifBlank { cwd }
    Row(
        modifier.heightIn(min = 36.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (query.isNotBlank()) {
            Text(
                ui("搜索范围 ") + rootName,
                color = muted,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            val selected = state.selected != "."
            val tint = if (selected) accent else muted
            Icon(I.FolderOpen, null, Modifier.size(16.dp), tint)
            Spacer(Modifier.width(7.dp))
            Text(
                rootName + if (selected) "   /   " + state.selected.replace("/", "   /   ") else "",
                Modifier.weight(1f).semantics { contentDescription = ui("新建位置 ") + state.selected },
                fontSize = 13.sp,
                color = tint,
                maxLines = 1,
                overflow = TextOverflow.StartEllipsis,
            )
            if (selected)
                Action(I.Close, ui("改为根目录"), Modifier.size(36.dp), muted) { state.selected = "." }
        }
    }
}

private fun treeIndent(depth: Int) = (depth.coerceAtMost(8) * 16).dp

@Composable
internal fun LazyItemScope.ExplorerStatus(row: TreeRow.Status, refresh: () -> Unit) {
    // ExplorerLine names start at 60 dp. Line already reserves 51 dp for its leading icon.
    val inset = treeIndent(row.depth) + 60.dp
    if (row.retry) {
        Box(Modifier.navigationRow(this).padding(start = inset - 51.dp)) {
            Line(I.Refresh, ui("重试"), row.message, click = refresh)
        }
    } else {
        Hint(
            row.message,
            Modifier.navigationRow(this).padding(start = inset, top = 10.dp, bottom = 10.dp, end = 16.dp),
        )
    }
}

@Composable
private fun SearchFiles(
    client: Daemon?,
    cwd: String,
    tree: WorkspaceTree,
    query: String,
    revision: Int,
    hidden: Boolean,
    menu: (ExplorerEntry) -> Unit,
    open: (ExplorerEntry) -> Unit,
) {
    var result by remember(query, revision) { mutableStateOf<List<ExplorerEntry>?>(null) }
    var error by remember(query, revision, client) { mutableStateOf<String?>(null) }
    LaunchedEffect(query, revision, client) {
        if (client == null) return@LaunchedEffect
        delay(180)
        try {
            result = client.findWorkspaceFiles(cwd, query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: ui("搜索失败")
        }
    }
    val source = result ?: if (client == null) tree.cachedMatches(query) else null
    val matches = source?.filter { hidden || !it.hidden }
    when {
        error != null -> Empty(I.ErrorOutline, ui("搜索失败"), error.orEmpty())
        matches == null -> BusyLine()
        matches.isEmpty() -> Empty(I.SearchOff, ui("没有匹配的文件"))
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
private fun LazyItemScope.ExplorerLine(
    entry: ExplorerEntry,
    depth: Int,
    expanded: Boolean,
    selected: Boolean,
    search: Boolean,
    more: () -> Unit,
    open: () -> Unit,
) {
    val color = if (selected) accent else ink
    val surface = if (selected) accent.copy(alpha = .09f) else accent.copy(alpha = 0f)
    val highlight = if (entry.directory && LocalMotion.current) {
        animateColorAsState(surface, tween(PaseoMotion.Fade), label = "Selected folder").value
    } else surface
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
        Modifier.navigationRow(this).fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(CouiShape(14.dp))
            .background(highlight)
            .combinedClickable(onClick = open, onLongClick = more, onLongClickLabel = ui("文件操作"))
            .padding(start = treeIndent(depth) + 6.dp, end = 2.dp)
            .heightIn(min = 45.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (entry.directory) {
            val angle by
                animateFloatAsState(
                    if (expanded) 90f else 0f,
                    if (LocalMotion.current) tween(PaseoMotion.Move) else snap(),
                    label = "directory",
                )
            Icon(
                I.ChevronRight,
                if (expanded) ui("折叠目录") else ui("展开目录"),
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
        Action(I.MoreHoriz, ui("文件操作"), Modifier.size(40.dp), muted, more)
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
    val label = path.substringAfterLast('/')
    Column(
        Modifier.fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp)
    ) {
        Row(Modifier.height(60.dp), verticalAlignment = Alignment.CenterVertically) {
            Action(I.ArrowBack, ui("返回文件树"), click = exit)
            Text(
                label,
                Modifier.weight(1f),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            FilePanelWidthAction()
            Action(I.Download, ui("下载文件")) { m.downloadFile(m.richCwd, path) }
        }
        if (target.kind == RichKind.IMAGE)
            FileImagePreview(m, target, label, Modifier.fillMaxSize().padding(bottom = 12.dp))
        else RichMedia(m, target, label, showDownload = false)
    }
}
