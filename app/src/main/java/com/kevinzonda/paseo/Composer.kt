package com.kevinzonda.paseo

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.CouiBackdrop
import kotlinx.coroutines.*

@Composable
fun Composer(
    m: PaseoModel,
    a: Json,
    backdrop: CouiBackdrop,
    modifier: Modifier,
    scroll: () -> Unit,
) {
    val host = m.active?.uid
    val key = "draft/$host/${a.id}"
    val route = Conversation(host.orEmpty(), m.workspaceId, a.id)
    val state = remember(route) { m.queueDraft(route) }
    var editor by state::editor
    val draft = editor.text
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    fun current() = host == m.active?.uid && a.id == m.agentId && route.workspace == m.workspaceId
    fun persist(text: String) {
        if (m.hosts.none { it.uid == host }) return
        runCatching { m.storage.save(key, text) }.onFailure { m.error = "草稿未保存，请检查设备存储" }
    }
    fun insert(text: String) {
        val start = editor.selection.min
        editor =
            TextFieldValue(
                editor.text.replaceRange(start, editor.selection.max, text),
                TextRange(start + text.length),
            )
    }
    DisposableEffect(route) { onDispose { persist(editor.text) } }
    LaunchedEffect(key, draft) {
        delay(300)
        persist(draft)
    }
    LaunchedEffect(m.insertText) {
        if (m.insertText.isNotEmpty() && current()) {
            val space =
                if (
                    editor.selection.min > 0 &&
                        !editor.text[editor.selection.min - 1].isWhitespace()
                )
                    " "
                else ""
            insert(space + m.insertText)
            m.insertText = ""
            focus.requestFocus()
            keyboard?.show()
        }
    }
    var menu by remember { mutableStateOf("") }
    var expanded by rememberSaveable(key) { mutableStateOf(false) }
    var filesOpen by rememberSaveable(key) { mutableStateOf(false) }
    var queue by rememberSaveable(key) { mutableStateOf(true) }
    val files = state.files
    val online = m.daemon != null && !m.loading
    val waiting = m.sending || m.uploading || state.withdrawing
    val staged = state.staged
    val providerId = staged?.str("provider") ?: a.str("provider")
    val provider = m.providers.find { it.str("provider") == providerId }
    val config = remember(a, provider, staged) { ComposerModel(a, provider, staged) }
    val meter = remember(a) { composerUsage(a.obj("lastUsage")) }
    val action = composerAction(waiting, a.busy, draft.isNotBlank() || files.isNotEmpty(), queue || staged != null)
    LaunchedEffect(staged, a.str("provider"), waiting) {
        if (!waiting && staged != null && providerId == a.str("provider") && state.staged === staged)
            state.staged = null
    }
    LaunchedEffect(state.restored) {
        if (state.restored && current()) {
            state.restored = false
            queue = true
            filesOpen = files.isNotEmpty()
            focus.requestFocus()
            keyboard?.show()
        }
    }
    BackHandler(expanded || filesOpen) { if (filesOpen) filesOpen = false else expanded = false }
    var picking by rememberSaveable(key) { mutableStateOf(false) }
    var restoreIme by rememberSaveable(key) { mutableStateOf(false) }
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(picking, restoreIme) {
        if (!picking && restoreIme && current()) {
            restoreIme = false
            focus.requestFocus()
            keyboard?.show()
        }
    }
    val speech =
        rememberLauncherForActivityResult(StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && current()) {
                result.data
                    ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                    ?.firstOrNull()
                    ?.let { insert(it) }
            }
        }
    fun dictate() {
        runCatching {
            speech.launch(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                    )
            )
        }
            .onFailure { m.error = "设备没有可用的语音输入服务" }
    }
    fun send() {
        if (!current() || m.loading || m.sending || m.uploading || state.withdrawing || state.staged !== staged) return
        val c = m.daemon ?: return
        if (action == ComposerAction.STOP) {
            m.agentAction("cancel_agent_request")
            return
        }
        if (action == ComposerAction.EMPTY || action == ComposerAction.BUSY) return
        if (staged != null && provider?.canSwitchTo() != true) {
            m.error = "目标提供方暂不可用，请重新检测或取消切换"
            return
        }
        val snapshot = editor.text
        val attached = files.toList()
        val uploadImages =
            m.info.obj("features").optBoolean("uploadedImageAttachments") &&
                attached.any { it is PendingFile.Photo }
        m.act {
            if (attached.isNotEmpty()) m.uploading = true
            try {
                val (images, docs) =
                    prepareComposerFiles(attached, context.contentResolver, uploadImages) {
                        name,
                        mime,
                        bytes ->
                        check(current() && m.daemon === c) { "会话已更改" }
                        c.upload(name, mime, bytes)
                    }
                if (!current() || m.loading || m.daemon !== c || state.staged !== staged) return@act
                check(m.agent?.str("provider") == a.str("provider")) { "提供方已更改，请重新确认" }
                m.send(
                    snapshot,
                    images,
                    docs,
                    if (action == ComposerAction.QUEUE) "queue" else "interrupt",
                    staged,
                ) {
                    if (state.staged === staged) state.staged = null
                    if (editor.text == snapshot) {
                        editor = TextFieldValue()
                        if (
                            current() || runCatching { m.storage.load(key) }.getOrNull() == snapshot
                        )
                            persist("")
                    }
                    files.removeAll(attached)
                    if (current()) {
                        filesOpen = false
                        expanded = false
                        scroll()
                    }
                }
            } finally {
                if (current()) m.uploading = false
            }
        }
    }
    val close = { menu = "" }
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 14.dp, end = 14.dp, bottom = 8.dp)
    ) {
        // Chat already consumes IME insets. Calculate the remaining room from
        // these constraints so a landscape keyboard never buries Send.
        val short = maxHeight < 300.dp
        val compact = maxWidth < 340.dp
        val iconSize = if (compact) 38.dp else 44.dp
        val attachmentRow = files.isNotEmpty() || m.uploading
        val attachmentHeight =
            when {
                !attachmentRow -> 0.dp
                filesOpen && !short -> 105.dp
                else -> 42.dp
            }
        val banner = state.recovered != null || staged != null
        val room =
            (maxHeight - attachmentHeight - (if (banner) 42.dp else 0.dp) -
                if (short) 68.dp else 182.dp).coerceAtLeast(32.dp)
        val token =
            if (online && editor.selection.collapsed) composerToken(draft, editor.selection.start)
            else null
        val suggestionHeight =
            if (token != null) (room - 40.dp).coerceIn(0.dp, if (short) 42.dp else 126.dp) else 0.dp
        val maxInput =
            (room - suggestionHeight)
                .coerceAtLeast(30.dp)
                .coerceAtMost(if (expanded) 420.dp else if (short) 58.dp else 138.dp)
        val minInput = if (expanded) maxInput else 30.dp
        val motion =
            if (LocalMotion.current)
                Modifier.animateContentSize(tween(180), alignment = Alignment.BottomStart)
            else Modifier
        Column(
            Modifier.fillMaxWidth()
                .glass(backdrop, if (short) 23.dp else 28.dp, m.glass)
                .then(motion)
                .padding(
                    horizontal = if (compact) 7.dp else 9.dp,
                    vertical = if (short) 4.dp else 7.dp,
                )
        ) {
            if (banner)
                QueueDraftBanner(state, config.providerLabel, a.busy, waiting) { m.error = it }
            ComposerFiles(
                files,
                m.uploading,
                filesOpen,
                short,
                waiting,
                { filesOpen = !filesOpen },
            ) {
                files.remove(it)
                if (files.isEmpty()) filesOpen = false
            }
            if (token != null && suggestionHeight >= 33.dp)
                ComposerSuggestions(m, a, token, suggestionHeight) { choice ->
                    val (value, caret) = token.replace(editor.text, choice)
                    editor = TextFieldValue(value, TextRange(caret))
                }
            Row(
                Modifier.fillMaxWidth()
                    .padding(top = if (short) 0.dp else 5.dp, bottom = if (short) 0.dp else 4.dp),
                verticalAlignment = Alignment.Top,
            ) {
                BasicTextField(
                    editor,
                    { m.notices.input(); editor = it },
                    Modifier.weight(1f)
                        .focusRequester(focus)
                        .padding(start = 9.dp, top = 5.dp, end = 4.dp)
                        .heightIn(min = minInput, max = maxInput),
                    textStyle = TextStyle(color = ink, fontSize = 16.sp, lineHeight = 23.sp),
                    cursorBrush = SolidColor(accent),
                    maxLines = if (expanded) 20 else 6,
                    decorationBox = { body ->
                        Box {
                            if (draft.isEmpty())
                                Text(
                                    if (m.daemon == null) "写离线草稿…" else "输入消息，@文件，/命令",
                                    color = muted,
                                    fontSize = 16.sp,
                                    lineHeight = 23.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            body()
                        }
                    },
                )
                if (!short || expanded)
                    Action(
                        if (expanded) I.CloseFullscreen else I.OpenInFull,
                        if (expanded) "收起输入框" else "展开输入框",
                        Modifier.size(36.dp),
                        muted,
                    ) {
                        expanded = !expanded
                    }
            }
            if (!online) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (m.daemon == null) I.CloudOff else I.Sync,
                        null,
                        Modifier.size(17.dp),
                        tint = muted,
                    )
                    Hint(
                        if (m.daemon == null) "草稿仅存本机，联网后需手动发送" else "正在同步会话…",
                        Modifier.padding(start = 7.dp),
                    )
                }
            } else
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Action(I.Add, "添加附件", Modifier.size(iconSize)) {
                        if (!waiting && files.size < FILE_LIMIT) {
                            restoreIme = imeVisible
                            keyboard?.hide()
                            picking = true
                        } else m.error = if (waiting) "正在处理上一条消息" else "最多可添加 $FILE_LIMIT 个附件"
                    }
                    Row(
                        Modifier.weight(1f)
                            .tactile { if (!waiting) menu = "model" }
                            .heightIn(min = iconSize)
                            .padding(horizontal = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProviderIcon(config.providerId, size = 20.dp, tint = muted)
                        Text(
                            config.label,
                            Modifier.weight(1f, fill = false).padding(start = 5.dp),
                            fontWeight = FontWeight.Medium,
                            fontSize = if (compact) 14.sp else 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(I.ExpandMore, null, Modifier.size(16.dp), tint = muted)
                    }
                    if (staged == null && (action == ComposerAction.QUEUE || action == ComposerAction.INTERRUPT)) {
                        Action(
                            if (queue) I.ScheduleSend else I.Bolt,
                            if (queue) "正在排队，点按改为中断并发送" else "中断并发送，点按改为排队",
                            Modifier.size(iconSize),
                            if (queue) accent else palette.error,
                        ) {
                            queue = !queue
                            m.error = if (queue) "消息将加入队列" else "发送时会中断当前任务"
                        }
                    }
                    ComposerMeter(meter, iconSize) { menu = "usage" }
                    Action(I.MicNone, "语音输入", Modifier.size(iconSize)) { dictate() }
                    ComposerSendButton(action, iconSize, ::send)
                }
        }
    }
    if (picking) {
        AttachmentPicker(
            remaining = (FILE_LIMIT - files.size).coerceAtLeast(0),
            glass = m.glass,
            dismiss = { picking = false },
        ) { selected, captures ->
            val before = files.toList()
            val batch = context.stageAttachments(before, selected, captures)
            check(current() && files.toList() == before && !m.sending && !m.uploading) {
                "会话已更改，请重新选择"
            }
            files.addAll(batch)
            filesOpen = true
        }
    }
    if (!online) {
        LaunchedEffect(Unit) { close() }
        return
    }
    when (menu) {
        "usage" -> UsageDetails(m, a, close)
        "model",
        "mode",
        "thinking" -> ModelPanel(m, config, menu, { menu = it }, close, state)
        "provider" -> SwitchProviderSheet(m, route, state, a, close)
    }
}

@Composable
private fun ComposerSendButton(action: ComposerAction, size: Dp, send: () -> Unit) {
    val enabled = action != ComposerAction.BUSY && action != ComposerAction.EMPTY
    val ms = if (LocalMotion.current) 165 else 0
    val bg by
        animateColorAsState(
            when (action) {
                ComposerAction.EMPTY -> muted.copy(alpha = .14f)
                ComposerAction.STOP -> ink
                ComposerAction.INTERRUPT -> palette.error
                else -> accent
            },
            tween(ms),
            label = "action color",
        )
    val touch = if (enabled) Modifier.tactile(send) else Modifier
    Box(
        Modifier.size(size)
            .then(touch)
            .semantics {
                contentDescription = action.label
                role = Role.Button
                if (!enabled) disabled()
            }
            .background(bg, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            action,
            transitionSpec = {
                (fadeIn(tween(ms)) + scaleIn(tween(ms), initialScale = .68f)) togetherWith
                    (fadeOut(tween(ms / 2)) + scaleOut(tween(ms / 2), targetScale = .64f))
            },
            label = "composer action",
        ) { state ->
            if (state == ComposerAction.BUSY)
                Spinner(
                    Modifier.size(19.dp),
                    color = palette.onPrimary,
                    strokeWidth = 2.dp,
                )
            else
                Icon(
                    when (state) {
                        ComposerAction.STOP -> I.Stop
                        ComposerAction.QUEUE -> I.PlaylistAdd
                        else -> I.ArrowUpward
                    },
                    null,
                    Modifier.size(23.dp),
                    tint =
                        when (state) {
                            ComposerAction.EMPTY -> muted
                            ComposerAction.STOP -> palette.surface
                            ComposerAction.INTERRUPT -> palette.onError
                            else -> palette.onPrimary
                        },
                )
        }
    }
}

private data class Suggestion(
    val value: String,
    val title: String,
    val detail: String = "",
    val folder: Boolean = false,
)

@Composable
private fun ComposerSuggestions(
    m: PaseoModel,
    a: Json,
    token: ComposerToken,
    maxHeight: Dp,
    choose: (String) -> Unit,
) {
    val c = m.daemon ?: return
    val (command, query) = token.command to token.query
    val request = if (command) "" else query
    var rows by remember(c, a.id, command, request) { mutableStateOf(listOf<Suggestion>()) }
    LaunchedEffect(c, a.id, command, request) {
        delay(150)
        try {
            rows =
                if (command)
                    c.rpc("list_commands_request", json("agentId" to a.id)).rows("commands").map {
                        val name = "/" + it.str("name").trimStart('/')
                        Suggestion(name, name, it.str("description"))
                    }
                else {
                    val result =
                        c.rpc(
                            "directory_suggestions_request",
                            json(
                                "cwd" to a.cwd,
                                "query" to query,
                                "limit" to 12,
                                "includeFiles" to true,
                                "includeDirectories" to true,
                                "matchMode" to "fuzzy",
                            ),
                        )
                    result
                        .rows("entries")
                        .ifEmpty {
                            result.values("directories").map {
                                json("path" to it, "kind" to "directory")
                            }
                        }
                        .map {
                            val path = it.str("path")
                            val normalized = path.replace('\\', '/').trimEnd('/')
                            Suggestion(
                                "@" + path,
                                normalized.substringAfterLast('/').ifBlank { path },
                                normalized.substringBeforeLast('/', ""),
                                it.str("kind") == "directory",
                            )
                        }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            rows = emptyList()
        }
    }
    val matches = rows.filter { !command || it.title.contains(query, true) }
    if (matches.isEmpty()) return
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = maxHeight)) {
        items(matches) { item ->
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { choose(item.value) }
                    .heightIn(min = 40.dp)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    when {
                        command -> I.Code
                        item.folder -> I.Folder
                        else -> I.Description
                    },
                    null,
                    Modifier.size(18.dp),
                    tint = accent,
                )
                Text(
                    item.title,
                    Modifier.weight(1f, fill = false).padding(start = 9.dp),
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.detail.isNotBlank())
                    Text(
                        item.detail,
                        Modifier.padding(start = 8.dp).widthIn(max = 150.dp),
                        color = muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
            }
        }
    }
}

@Composable
fun Options(
    title: String,
    items: List<Json>,
    current: String,
    close: () -> Unit,
    choose: (String) -> Unit,
) {
    Sheet(title, close) {
        if (items.isEmpty()) Hint("当前提供方没有返回可选项", Modifier.padding(20.dp))
        items.forEach { opt ->
            Line(
                if (current == opt.id) I.CheckCircle else I.RadioButtonUnchecked,
                opt.str("label", opt.id),
                opt.str("description"),
                color = if (current == opt.id) accent else ink,
            ) {
                close()
                choose(opt.id)
            }
        }
    }
}

@Composable
fun NewChat(m: PaseoModel) {
    val tab = m.tabs.draft ?: return
    key(tab.id) { DraftPage(m, tab) }
}

@Composable
private fun DraftPage(m: PaseoModel, tab: WorkspaceTab) {
    val context = LocalContext.current
    val files = remember(tab.id) { m.filesFor("draft/${tab.id}") }
    var picking by rememberSaveable { mutableStateOf(false) }
    var filesOpen by rememberSaveable { mutableStateOf(true) }
    val data = remember(tab.draft) { tab.fields() }
    fun update(key: String, value: Any?) = m.tabs.editDraft(tab.id, data.put(key, value))
    val workspace = m.space.takeUnless { data.optBoolean("custom") }
    val cwd = data.optString("cwd")
    val title = data.optString("title")
    val prompt = data.optString("prompt")
    val providerId = data.str("provider")
    val modelId = data.str("model")
    val modeId = data.str("mode")
    val thinkingId = data.str("thinking")
    var menu by remember { mutableStateOf("") }
    val busy = m.tabs.submitting
    val worktree = data.optBoolean("worktree")
    val branch = data.optString("branch")
    val base = data.optString("base")
    val fork = data.optJSONObject("fork")
    DisposableEffect(tab.id) { onDispose { m.tabs.flush() } }
    val available =
        m.providers.filter { it.optBoolean("enabled", true) && it.str("status") != "unavailable" }
    val provider = available.find { it.str("provider") == providerId } ?: available.firstOrNull()
    val models = provider?.rows("models").orEmpty().filter { it.optBoolean("isSelectable", true) }
    val choices = provider?.rows("modes").orEmpty()
    val selectedModel =
        if (modelId.isBlank()) models.find { it.optBoolean("isDefault") }
        else findComposerModel(models, modelId)
    val thinking = selectedModel?.rows("thinkingOptions").orEmpty()
    LaunchedEffect(workspace?.id, m.daemon) {
        if (m.daemon != null) m.loadProviders(workspace?.cwd)
    }
    Screen(m, "新建会话", buttons = { NavigationTabs(m) }) {
        if (busy) {
            BusyLine(Modifier.fillMaxWidth())
            Hint("正在创建会话…", Modifier.padding(18.dp))
            return@Screen
        }
        Form {
            Panel {
                Line(I.FolderOpen, workspace?.title ?: "使用主机上的目录", workspace?.cwd.orEmpty()) {
                    menu = "work"
                }
                if (workspace != null && workspace.str("projectId").isNotBlank())
                    Line(
                        I.ForkRight,
                        "独立工作树",
                        end = { Toggle("独立工作树", worktree, { update("worktree", it) }) },
                    )
            }
            if (workspace == null) {
                Field(cwd, "项目绝对路径", Modifier.padding(top = 10.dp)) { update("cwd", it) }
                Request(
                    m,
                    cwd,
                    load = { c ->
                        delay(300)
                        c.rpc(
                            "directory_suggestions_request",
                            json(
                                "query" to cwd,
                                "includeDirectories" to true,
                                "includeFiles" to false,
                                "limit" to 5,
                            ),
                        )
                    },
                ) { result ->
                    result
                        .values("directories")
                        .filter { it != cwd }
                        .forEach { path ->
                            Line(I.Folder, path) { update("cwd", path) }
                        }
                }
            }
            if (worktree) {
                Field(branch, "新分支名称", Modifier.padding(top = 10.dp)) { update("branch", it) }
                Field(base, "基础分支，例如 main", Modifier.padding(top = 10.dp)) { update("base", it) }
            }
            Section("智能体")
            Panel {
                Line(I.AutoAwesome, provider?.str("label", provider.str("provider")) ?: "选择提供方") {
                    menu = "provider"
                }
                Line(I.Memory, "模型", selectedModel?.str("label", selectedModel.id) ?: "提供方默认") {
                    menu = "model"
                }
                if (thinking.isNotEmpty())
                    Line(
                        I.Psychology,
                        "思考强度",
                        thinking.find { it.id == thinkingId }?.str("label", thinkingId) ?: "模型默认",
                    ) {
                        menu = "thinking"
                    }
                Line(
                    I.Shield,
                    "权限模式",
                    choices.find { it.id == modeId }?.str("label", modeId) ?: "提供方默认",
                ) {
                    menu = "mode"
                }
            }
            if (fork != null)
                Panel(Modifier.padding(top = 10.dp)) {
                    Line(
                        I.ForkRight,
                        "沿用对话历史",
                        fork.str("title", m.agent?.title.orEmpty()),
                        end = { Action(I.Close, "移除历史") { update("fork", null) } },
                    )
                }
            Section("消息")
            Field(title, "会话标题（可选）") { update("title", it) }
            Field(prompt, "你想完成什么？", Modifier.padding(vertical = 12.dp), multi = true) {
                update("prompt", it)
            }
            ComposerFiles(files, false, filesOpen, false, busy, { filesOpen = !filesOpen }) {
                files.remove(it)
            }
            if (files.size < FILE_LIMIT) Line(I.Add, "添加附件") { picking = true }
            Cta(
                "创建并发送",
                !busy &&
                    m.daemon != null &&
                    provider != null &&
                    prompt.isNotBlank() &&
                    (workspace != null || cwd.isNotBlank()) &&
                    (!worktree || (base.isNotBlank() && branch.isNotBlank())),
            ) {
                if (m.tabs.submitting || m.tabs.draft?.id != tab.id) return@Cta
                m.tabs.submitting = true
                m.tabs.flush()
                m.act {
                    try {
                        val c = m.client()
                        var w = workspace
                        if (w == null || worktree) {
                            val source =
                                if (w == null) {
                                    val project =
                                        c.rpc("project.add.request", json("cwd" to cwd.trim()))
                                            .obj("project")
                                    json(
                                        "kind" to "directory",
                                        "path" to cwd.trim(),
                                        "projectId" to project.getString("projectId"),
                                    )
                                } else
                                    json(
                                        "kind" to "worktree",
                                        "projectId" to w.str("projectId"),
                                        "action" to "branch-off",
                                        "baseBranch" to base.trim(),
                                        "branchName" to branch.trim(),
                                    )
                            w =
                                c.rpc(
                                        "workspace.create.request",
                                        json("source" to source, "title" to title.ifBlank { null }),
                                        180000,
                                    )
                                    .getJSONObject("workspace")
                            m.tabs.moveDraft(tab.id, w.id)
                            m.refresh()
                        }
                        val config =
                            json(
                                "title" to title.ifBlank { null },
                                "provider" to provider!!.str("provider"),
                                "cwd" to w.cwd.ifBlank { cwd.trim() },
                                "model" to modelId.ifBlank { null },
                                "modeId" to
                                    modeId.takeIf { selected -> choices.any { it.id == selected } },
                                "thinkingOptionId" to
                                    thinkingId.takeIf { selected ->
                                        thinking.any { it.id == selected }
                                    },
                            )
                        val (images, docs) =
                            prepareComposerFiles(
                                files.toList(),
                                context.contentResolver,
                                m.info.obj("features").optBoolean("uploadedImageAttachments"),
                            ) { name, mime, bytes ->
                                check(m.daemon === c) { "连接已更改" }
                                c.upload(name, mime, bytes)
                            }
                        if (fork != null) docs.put(fork)
                        val request =
                            json(
                                "workspaceId" to w.id,
                                "idempotencyKey" to tab.id,
                                "clientMessageId" to data.str("message", tab.id),
                                "labels" to Json(),
                                "initialPrompt" to prompt,
                                "config" to config,
                                "images" to images.takeIf { it.length() > 0 },
                                "attachments" to docs.takeIf { it.length() > 0 },
                            )
                        val created =
                            c.rpc("agent.create.request", request, 120000).getJSONObject("agent")
                        if (c === m.daemon) {
                            m.tabs.created(tab.id, created)
                            if (m.agentId == created.id)
                                m.sentDocuments.accept(
                                    request.str("clientMessageId"),
                                    docs.objects(),
                                )
                        }
                    } finally {
                        m.tabs.submitting = false
                    }
                }
            }
        }
    }
    if (picking)
        AttachmentPicker(
            remaining = (FILE_LIMIT - files.size).coerceAtLeast(0),
            glass = m.glass,
            dismiss = { picking = false },
        ) { selected, captures ->
            val before = files.toList()
            val batch = context.stageAttachments(before, selected, captures)
            check(m.tabs.draft?.id == tab.id && files.toList() == before && !m.tabs.submitting) {
                "草稿已切换，请重新选择"
            }
            files.addAll(batch)
            filesOpen = true
        }
    val close = { menu = "" }
    when (menu) {
        "work" ->
            Sheet("工作区", close) {
                Line(I.Add, "使用其他目录") {
                    m.tabs.moveDraft(tab.id, "")
                    close()
                }
                m.spaces.forEach { w ->
                    Line(I.FolderOpen, w.title, w.cwd) {
                        m.tabs.moveDraft(tab.id, w.id)
                        close()
                    }
                }
            }
        "provider" ->
            Sheet("提供方", close) {
                available.forEach { p ->
                    Line(I.AutoAwesome, p.str("label", p.str("provider")), p.str("status")) {
                        update("provider", p.str("provider"))
                        update("model", "")
                        update("mode", "")
                        update("thinking", "")
                        close()
                    }
                }
                Line(I.Refresh, "重新检测") {
                    m.loadProviders(workspace?.cwd)
                    close()
                }
            }
        "model" ->
            Options("模型", models, modelId, close) {
                update("model", it)
                update("thinking", "")
            }
        "mode" -> Options("权限模式", choices, modeId, close) { update("mode", it) }
        "thinking" -> Options("思考强度", thinking, thinkingId, close) { update("thinking", it) }
    }
}
