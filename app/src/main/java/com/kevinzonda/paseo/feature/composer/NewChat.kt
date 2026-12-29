package com.kevinzonda.paseo.feature.composer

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
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.localBranch
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.*
import com.kevinzonda.paseo.feature.host.ConnectionSheet
import com.kevinzonda.paseo.feature.host.DraftProfilePicker
import com.kevinzonda.paseo.feature.provider.*
import com.kevinzonda.paseo.feature.workspace.*
import com.kevinzonda.paseo.navigation.*
import com.kevinzonda.paseo.ui.SidePanel
import com.kevinzonda.paseo.ui.rememberSidePanel
import kotlinx.coroutines.launch

@Composable
fun NewChat(m: PaseoModel) {
    val tab = m.tabs.draft ?: return
    key(tab.id) { DraftPage(m, tab) }
}

@Composable
private fun DraftPage(m: PaseoModel, tab: WorkspaceTab) {
    val resolver = LocalContext.current.contentResolver
    val data = remember(tab.draft) { tab.fields() }
    val prompt = data.optString("prompt")
    val controller = remember(m, tab.id) { DraftController(m, tab.id, prompt) }
    val files = controller.files
    val missing = data.missingDraftAttachments(files)
    var reviewMissing by remember { mutableStateOf(false) }
    val recovery = data.optJSONObject("creationRecovery")
    fun update(key: String, value: Any?) = controller.update(key, value)
    val workspace = m.space.takeUnless { data.optBoolean("custom") }
    val placement = DraftPlacement(workspace, data, m.info)
    val providerRoot = placement.cwd.ifBlank { placement.root }.takeIf { placement.hasProject || workspace != null }
    val registering = remember(m.daemon) { mutableStateOf(false) }
    val title = data.optString("title")
    val providerId = data.str("provider")
    val modeId = data.str("mode")
    val thinkingId = data.str("thinking")
    val failedImage = controller.failedImage && recovery == null
    val busy = m.tabs.submitting || recovery != null || failedImage
    val phase = m.tabs.deliveries[tab.id]?.phase
    val uploading = phase == SendPhase.Uploading
    val failedDraft = phase == SendPhase.Failed && !failedImage && recovery == null
    val imagePreview = busy && recovery == null && files.hasImage()
    val creating = busy && (!uploading || imagePreview)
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
    val connected = m.composerReady
    DisposableEffect(providerRoot, m.daemon, connected) {
        val load = if (connected) m.loadProviders(providerRoot) else null
        onDispose { load?.cancel() }
    }
    val input = rememberComposerInput(tab.id)
    val menu = rememberComposerMenu(connected) { m.composerClient() != null }
    val project = placement.projectLabel()
    val canBrowse = placement.mode == Placement.Current && workspace != null
    val config = ComposerModel(data, provider, json(
        "provider" to (provider?.str("provider", providerId) ?: providerId),
        "model" to modelId,
        "modeId" to modeId,
        "thinkingOptionId" to thinkingId,
    ), models = models)
    val targets = DraftTargets(placement, provider != null, profileIssue != null)
    fun current() = controller.current()
    fun send() {
        if (!current() || registering.value || !hasComposerInput(prompt, files)) return
        if (missing.isNotEmpty()) {
            reviewMissing = true
            return
        }
        val c = m.composerClient(sendingMessage = true) ?: return
        if (targets.required != null) {
            menu.select(targets.required)
            return
        }
        controller.submit(tab, c, placement, config, resolver) {
            input.collapse(immediate = files.hasImage())
        }
    }

    val owner = m.active?.uid to ("draft:" + tab.key)
    val drawer = rememberSidePanel(m.tabletWorkspace, owner)
    val scope = rememberCoroutineScope()
    val split = LocalWorkspaceLayout.current.split
    val backdrop = rememberCouiBackdrop()
    val bg = if (LocalDark.current) palette.background else palette.surface
    val filter = LocalSessionFilter.current
    SidePanel(
        prepareSessions = { prepareDrawerDirectory(m, filter.value) },
        drawerState = drawer,
        workspace = m.tabletWorkspace,
        owner = owner,
        drawerContent = {
            NavigationDrawerContent(m) {
                if (!split) scope.launch { drawer.close() }
            }
        },
        filesEnabled = canBrowse,
        filesContent = {
            if (canBrowse) {
                val insert: (String) -> Unit = { text ->
                    controller.change(controller.editor.insertReview(text))
                    scope.launch {
                        if (!split) drawer.close()
                        if (current()) input.focus.requestFocus()
                    }
                }
                CompositionLocalProvider(LocalInsertReview provides insert) {
                    WorkspaceDrawer(m) { scope.launch { drawer.close() } }
                }
            }
        },
    ) {
        Box(Modifier.fillMaxSize().background(bg), contentAlignment = Alignment.TopCenter) {
            ChatSurface(composer = { viewport, composer ->
                if (recovery == null) ComposerSurface(
                    m, backdrop, composer, input,
                    if (creating) TextFieldValue() else controller.editor, controller::change,
                    files, config.providerId,
                    if (provider == null && modelId.isBlank() && preferred.isNotBlank()) preferred
                    else config.label.ifBlank { ui("选择提供方") }, connected, busy,
                    current = { current() }, modeConfig = config,
                    openModel = { menu.open(if (it == "mode") ComposerPanel.Mode else targets.settings) },
                    cwd = placement.cwd, editable = !busy, uploading = uploading && !imagePreview, viewport = viewport,
                    reserved = if (missing.isEmpty() && !failedDraft) 0.dp else 42.dp,
                    notices = { resize ->
                        if (missing.isNotEmpty()) Row(
                            Modifier.fillMaxWidth().then(resize).height(42.dp)
                                .tactile { reviewMissing = true }.padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(ui("{0} 个附件未恢复，点按查看", missing.size), color = palette.error,
                                fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else if (failedDraft) {
                            SendStatus(SendPhase.Failed, ::send, Modifier.then(resize).height(42.dp))
                        }
                    },
                    onFilesChanged = { controller.rememberAttachments(it) },
                ) { size, _, voiceInput ->
                    val action = composerAction(
                        waiting = m.tabs.submitting || registering.value, running = false,
                        input = !failedImage && hasComposerInput(prompt, files), behavior = m.sendBehavior,
                    )
                    voiceInput()
                    ComposerSendButton(action, size, null, viewport.singleRow, showBusy = registering.value) { send() }
                }
            }) { viewport, dockDp ->
                val singleRow = viewport.singleRow
                val navigation = viewport.keyboardNavigation(dockDp, LocalWideWindow.current && recovery == null)
                val scroll = rememberScrollState()
                val controls = !busy && !input.expanded && !singleRow
                var controlsHeight by remember { mutableIntStateOf(0) }
                val bottom = dockDp + 12.dp
                val room = (viewport.height - viewport.header - bottom).coerceAtLeast(0.dp)
                if (recovery != null) {
                    // Recovery has no composer. Only the regular, two-row header samples this source.
                    Box(Modifier.fillMaxSize()
                        .then(if (singleRow) Modifier else Modifier.glassBackdrop(backdrop, m.glass))
                        .background(bg)
                        .padding(top = viewport.header).navigationBarsPadding(),
                        contentAlignment = Alignment.Center) {
                        CreationRecoveryPanel(m, tab, recovery, prompt)
                    }
                } else navigation.Transcript(backdrop, viewport, dockDp, singleRow && scroll.canScrollBackward) {
                    if (imagePreview) {
                        Column(Modifier.fillMaxSize().verticalScroll(scroll, reverseScrolling = true)
                            .padding(viewport.transcriptPadding(dockDp)), horizontalAlignment = Alignment.End) {
                            ImagePrompt(m, prompt, files, singleRow, when {
                                failedImage -> SendPhase.Failed
                                uploading -> SendPhase.Uploading
                                else -> SendPhase.Awaiting
                            }, ::send)
                            if (failedImage) LinkButton(onClick = controller::continueEditing) {
                                Text(ui("继续编辑"))
                            }
                        }
                    } else if (creating) {
                        val motion = LocalMotion.current
                        val enter = remember(motion) { if (motion) Animatable(0f) else null }
                        LaunchedEffect(enter) { enter?.animateTo(1f, tween(PaseoMotion.Move)) }
                        PendingPrompt(m, tab.id, prompt, files, singleRow, Modifier.fillMaxSize().verticalScroll(scroll)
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
                // A draft has no scrolling transcript. Keep the island fully joined.
                navigation.ChatHeader(
                    m, null, viewport, backdrop, progress = { 1f },
                    onDrawer = { scope.launch { drawer.open() } },
                    onConnection = { menu.open(ComposerPanel.Connection) }, draftTitle = title, draftProject = project,
                ) {
                    if (canBrowse) ChatFilesAction(drawer, scope)
                    Action(I.MoreHoriz, ui("更多操作"), Modifier.size(48.dp)) {
                        if (!busy) menu.open(ComposerPanel.More)
                    }
                }
                FloatingVisibility(controls, Modifier.align(Alignment.BottomCenter)
                    .widthIn(max = LocalComposerWidth.current).padding(bottom = dockDp)) {
                    // Keep the button shadows inside the scroll clip on short screens.
                    Column(Modifier.fillMaxWidth().heightIn(max = room + 12.dp)
                        .verticalScroll(rememberScrollState(), reverseScrolling = true)
                        .padding(top = 8.dp, bottom = 12.dp)
                        .onSizeChanged { controlsHeight = it.height }) {
                        if (canBrowse) WorkspaceSetupDock(m, workspace, backdrop, draft = true)
                        if (profileIssue != null && (connected || provider != null))
                            Text(profileIssue, Modifier.tactile { menu.open(ComposerPanel.Model) }.padding(horizontal = 18.dp),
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
                                    menu.open(targets.work)
                                }
                                TaskDockSlot(branch) { label ->
                                    DraftChip(backdrop, m.glass, I.ForkRight, label, width * .53f,
                                        highlight = !placement.ready) { menu.open(targets.branch) }
                                }
                                if (registering.value) Spinner(Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
    if (reviewMissing && missing.isNotEmpty() && !busy) {
        Confirm(ui("请重新添加附件"), missing.joinToString("\n"),
            { reviewMissing = false }, ui("忽略缺失附件")) {
            controller.rememberAttachments(files, ignoreMissing = true)
        }
    }
    val close = menu::close
    when (val panel = menu.visible(connected)) {
        ComposerPanel.Connection -> ConnectionSheet(m, close)
        ComposerPanel.Work, ComposerPanel.Options, ComposerPanel.Placement -> WorkspacePlacementSheet(
            m, tab, placement, registering, panel.tab, close, ::update,
        )
        ComposerPanel.More -> Sheet(ui("更多操作"), close) {
            Line(I.Edit, ui("会话标题（可选）"), title) { menu.open(ComposerPanel.Title) }
            Line(I.FolderOpen, ui("工作区"), placement.cwd.ifBlank { project }) { menu.open(ComposerPanel.Options) }
            Line(I.Tune, ui("模型与权限"), config.label) { menu.open(targets.settings) }
            Line(I.Cloud, ui("连接状态")) { menu.open(ComposerPanel.Connection) }
        }
        ComposerPanel.Title -> Prompt(ui("会话标题（可选）"), title, close = close) { update("title", it) }
        ComposerPanel.Model, ComposerPanel.Thinking, ComposerPanel.Mode -> ModelSettings(
            config, panel.tab, menu::switchModel, close, allowSwitch = true,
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
        ComposerPanel.Provider ->
            Sheet(ui("提供方"), close) {
                ChoiceGroup {
                    available.forEach { p ->
                        val id = p.str("provider")
                        val selected = id == provider?.str("provider")
                        ChoiceRow(p.str("label", id), selected, p.providerStatusLabel()) {
                            if (!selected && current()) {
                                val fields = m.tabs.draft?.fields() ?: return@ChoiceRow
                                m.tabs.editDraft(tab.id, fields.withDraftProfile(null, "").put("provider", id))
                                menu.select(ComposerPanel.Model)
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
        else -> Unit
    }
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
    m: PaseoModel, draft: String, prompt: String, files: List<PendingFile>, compact: Boolean, modifier: Modifier,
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
        val pending = m.daemon?.creating?.collectAsState()?.value.orEmpty()
        val progress = pending["agent" to draft] ?: pending["workspace" to "workspace/$draft"]
        val label = progress?.let { it.label(it.phase.collectAsState().value) } ?: ui("正在创建会话…")
        SendStatus(SendPhase.Awaiting, {}, Modifier.padding(top = 8.dp), label)
    }
}
