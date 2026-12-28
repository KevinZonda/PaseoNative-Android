package com.kevinzonda.paseo.feature.workspace

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.kevinzonda.paseo.core.protocol.HostDirectory
import com.kevinzonda.paseo.core.protocol.validFolderName
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.composer.Options
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.*

private enum class DirectoryPage { Browse, Address, Create, Options }

@Composable
internal fun HostDirectoryPicker(
    host: String,
    initial: HostDirectory,
    knownProjects: Map<HostDirectory, Boolean>,
    canCreate: Boolean,
    startCreating: Boolean,
    list: suspend (HostDirectory) -> HostFolderListing,
    suggest: suspend (String) -> List<HostDirectory>,
    close: () -> Unit,
    back: () -> Unit,
    confirm: suspend (HostDirectory, String?) -> Unit,
) {
    var folder by remember { mutableStateOf(initial) }
    var history by remember { mutableStateOf(emptyList<HostDirectory>()) }
    var page by remember { mutableStateOf(if (startCreating) DirectoryPage.Create else DirectoryPage.Browse) }
    val address = remember(page) { mutableStateOf(folder.path) }
    var hidden by remember { mutableStateOf(false) }
    var recent by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var filter by remember(folder) { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember(folder, page, address.value, name) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var listing by remember(folder, refresh) { mutableStateOf<HostFolderListing?>(null) }
    var failure by remember(folder, refresh) { mutableStateOf("") }
    LaunchedEffect(folder, refresh) {
        try {
            // The explorer echoes "~/" unchanged. A root suggestion supplies the absolute
            // path needed to navigate above home, even on a Windows host.
            if (folder == HostDirectory.home) {
                val home = try {
                    withTimeoutOrNull(1500) { suggest("~").firstOrNull()?.parent }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (home != null && home != HostDirectory.home && folder == HostDirectory.home && !busy) {
                    folder = home
                    return@LaunchedEffect
                }
            }
            listing = list(folder)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e.message.orEmpty().ifBlank { ui("无法读取目录") }
        }
    }
    fun open(next: HostDirectory) {
        if (folder != next) history = history + folder
        folder = next
        page = DirectoryPage.Browse
    }
    fun previous() {
        when {
            busy -> return
            page != DirectoryPage.Browse -> page = DirectoryPage.Browse
            filter.isNotEmpty() -> filter = ""
            history.isNotEmpty() -> {
                folder = history.last()
                history = history.dropLast(1)
            }
            else -> back()
        }
    }
    fun submit(target: HostDirectory, child: String? = null) {
        if (busy) return
        busy = true
        problem = ""
        scope.launch {
            try {
                confirm(target, child)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.message.orEmpty().ifBlank { ui("无法使用此目录") }
            } finally {
                busy = false
            }
        }
    }
    val title = when (page) {
        DirectoryPage.Browse -> ui("选择目录")
        DirectoryPage.Address -> ui("编辑路径")
        DirectoryPage.Create -> ui("新建文件夹")
        DirectoryPage.Options -> ui("目录选项")
    }
    val inset = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
    PaseoSheet(close, title, back = sheetAction(I.ArrowBack, ui("返回"), ::previous)) {
        if (busy) {
            Line(I.FolderOpen, title, folder.path)
            BusyLine(Modifier.fillMaxWidth())
            return@PaseoSheet
        }
        val focus = LocalFocusManager.current
        Row(inset.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(I.Computer, null, Modifier.size(17.dp), muted)
            Text(host, Modifier.padding(start = 7.dp).weight(1f), muted, 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (page == DirectoryPage.Browse) {
                if (listing?.git == true || knownProjects[folder] == true)
                    Text("Git", color = accent, fontSize = 13.sp)
                Action(I.Refresh, ui("刷新")) { refresh++ }
                Action(I.MoreHoriz, ui("目录选项")) { page = DirectoryPage.Options }
            }
        }
        if (problem.isNotEmpty()) Hint(problem, inset.heightIn(max = 80.dp).verticalScroll(rememberScrollState()))
        when (page) {
            DirectoryPage.Address -> AddressEditor(folder, address, knownProjects.keys, suggest, ::open) { submit(it) }
            DirectoryPage.Create -> Column(Modifier.verticalScroll(rememberScrollState())) {
                Line(I.FolderOpen, ui("父目录"), folder.path) { page = DirectoryPage.Browse }
                Field(name, ui("文件夹名称"), inset) { name = it }
                if (name.isNotEmpty() && !validFolderName(name))
                    Hint(ui("请输入有效的文件夹名称"), inset)
                Cta(ui("创建并使用"), canCreate && validFolderName(name), inset) { submit(folder, name) }
            }
            DirectoryPage.Options -> Column(Modifier.verticalScroll(rememberScrollState())) {
                Line(I.Person, ui("主目录")) { open(HostDirectory.home) }
                Line(I.Visibility, ui("显示隐藏目录"), end = {
                    Toggle(ui("显示隐藏目录"), hidden) { hidden = it }
                }) { hidden = !hidden }
                ChoiceRow(ui("按名称排序"), !recent) {
                    recent = false
                    previous()
                }
                ChoiceRow(ui("最近修改优先"), recent) {
                    recent = true
                    previous()
                }
            }
            DirectoryPage.Browse -> {
                DirectoryBreadcrumbs(folder, {
                    focus.clearFocus()
                    open(it)
                }) { page = DirectoryPage.Address }
                key(folder) {
                    SearchField(filter, ui("筛选当前目录")) { filter = it }
                    val data = listing
                    val matches = remember(data, filter, recent, hidden) { data?.visible(filter, hidden, recent) }
                    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                        if (failure.isNotEmpty()) item {
                            Line(I.Refresh, ui("重试"), failure) { refresh++ }
                        } else if (matches == null) item { BusyLine(Modifier.fillMaxWidth()) }
                        else if (matches.isEmpty()) item {
                            Hint(when {
                                filter.isNotBlank() -> ui("没有匹配结果")
                                data != null && data.entries.isNotEmpty() -> ui("仅有隐藏目录")
                                else -> ui("没有子目录")
                            }, Modifier.padding(18.dp))
                        } else items(matches, key = { it.name }) { entry ->
                            val child = folder.child(entry.name)
                            Line(I.Folder, entry.name, if (knownProjects[child] == true) "Git" else "") {
                                focus.clearFocus()
                                open(child)
                            }
                        }
                    }
                }
                Row(inset, verticalAlignment = Alignment.CenterVertically) {
                    if (canCreate) {
                        LinkButton({ page = DirectoryPage.Create }) {
                            Icon(I.CreateNewFolder, null, Modifier.size(20.dp), accent)
                            Text(ui("新建文件夹"), Modifier.padding(start = 6.dp), accent, 14.sp)
                        }
                    }
                    Cta(ui("使用此目录"), listing != null, Modifier.weight(1f)) { submit(folder) }
                }
            }
        }
    }
}

@Composable
private fun DirectoryBreadcrumbs(folder: HostDirectory, open: (HostDirectory) -> Unit, edit: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        folder.parent?.let { Action(I.ArrowUpward, ui("上一级")) { open(it) } }
        val scroll = rememberScrollState()
        LaunchedEffect(folder, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
        Row(Modifier.weight(1f).horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
            folder.ancestors().forEachIndexed { index, part ->
                if (index > 0) Icon(I.ChevronRight, null, Modifier.size(15.dp), muted)
                Text(part.name, Modifier.clickable { if (part == folder) edit() else open(part) }
                    .padding(horizontal = 9.dp, vertical = 13.dp),
                    if (part == folder) ink else accent, 15.sp, maxLines = 1)
            }
        }
        Action(I.Edit, ui("编辑路径"), click = edit)
    }
}

@Composable
private fun ColumnScope.AddressEditor(
    folder: HostDirectory,
    address: MutableState<String>,
    known: Set<HostDirectory>,
    suggest: suspend (String) -> List<HostDirectory>,
    open: (HostDirectory) -> Unit,
    use: (HostDirectory) -> Unit,
) {
    var query by address
    val target = HostDirectory.parse(query)
    var results by remember(query) { mutableStateOf(emptyList<HostDirectory>()) }
    var error by remember(query) { mutableStateOf("") }
    LaunchedEffect(query) {
        if (query.isBlank() || query == folder.path) return@LaunchedEffect
        delay(280)
        try {
            results = suggest(query.trim()).filterNot { it == target }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: ui("加载失败")
        }
    }
    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Field(query, ui("项目绝对路径"), Modifier.weight(1f)) { query = it }
        if (query.isNotEmpty()) Action(I.Close, ui("清空搜索")) { query = "" }
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
        val roots = (known + folder).map { it.root }.filter { it.endsWith(":\\") }.distinct().sorted()
        if (roots.isNotEmpty()) item {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                roots.forEach { drive ->
                    LinkButton({ open(checkNotNull(HostDirectory.parse(drive))) }) { Text(drive, color = accent) }
                }
            }
        }
        if (target != null) item { Line(I.FolderOpen, ui("前往目录"), target.path) { open(target) } }
        if (error.isNotBlank()) item { Hint(error, Modifier.padding(16.dp)) }
        items(results, key = { it.path }) { result ->
            Line(I.Folder, result.name, result.path) { open(result) }
        }
    }
    // Manual entry remains available even when listing the parent is forbidden.
    Cta(ui("使用此目录"), target != null, Modifier.padding(12.dp)) { target?.let(use) }
}
