package com.kevinzonda.paseo

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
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
    val fork = data.optJSONObject("fork")
    DisposableEffect(tab.id) { onDispose { m.tabs.flush() } }
    val available =
        m.providers.filter { it.optBoolean("enabled", true) && it.str("status") != "unavailable" }
    val provider = available.find { it.str("provider") == providerId }
        ?: available.firstOrNull()?.takeUnless { data.has("profileHost") }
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
    fun change(value: TextFieldValue) {
        if (!current()) return
        if (value.text != editor.text) update("prompt", value.text)
        editor = value
    }
    fun send() {
        if (!current() || registering.value || prompt.isBlank()) return
        val c = m.composerClient(sendingMessage = true) ?: return
        if (destination != null) {
            menu = destination
            return
        }
        val selected = provider ?: return
        if (m.tabs.draft != tab || editor.text != prompt) return
        val attached = files.toList()
        input.filesOpen = false
        input.expanded = false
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
                        "initialPrompt" to prompt,
                        "config" to launch,
                        "images" to images.takeIf { it.length() > 0 },
                        "attachments" to docs.takeIf { it.length() > 0 },
                    )
                check(m.daemon === c) { ui("连接已更改") }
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
                if (m.active?.uid == c.host.uid) m.tabs.submitting = false
            }
        }
    }

    val drawer = rememberSidePanel()
    val scope = rememberCoroutineScope()
    val split = LocalWorkspaceLayout.current.split
    val backdrop = rememberCouiBackdrop()
    val bg = if (LocalDark.current) palette.background else palette.surface
    SidePanel(
        drawerState = drawer,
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
            BoxWithConstraints(Modifier.widthIn(max = 726.dp).fillMaxSize().imePadding()) {
                Box(Modifier.matchParentSize().couiBackdrop(backdrop).background(bg))
                val viewport = chatViewport(maxHeight)
                val short = maxHeight < 300.dp || viewport.singleRow
                val width = maxWidth
                Column(Modifier.fillMaxSize().then(if (short) Modifier.statusBarsPadding() else Modifier)) {
                    if (!short) NavigationTabs(m) { count, open ->
                        ChatIsland(
                            m, null, backdrop, 0f, { scope.launch { drawer.open() } }, open, count,
                            draftTitle = title, draftProject = project,
                        ) {
                            if (canBrowse) Action(I.ViewSidebar, ui("文件与改动"), Modifier.size(48.dp)) {
                                scope.launch { if (drawer.target == PanelSide.Files) drawer.close() else drawer.files() }
                            }
                            Action(I.MoreHoriz, ui("更多操作"), Modifier.size(48.dp)) {
                                if (!busy) menu = "more"
                            }
                        }
                    }
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        if (recovery != null) CreationRecoveryPanel(m, tab, recovery, prompt)
                        else if (busy) PendingPrompt(m, prompt)
                        else if (maxHeight >= 128.dp && !input.expanded) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                ProviderIcon(config.providerId, size = 46.dp, tint = ink)
                                Text(ui("开始对话"), color = ink, fontSize = 22.sp,
                                    fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    if (!busy && !input.expanded && !short) {
                        if (canBrowse) WorkspaceSetupDock(m, workspace, backdrop, draft = true)
                        if (profileIssue != null && (connected || provider != null))
                            Text(profileIssue, Modifier.tactile { remoteMenu("model") }.padding(horizontal = 18.dp),
                                color = palette.error, fontSize = 13.sp, maxLines = 2)
                        if (fork != null)
                            Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(I.ForkRight, null, Modifier.size(16.dp), muted)
                                Text(ui("沿用对话历史") + " · " + fork.str("title"),
                                    Modifier.weight(1f).padding(start = 6.dp), color = muted, fontSize = 13.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Action(I.Close, ui("移除历史")) { update("fork", null) }
                            }
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val branch = placement.branchLabel()
                            DraftChip(I.FolderOpen, project.ifBlank { ui("选择工作区") },
                                Modifier.widthIn(max = width * if (branch != null) .53f else .88f),
                                highlight = project.isBlank()) { remoteMenu(workMenu) }
                            if (branch != null)
                                DraftChip(I.ForkRight, branch, Modifier.weight(1f, false),
                                    highlight = !placement.ready) { remoteMenu(branchMenu) }
                            if (registering.value) Spinner(Modifier.size(18.dp))
                        }
                    }
                    if (recovery == null) ComposerSurface(
                        m, backdrop, Modifier.keepPanelStill(), input,
                        if (busy) TextFieldValue() else editor, { change(it) },
                        files, config.providerId,
                        if (provider == null && modelId.isBlank() && preferred.isNotBlank()) preferred
                        else config.label.ifBlank { ui("选择提供方") }, connected, busy,
                        current = { current() }, openModel = { remoteMenu(settings) },
                        cwd = placement.cwd, editable = !busy, viewport = viewport,
                    ) { size, _ ->
                        val action = when {
                            busy || registering.value -> ComposerAction.BUSY
                            prompt.isBlank() -> ComposerAction.EMPTY
                            else -> ComposerAction.SEND
                        }
                        ComposerSendButton(action, size, null, viewport.singleRow) { send() }
                    }
                }
            }
        }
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
                        ChoiceRow(p.str("label", id), id == provider?.str("provider"), p.providerStatusLabel()) {
                            if (id != providerId && current()) {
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
    icon: ImageVector, label: String, modifier: Modifier, highlight: Boolean, click: () -> Unit,
) {
    val tint = if (highlight) accent else ink
    Row(modifier.heightIn(min = 44.dp).tactile(click).semantics { role = Role.Button },
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.background(if (highlight) accent.copy(.10f) else palette.surfaceVariant, CircleShape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(16.dp), tint)
            Text(label, Modifier.weight(1f, false), color = tint, fontSize = 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(I.ExpandMore, null, Modifier.size(14.dp), tint)
        }
    }
}

@Composable
private fun PendingPrompt(m: PaseoModel, prompt: String) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        horizontalAlignment = Alignment.End) {
        Text(prompt, Modifier.fillMaxWidth(.9f).wrapContentWidth(Alignment.End)
            .background(if (LocalDark.current) ink.copy(.14f) else palette.primaryContainer,
                RoundedCornerShape(22.dp, 22.dp, 8.dp, 22.dp)).padding(15.dp, 11.dp),
            color = ink, fontSize = m.font.sp, lineHeight = (m.font * 1.54f).sp)
        val progress = m.daemon?.creating?.collectAsState()?.value
        val label = progress?.let { it.label(it.phase.collectAsState().value) } ?: ui("正在创建会话…")
        Hint(label, Modifier.padding(top = 8.dp))
    }
}
