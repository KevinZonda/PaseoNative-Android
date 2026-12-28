package com.kevinzonda.paseo

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import kotlinx.coroutines.launch

@Composable
fun NewChat(m: PaseoModel) {
    val tab = m.tabs.draft ?: return
    key(tab.id) { DraftPage(m, tab) }
}

@Composable
private fun DraftPage(m: PaseoModel, tab: WorkspaceTab) {
    val context = LocalContext.current
    val files = remember(tab.id) { m.filesFor("draft/${tab.id}") }
    val data = remember(tab.draft) { tab.fields() }
    val missing = data.missingDraftAttachments(files)
    var reviewMissing by remember { mutableStateOf(false) }
    val recovery = data.optJSONObject("creationRecovery")
    // IME callbacks can outlive a settings sheet. Merge into the current tab, never a captured snapshot.
    fun update(key: String, value: Any?) {
        val live = m.tabs.draft?.takeIf { it.id == tab.id && !m.tabs.submitting } ?: return
        m.tabs.editDraft(tab.id, live.updatedFields(key, value))
    }
    val workspace = m.space.takeUnless { data.optBoolean("custom") }
    val placement = DraftPlacement(workspace, data, m.info)
    val providerRoot = placement.cwd.ifBlank { placement.root }.takeIf { placement.hasProject || workspace != null }
    val registering = remember(m.daemon) { mutableStateOf(false) }
    val title = data.optString("title")
    val prompt = data.optString("prompt")
    val providerId = data.str("provider")
    val modeId = data.str("mode")
    val thinkingId = data.str("thinking")
    var menu by remember { mutableStateOf("") }
    val busy = m.tabs.submitting || recovery != null
    val uploading = m.tabs.uploadingDraft == tab.id
    val creating = busy && !uploading
    val fork = data.optJSONObject("fork")
    DisposableEffect(tab.id) { onDispose { m.tabs.flush() } }
    val available =
        m.providers.filter { it.optBoolean("enabled", true) && it.str("status") != "unavailable" }
    val provider = data.draftProvider(available)
    val profileIssue = profileUnavailable(data, provider, m.active?.uid)
    val models = provider?.orderedModels().orEmpty()
    val preferred = data.str("preferredModel")
    val modelId = if (!data.has("model") && providerId == provider?.str("provider"))
        findComposerModel(models, preferred)?.id.orEmpty() else data.str("model")
    val choices = provider?.rows("modes").orEmpty()
    val connected = m.composerReady
    DisposableEffect(providerRoot, m.daemon, connected) {
        val load = if (connected) m.loadProviders(providerRoot) else null
        onDispose { load?.cancel() }
    }
    val input = rememberComposerInput(tab.id)
    var editor by remember { mutableStateOf(TextFieldValue(prompt, TextRange(prompt.length))) }
    val close = { menu = "" }
    fun remoteMenu(next: String) {
        if (m.composerClient() != null) menu = next
    }
    val project = placement.projectLabel()
    val canBrowse = placement.mode == Placement.Current && workspace != null
    val config = ComposerModel(data, provider, json(
        "provider" to (provider?.str("provider", providerId) ?: providerId),
        "model" to modelId,
        "modeId" to modeId,
        "thinkingOptionId" to thinkingId,
    ), models = models)
    val settings = if (provider == null && profileIssue == null) "provider" else "model"
    val workMenu = if (placement.mode == Placement.Directory && !placement.hasProject &&
        placement.cwd.isNotBlank()) "options" else "work"
    val branchMenu = when (placement.mode) {
        Placement.Current, Placement.Directory -> "placement"
        else -> "options"
    }
    val destination = when {
        !placement.ready && (placement.hasProject || placement.newBranch || placement.isPr) -> "options"
        !placement.ready -> workMenu
        provider == null || profileIssue != null -> settings
        else -> null
    }
    fun current() = m.page == Page.NewChat && m.tabs.draft?.id == tab.id && !m.tabs.submitting && recovery == null
    fun rememberAttachments(before: List<PendingFile>, ignoreMissing: Boolean = false) {
        if (!current()) return
        val fields = m.tabs.draft?.fields() ?: return
        m.tabs.editDraft(tab.id, fields.recordDraftAttachments(before, files, ignoreMissing))
        m.tabs.flush()
    }
    fun change(value: TextFieldValue) {
        if (!current()) return
        if (value.text != editor.text) update("prompt", value.text)
        editor = value
    }
    fun send() {
        if (!current() || registering.value || !hasComposerInput(prompt, files)) return
        if (missing.isNotEmpty()) {
            reviewMissing = true
            return
        }
        val c = m.composerClient(sendingMessage = true) ?: return
        if (destination != null) {
            menu = destination
            return
        }
        val selected = provider ?: return
        if (m.tabs.draft != tab || editor.text != prompt) return
        val attached = files.toList()
        // Keep the draft and its attachment strip in place until the host can start creation.
        if (attached.isNotEmpty()) m.tabs.uploadingDraft = tab.id
        else {
            input.filesOpen = false
            input.expanded = false
        }
        m.tabs.submitting = true
        m.tabs.flush()
        m.act {
            try {
                val w = placement.resolve(c, tab.id, title) { m.daemon === c }
                check(m.daemon === c) { ui("连接已更改") }
                if (placement.mode != Placement.Current) {
                    m.tabs.moveDraft(tab.id, w.id)
                    m.refresh(c)
                }
                val launch =
                    json(
                        "title" to title.ifBlank { null },
                        "provider" to selected.str("provider"),
                        "cwd" to w.cwd,
                        "model" to modelId.ifBlank { null },
                        "modeId" to
                            modeId.takeIf { selected -> choices.any { it.id == selected } },
                        "thinkingOptionId" to
                            thinkingId.takeIf { selected ->
                                config.thinking.any { it.id == selected }
                            },
                    )
                launch.addProfileToLaunch(data, c.host.uid, m.info)
                val (images, docs) =
                    m.prepareComposerFiles(
                        attached,
                        context.contentResolver,
                        m.info.obj("features").optBoolean("uploadedImageAttachments"),
                        cwd = w.cwd,
                    ) { name, mime, bytes ->
                        check(m.daemon === c) { ui("连接已更改") }
                        c.upload(name, mime, bytes)
                    }
                if (fork != null) docs.put(fork)
                val request =
                    json(
                        "workspaceId" to w.id,
                        "idempotencyKey" to tab.id,
                        "clientMessageId" to data.str("message", tab.id),
                        "labels" to Json(),
                        "initialPrompt" to prompt.takeIf { it.isNotBlank() },
                        "config" to launch,
                        "images" to images.takeIf { it.length() > 0 },
                        "attachments" to docs.takeIf { it.length() > 0 },
                    )
                check(m.daemon === c) { ui("连接已更改") }
                if (m.tabs.uploadingDraft == tab.id) {
                    m.tabs.uploadingDraft = null
                    input.filesOpen = false
                    input.expanded = false
                }
                val created =
                    c.createWithProgress("agent.create.request", request, 120000)
                if (c === m.daemon) {
                    m.tabs.created(tab.id, created)
                    if (m.agentId == created.id)
                        m.sentDocuments.accept(
                            request.str("clientMessageId"),
                            docs.objects(),
                        )
                }
            } catch (interrupted: InterruptedCreation) {
                m.rememberInterruptedCreation(c, tab.id, interrupted)
            } finally {
                if (m.tabs.uploadingDraft == tab.id) m.tabs.uploadingDraft = null
                if (m.active?.uid == c.host.uid) m.tabs.submitting = false
            }
        }
    }

    val owner = m.active?.uid to ("draft:" + tab.key)
    val drawer = rememberSidePanel(m.tabletWorkspace, owner)
    val scope = rememberCoroutineScope()
    val split = LocalWorkspaceLayout.current.split
    val backdrop = rememberCouiBackdrop()
    val bg = if (LocalDark.current) palette.background else palette.surface
    SidePanel(
        drawerState = drawer,
        workspace = m.tabletWorkspace,
        owner = owner,
        drawerContent = {
            NavigationDrawerContent(m, split || drawer.isOpen) {
                if (!split) scope.launch { drawer.close() }
            }
        },
        filesEnabled = canBrowse,
        filesContent = {
            if (canBrowse) {
                val summary = remember { mutableStateOf<WorkspaceChangeSummary?>(null) }
                val insert: (String) -> Unit = { text ->
                    val start = editor.selection.min
                    val value = if (start > 0 && !editor.text[start - 1].isWhitespace()) " $text" else text
                    change(TextFieldValue(editor.text.replaceRange(start, editor.selection.max, value),
                        TextRange(start + value.length)))
                    scope.launch {
                        if (!split) drawer.close()
                        if (current()) input.focus.requestFocus()
                    }
                }
                CompositionLocalProvider(LocalInsertReview provides insert) {
                    WorkspaceDrawer(m, summary) { scope.launch { drawer.close() } }
                }
            }
        },
    ) {
        Box(Modifier.fillMaxSize().background(bg), contentAlignment = Alignment.TopCenter) {
            ChatSurface { viewport, dockDp, composer ->
                val singleRow = viewport.singleRow
                val scroll = rememberScrollState()
                val controls = !busy && !input.expanded && !singleRow
                var controlsHeight by remember { mutableIntStateOf(0) }
                val bottom = dockDp + 12.dp
                val room = (viewport.height - viewport.header - bottom).coerceAtLeast(0.dp)
                if (recovery != null) {
                    Box(Modifier.fillMaxSize().couiBackdrop(backdrop).background(bg)
                        .padding(top = viewport.header).navigationBarsPadding(),
                        contentAlignment = Alignment.Center) {
                        CreationRecoveryPanel(m, tab, recovery, prompt)
                    }
                } else ChatTranscript(backdrop, viewport, dockDp, singleRow && scroll.canScrollBackward) {
                    if (creating) {
                        val motion = LocalMotion.current
                        val enter = remember(motion) { if (motion) Animatable(0f) else null }
                        LaunchedEffect(enter) { enter?.animateTo(1f, tween(PaseoMotion.Move)) }
                        PendingPrompt(m, prompt, files, singleRow, Modifier.fillMaxSize().verticalScroll(scroll)
                            .padding(viewport.transcriptPadding(dockDp)).messageArrival(enter))
                    } else if (!singleRow) {
                        val reserved = with(LocalDensity.current) { controlsHeight.toDp() }
                        Box(Modifier.fillMaxSize().padding(top = viewport.header, bottom = bottom + reserved),
                            contentAlignment = Alignment.Center) {
                            FloatingVisibility(controls && room - reserved >= 96.dp, edge = Alignment.CenterVertically) {
                                EmptyContent(ui("开始对话")) { ProviderIcon(config.providerId, size = 40.dp) }
                            }
                        }
                    }
                }
                NavigationTabs(m) { count, open ->
                    // A draft has no scrolling transcript. Keep the island fully joined.
                    if (!singleRow) ChatIsland(
                        m, null, backdrop, progress = 1f,
                        onDrawer = { scope.launch { drawer.open() } }, onTabs = open, tabCount = count,
                        onConnection = { menu = "connection" }, draftTitle = title, draftProject = project,
                    ) {
                        if (canBrowse) ChatFilesAction(drawer, scope)
                        Action(I.MoreHoriz, ui("更多操作"), Modifier.size(48.dp)) {
                            if (!busy) menu = "more"
                        }
                    }
                }
                FloatingVisibility(controls, Modifier.align(Alignment.BottomStart).padding(bottom = dockDp)) {
                    // Keep the button shadows inside the scroll clip on short screens.
                    Column(Modifier.fillMaxWidth().heightIn(max = room + 12.dp)
                        .verticalScroll(rememberScrollState(), reverseScrolling = true)
                        .padding(top = 8.dp, bottom = 12.dp)
                        .onSizeChanged { controlsHeight = it.height }) {
                        if (canBrowse) WorkspaceSetupDock(m, workspace, backdrop, draft = true)
                        if (profileIssue != null && (connected || provider != null))
                            Text(profileIssue, Modifier.tactile { remoteMenu("model") }.padding(horizontal = 18.dp),
                                color = palette.error, fontSize = 13.sp, maxLines = 2)
                        if (fork != null)
                            Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(I.ForkRight, null, Modifier.size(16.dp), muted)
                                Text(ui("沿用对话历史") + " " + fork.str("title"),
                                    Modifier.weight(1f).padding(start = 6.dp), color = muted, fontSize = 13.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Action(I.Close, ui("移除历史")) { update("fork", null) }
                            }
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val width = maxWidth
                            val branch = placement.branchLabel()
                            TaskDockRow {
                                DraftChip(backdrop, m.glass, I.FolderOpen, project.ifBlank { ui("选择工作区") },
                                    width * if (branch != null) .53f else .88f, highlight = project.isBlank()) {
                                    remoteMenu(workMenu)
                                }
                                TaskDockSlot(branch) { label ->
                                    DraftChip(backdrop, m.glass, I.ForkRight, label, width * .53f,
                                        highlight = !placement.ready) { remoteMenu(branchMenu) }
                                }
                                if (registering.value) Spinner(Modifier.size(18.dp))
                            }
                        }
                    }
                }
                if (recovery == null) ComposerSurface(
                    m, backdrop, composer, input,
                    if (creating) TextFieldValue() else editor, { change(it) },
                    files, config.providerId,
                    if (provider == null && modelId.isBlank() && preferred.isNotBlank()) preferred
                    else config.label.ifBlank { ui("选择提供方") }, connected, busy,
                    current = { current() }, modeConfig = config,
                    openModel = { remoteMenu(if (it == "mode") "mode" else settings) },
                    cwd = placement.cwd, editable = !busy, uploading = uploading, viewport = viewport,
                    reserved = if (missing.isEmpty()) 0.dp else 42.dp,
                    notices = { resize ->
                        if (missing.isNotEmpty()) Row(
                            Modifier.fillMaxWidth().then(resize).height(42.dp)
                                .tactile { reviewMissing = true }.padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(ui("{0} 个附件未恢复，点按查看", missing.size), color = palette.error,
                                fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    onFilesChanged = { rememberAttachments(it) },
                ) { size, _, voiceInput ->
                    val action = composerAction(
                        waiting = busy || registering.value, running = false,
                        input = hasComposerInput(prompt, files), behavior = m.sendBehavior,
                    )
                    voiceInput()
                    ComposerSendButton(action, size, null, singleRow) { send() }
                }
            }
        }
    }
    if (reviewMissing && missing.isNotEmpty() && !busy) {
        Confirm(ui("请重新添加附件"), missing.joinToString("\n"),
            { reviewMissing = false }, ui("忽略缺失附件")) {
            rememberAttachments(files, ignoreMissing = true)
        }
    }
    if (menu == "connection") {
        ConnectionSheet(m, close)
        return
    }
    if (!connected && menu.isNotEmpty() && menu != "more" && menu != "title") {
        LaunchedEffect(menu) { close() }
        return
    }
    when (menu) {
        "work", "options", "placement" -> WorkspacePlacementSheet(
            m, tab, placement, registering, if (menu == "placement") "mode" else menu, close, ::update,
        )
        "more" -> Sheet(ui("更多操作"), close) {
            Line(I.Edit, ui("会话标题（可选）"), title) { menu = "title" }
            Line(I.FolderOpen, ui("工作区"), placement.cwd.ifBlank { project }) { remoteMenu("options") }
            Line(I.Tune, ui("模型与权限"), config.label) { remoteMenu(settings) }
            Line(I.Cloud, ui("连接状态")) { menu = "connection" }
        }
        "title" -> Prompt(ui("会话标题（可选）"), title, close = close) { update("title", it) }
        "model", "thinking", "mode" -> ModelSettings(
            config, menu, { menu = it }, close, allowSwitch = true,
            refresh = { if (m.composerClient() != null) m.loadProviders(providerRoot, force = true) },
            profile = {
                DraftProfilePicker(m, tab, data, available, profileIssue)
                DraftProviderOptions(m, config, tab, providerRoot ?: placement.cwd)
                ProviderHelp(m, config.provider, providerRoot)
            },
        ) { key, id ->
            if (current()) update(key, id)
            close()
        }
        "provider" ->
            Sheet(ui("提供方"), close) {
                ChoiceGroup {
                    available.forEach { p ->
                        val id = p.str("provider")
                        val selected = id == provider?.str("provider")
                        ChoiceRow(p.str("label", id), selected, p.providerStatusLabel()) {
                            if (!selected && current()) {
                                val fields = m.tabs.draft?.fields() ?: return@ChoiceRow
                                m.tabs.editDraft(tab.id, fields.withDraftProfile(null, "").put("provider", id))
                                menu = "model"
                            } else close()
                        }
                    }
                }
                ProviderIssues(m, providerRoot)
                Line(I.Refresh, ui("重新检测"), end = {}) {
                    if (m.composerClient() != null) m.loadProviders(providerRoot, force = true)
                    close()
                }
            }
    }
}

internal fun WorkspaceTab.updatedFields(key: String, value: Any?) = fields().apply {
    if (key == "model") remove("thinking")
    put(key, value)
}

internal fun DraftPlacement.projectLabel(): String = when (mode) {
    Placement.Managed -> ui("无项目")
    Placement.Current -> workspace?.title.orEmpty()
    else -> project?.str("projectDisplayName", projectId)
        ?: cwd.replace('\\', '/').trimEnd('/').substringAfterLast('/').ifBlank { cwd }
}

internal fun DraftPlacement.branchLabel(): String? {
    if (!hasProject || choices.none { it != mode && it != Placement.Managed }) return null
    return when (mode) {
        Placement.Current -> workspace?.str("branch", mode.label)
        Placement.Existing -> target.str("treeBranch", mode.label)
        Placement.Checkout -> localBranch(base).ifBlank { mode.label }
        Placement.Branch, Placement.BranchFromPr -> branch.ifBlank { mode.label }
        Placement.PullRequest -> if (pr.has("number")) "PR #${pr.optInt("number")}" else mode.label
        Placement.Managed -> null
        Placement.Directory -> mode.label
    }
}

@Composable
private fun DraftChip(
    backdrop: CouiBackdrop, glass: Int, icon: ImageVector, label: String,
    maxWidth: Dp, highlight: Boolean, click: () -> Unit,
) {
    val tint = if (highlight) accent else ink
    TaskDockButton(backdrop, glass, click, Modifier.widthIn(max = maxWidth).heightIn(min = 44.dp)) {
        Icon(icon, null, Modifier.size(16.dp), tint)
        Text(label, Modifier.weight(1f, false), color = tint, fontSize = 13.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(I.ExpandMore, null, Modifier.size(14.dp), tint)
    }
}

@Composable
private fun PendingPrompt(
    m: PaseoModel, prompt: String, files: List<PendingFile>, compact: Boolean, modifier: Modifier,
) {
    Column(modifier, horizontalAlignment = Alignment.End) {
        UserMessageBubble(compact) {
            files.forEach { file ->
                Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilePreview(file, Modifier.size(if (compact) 32.dp else 56.dp))
                    Text(file.name, Modifier.weight(1f, false).padding(start = 8.dp),
                        color = ink, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (prompt.isNotBlank()) UserMessageText(m, prompt)
        }
        val progress = m.daemon?.creating?.collectAsState()?.value
        val label = progress?.let { it.label(it.phase.collectAsState().value) } ?: ui("正在创建会话…")
        Hint(label, Modifier.padding(top = 8.dp))
    }
}
