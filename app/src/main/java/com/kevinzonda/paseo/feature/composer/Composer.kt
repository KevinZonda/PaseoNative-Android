package com.kevinzonda.paseo.feature.composer

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.menu.CouiMenuItem
import com.itos.coui.menu.Menu
import com.itos.coui.menu.couiMenuAnchor
import com.itos.coui.menu.rememberCouiMenuAnchor
import com.itos.coui.theme.LocalCouiTextStyle
import com.kevinzonda.paseo.*
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.protocol.ComposerSuggestion
import com.kevinzonda.paseo.core.protocol.allowsDictation
import com.kevinzonda.paseo.core.protocol.composerSuggestions
import com.kevinzonda.paseo.core.storage.Conversation
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.feature.chat.ChatViewport
import com.kevinzonda.paseo.feature.chat.JumpToLatestButton
import com.kevinzonda.paseo.feature.provider.ProviderIcon
import com.kevinzonda.paseo.feature.provider.QueueDraftBanner
import com.kevinzonda.paseo.feature.provider.SwitchProviderSheet
import com.kevinzonda.paseo.feature.tools.allowsVoice
import com.kevinzonda.paseo.navigation.BackMotion
import com.kevinzonda.paseo.navigation.HandleBack
import com.kevinzonda.paseo.navigation.LocalPageActive
import kotlinx.coroutines.*

@Composable
internal fun Composer(
    m: PaseoModel,
    a: Json,
    backdrop: CouiBackdrop,
    modifier: Modifier,
    viewport: ChatViewport,
    jump: (() -> Unit)?,
    pendingCount: Int = 0,
    pendingRetry: MutableState<LocalMessage?>,
    messageStarted: () -> Unit,
) {
    val route = Conversation(m.active?.uid.orEmpty(), m.workspaceId, a.id)
    val controller = remember(m, route) { ConversationComposer(m, route) }
    val key = controller.key
    val state = controller.draft
    var editor by state::editor
    val draft = editor.text
    val input = rememberComposerInput(key)
    val focus = input.focus
    val keyboard = LocalSoftwareKeyboardController.current
    val resolver = LocalContext.current.contentResolver
    fun current() = controller.current()
    DisposableEffect(route) { onDispose { controller.persist(editor.text) } }
    LaunchedEffect(key, draft) {
        delay(300)
        controller.persist(draft)
    }
    LaunchedEffect(m.insertText) {
        if (m.insertText.isNotEmpty() && current()) {
            editor = editor.insertReview(m.insertText)
            m.insertText = ""
            focus.requestFocus()
            keyboard?.show()
        }
    }
    val files = state.files
    val online = m.composerReady
    val menu = rememberComposerMenu(online) { m.composerClient() != null }
    val pending = m.pendingTurn?.takeIf { it.route == route && it.client === m.daemon }
    val waiting = m.sending || m.uploading || state.withdrawing || pending != null
    val stopping = m.isStopping(route) || pending?.stopRequested == true
    val staged = state.staged
    val providerId = staged?.str("provider") ?: a.str("provider")
    val provider = m.providers.find { it.str("provider") == providerId }
    val config = remember(a, provider, staged) { ComposerModel(a, provider, staged) }
    val meter = remember(a) { composerUsage(a.obj("lastUsage")) }
    val hasInput = hasComposerInput(draft, files)
    val supportsQueue = m.info.obj("features").opt("agentMessageQueue") == true
    val action = if (pending != null) ComposerAction.STOP else composerAction(
        waiting, a.busy, hasInput, m.sendBehavior,
        switchProvider = staged != null, restored = state.preferQueue,
    )
    LaunchedEffect(state, hasInput) {
        if (!hasComposerInput(state.editor.text, state.files)) state.preferQueue = false
    }
    LaunchedEffect(staged, a.str("provider"), waiting) {
        if (!waiting && staged != null && providerId == a.str("provider") && state.staged === staged)
            state.staged = null
    }
    LaunchedEffect(state.annotated) {
        if (state.annotated && current()) {
            state.annotated = false
            input.filesOpen = true
        }
    }
    LaunchedEffect(state.restored) {
        if (state.restored && current()) {
            state.restored = false
            input.filesOpen = files.isNotEmpty()
            focus.requestFocus()
            keyboard?.show()
        }
    }
    val delivery = state.delivery
    val attempt = delivery.attempt
    val matches = attempt != null && attempt.matches(draft, files, staged)
    LaunchedEffect(attempt, matches, delivery.failed, waiting, m.daemon) {
        if (delivery.attempt !== attempt) return@LaunchedEffect
        // A disconnected request can return without a receipt. Keep its id for manual retry.
        if (attempt != null && !waiting) delivery.fail(attempt)
        if (attempt != null && delivery.failed && !matches) delivery.clear(attempt)
    }
    fun readyToSend() = m.composerClient(sendingMessage = true) != null
    fun stopCurrentTask() {
        if (!current() || input.recentSend != null || state.withdrawing || m.pendingTurn !== pending) return
        if (pending != null) {
            if (m.composerClient() === pending.client) pending.stopRequested = true
        } else if (m.agent?.busy == true && !m.sending && !m.uploading && m.composerClient() != null) {
            m.stopTask(route)
        }
    }
    fun send(choice: ComposerAction, retry: LocalMessage? = null) {
        if (m.isStopping(route)) return
        controller.send(choice, config, resolver, retry, started = {
            input.collapse(immediate = true)
            messageStarted()
        }) {
            input.recentSend = Any()
            if (choice == ComposerAction.QUEUE) input.collapse()
        }
    }
    pendingRetry.value?.let { retry ->
        val choice = retry.attempt.choice
        fun submit() {
            pendingRetry.value = null
            if (waiting || stopping) m.error = ui("正在处理上一条消息")
            else send(choice, retry)
        }
        if (choice == ComposerAction.SEND && retry.attempt.staged == null)
            LaunchedEffect(retry) { submit() }
        else RetryConfirmation(choice, { pendingRetry.value = null }, ::submit)
    }
    ComposerSurface(
        m, backdrop, modifier, input, editor, { editor = it }, files,
        config.providerId, config.label, online, waiting,
        current = { current() && !m.sending && !m.uploading },
        modeConfig = config,
        openModel = { menu.open(modelPanel(it)) },
        hasSendOptions = action.behavior != null,
        agentId = a.id, cwd = a.cwd, uploading = m.uploading,
        viewport = viewport, jump = jump, pendingCount = pendingCount,
        reserved = (if (delivery.failed) 38.dp else 0.dp) +
            (if (state.recovered != null || staged != null) 42.dp else 0.dp),
        notices = { resize ->
            Box(Modifier.fillMaxWidth().then(resize), contentAlignment = Alignment.TopEnd) {
                DeliveryFailure(delivery, !waiting && matches, ::readyToSend) { send(it) }
            }
            Box(resize) {
                if (state.recovered != null || staged != null)
                    QueueDraftBanner(state, config.providerLabel, a.busy, waiting) { m.error = it }
            }
        },
    ) { iconSize, narrow, voiceInput ->
        key(route, providerId) {
            ComposerSendControls(
                action, staged != null, supportsQueue, m.info.obj("features").optBoolean("agentActiveTurnBehaviors"),
                iconSize, { send(it) },
                stopTask = ::stopCurrentTask, stopping = stopping, guardStop = input.recentSend != null,
                showBusy = state.withdrawing || (attempt?.choice == ComposerAction.QUEUE && !delivery.failed),
                narrow = narrow,
                singleRow = viewport.singleRow,
                ready = ::readyToSend,
                unsupported = { m.error = ui("主机不支持消息排队，请等待当前任务结束") },
            ) {
                if (!viewport.singleRow || !narrow) ComposerMeter(meter, iconSize) { menu.open(ComposerPanel.Usage) }
                voiceInput()
            }
        }
    }
    when (val panel = menu.visible(online)) {
        ComposerPanel.Usage -> UsageDetails(a, menu::close) {
            // Cached token counts remain available offline, account quota requires a live connection.
            val client = m.daemon
            if (client != null && !m.loading) AgentQuota(client, a, m.providers) { m.info }
        }
        ComposerPanel.Model, ComposerPanel.Mode, ComposerPanel.Thinking ->
            ModelPanel(m, config, panel.tab, menu::switchModel, menu::close, state)
        ComposerPanel.Provider -> SwitchProviderSheet(m, route, state, a, menu::close) {
            menu.select(ComposerPanel.Model)
        }
        else -> Unit
    }
}

internal class ComposerInput(
    val focus: FocusRequester,
    expanded: MutableState<Boolean>,
    filesOpen: MutableState<Boolean>,
) {
    var expanded by expanded
    var filesOpen by filesOpen
    var justSent by mutableStateOf(false)
    var recentSend by mutableStateOf<Any?>(null)

    fun collapse(immediate: Boolean = false) {
        if (immediate) justSent = true
        filesOpen = false
        expanded = false
    }
}

@Composable
internal fun rememberComposerInput(key: String): ComposerInput {
    val expanded = rememberSaveable(key) { mutableStateOf(false) }
    val filesOpen = rememberSaveable(key) { mutableStateOf(false) }
    val input = remember(key) { ComposerInput(FocusRequester(), expanded, filesOpen) }
    // A second tap at Send must not cancel the turn that just started, even after queueing.
    val send = input.recentSend
    if (send != null) LaunchedEffect(input, send) {
        delay(400)
        if (input.recentSend === send) input.recentSend = null
    }
    return input
}

// Drafts and live chats share the editor and picker. Only a live chat owns a queue and agent commands.
@Composable
internal fun ComposerSurface(
    m: PaseoModel,
    backdrop: CouiBackdrop,
    modifier: Modifier,
    input: ComposerInput,
    editor: TextFieldValue,
    change: (TextFieldValue) -> Unit,
    files: MutableList<PendingFile>,
    providerId: String,
    modelLabel: String,
    online: Boolean,
    waiting: Boolean,
    current: () -> Boolean,
    openModel: (String) -> Unit,
    cwd: String,
    viewport: ChatViewport,
    modeConfig: ComposerModel? = null,
    jump: (() -> Unit)? = null,
    pendingCount: Int = 0,
    hasSendOptions: Boolean = false,
    agentId: String = "",
    editable: Boolean = true,
    uploading: Boolean = false,
    reserved: Dp = 0.dp,
    notices: @Composable (Modifier) -> Unit = {},
    onFilesChanged: (List<PendingFile>) -> Unit = {},
    actions: @Composable RowScope.(Dp, Boolean, @Composable () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val draft = editor.text
    val focus = input.focus
    var expanded by input::expanded
    var filesOpen by input::filesOpen
    val collapse = remember(input, expanded, filesOpen) { BackMotion() }
    collapse.HandleBack(expanded || filesOpen, finish = true) {
        if (filesOpen) filesOpen = false else expanded = false
    }
    val attachments = AttachmentController(files, { current() && !waiting }, onFilesChanged)
    var picking by rememberSaveable { mutableStateOf(false) }
    var restoreIme by rememberSaveable { mutableStateOf(false) }
    val imeVisible = WindowInsets.isImeVisible
    val singleRow = viewport.singleRow
    LaunchedEffect(picking, restoreIme) {
        if (!picking && restoreIme && current()) {
            restoreIme = false
            focus.requestFocus()
            keyboard?.show()
        }
    }
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 14.dp, end = 14.dp, bottom = if (singleRow) viewport.keyboardGap else 8.dp)
    ) {
        // Chat already consumes IME insets. Calculate the remaining room from
        // these constraints so a landscape keyboard never buries Send.
        val attachmentRow = (editable || uploading) && files.isNotEmpty()
        val client = m.daemon
        val showVoice = m.showVoiceInput && client != null && online && editable && !waiting &&
            LocalPageActive.current && (m.info.allowsDictation() || m.info.allowsVoice(agentId))
        val width = ComposerWidth(maxWidth, singleRow, attachmentRow, hasSendOptions, showVoice, pendingCount > 0)
        val iconSize = width.iconSize
        val narrow = width.narrow
        val token =
            if (online && editable && editor.selection.collapsed)
                composerToken(draft, editor.selection.start)?.takeIf {
                    if (it.command) agentId.isNotBlank() else cwd.isNotBlank()
                }
            else null
        val justSent = input.justSent
        val height = ComposerHeight(
            viewport, maxHeight, reserved, attachmentRow, filesOpen, expanded, collapse.progress,
            suggestions = token != null, cleared = justSent && draft.isEmpty(),
        )
        val short = height.short
        val suggestionHeight = height.suggestionHeight
        // Animate each changing section once. A single bottom-aligned clip over the
        // expanded editor can hide its first line and caret until the very last frame.
        // The new message takes up its full height immediately. Release the
        // submitted draft's space in that same frame, then animate edits again.
        if (justSent) SideEffect { input.justSent = false }
        val resize = if (!justSent && !singleRow && LocalMotion.current && collapse.progress == 0f)
            Modifier.animateContentSize(tween(PaseoMotion.Resize), alignment = Alignment.TopStart)
        else Modifier
        // Keep the jump action outside the editor and the send target stationary.
        val surface = if (singleRow) {
            // A waiting approval still needs a way back while the keyboard is open.
            val jumpInset = if (narrow && !width.compactJump) 0.dp else {
                val inset by animateDpAsState(
                    if (jump == null) 0.dp else 52.dp,
                    if (LocalMotion.current) tween(PaseoMotion.Move) else snap(),
                    label = "Jump button space",
                )
                JumpToLatestButton(
                    onClick = jump,
                    pendingCount = pendingCount,
                    modifier = Modifier.align(Alignment.BottomStart).offset {
                        IntOffset((inset - 52.dp).roundToPx(), 0)
                    },
                    tint = accent,
                )
                inset
            }
            Modifier.padding(start = jumpInset)
                .background(palette.surfaceVariant, RoundedCornerShape(22.dp))
                .padding(start = 4.dp, end = 1.dp)
        } else {
            Modifier.composerGlass(backdrop, if (short) 23.dp else 28.dp, m.glass)
                .padding(horizontal = if (width.compact) 7.dp else 9.dp, vertical = if (short) 4.dp else 7.dp)
        }
        fun addAttachment() {
            if (!waiting && files.size < FILE_LIMIT) {
                restoreIme = imeVisible
                keyboard?.hide()
                picking = true
            } else m.error = if (waiting) ui("正在处理上一条消息") else ui("最多可添加 {0} 个附件", FILE_LIMIT)
        }
        Column(Modifier.fillMaxWidth().then(surface)) {
            Column(if (singleRow) Modifier.heightIn(max = viewport.extraHeight - suggestionHeight)
                .verticalScroll(rememberScrollState()) else Modifier) { notices(resize) }
            if ((editable || uploading) && !singleRow && (!justSent || attachmentRow)) ComposerFiles(
                files,
                filesOpen,
                short,
                waiting,
                { filesOpen = !filesOpen },
                collapse.progress,
                replace = attachments::replace,
            ) {
                attachments.remove(it)
                if (files.isEmpty()) filesOpen = false
            }
            Box(resize) {
                if (client != null && token != null && suggestionHeight >= 33.dp)
                    ComposerSuggestions(client, agentId, cwd, token, suggestionHeight,
                        current = { client === m.daemon && !m.loading },
                    ) { choice ->
                        val (value, caret) = token.replace(editor.text, choice)
                        change(TextFieldValue(value, TextRange(caret)))
                    }
            }
            // Starting or finishing a turn must not resize a one-line editor.
            val fieldTop = if (short) 0.dp else 5.dp
            val textTop = if (singleRow) 0.dp else 5.dp
            val lineHeight = 23.sp
            val fieldModifier = resize
                .padding(top = fieldTop, bottom = if (short) 0.dp else 4.dp)
                .heightIn(min = if (agentId.isNotEmpty()) 44.dp else 0.dp)
            ComposerRows(singleRow, fieldModifier, editor = {
                if (singleRow) {
                    if (!narrow) Action(I.Add, ui("添加附件"), Modifier.size(iconSize), click = ::addAttachment)
                    if (attachmentRow) Box {
                        Action(I.InsertDriveFile, ui("{0} 个附件", files.size), Modifier.size(iconSize), accent) {
                            filesOpen = true
                            keyboard?.hide()
                        }
                        Text(files.size.toString(), Modifier.align(Alignment.TopEnd), color = accent,
                            fontSize = 11.sp, maxLines = 1)
                    }
                }
                BasicTextField(
                    editor,
                    { m.notices.input(); change(it) },
                    Modifier.weight(1f)
                        .focusRequester(focus)
                        .padding(start = if (singleRow) 3.dp else 9.dp, top = textTop, end = 4.dp)
                        .then(if (singleRow) Modifier.heightIn(max = iconSize)
                            else Modifier.heightIn(min = height.minInput, max = height.maxInput)),
                    readOnly = !editable,
                    textStyle = TextStyle(color = ink, fontSize = 16.sp, lineHeight = lineHeight),
                    cursorBrush = SolidColor(accent),
                    // Keep the multiline IME session and its composing range
                    // intact while showing only the line containing the caret.
                    maxLines = if (singleRow) 1 else if (expanded) 20 else 6,
                    decorationBox = { body ->
                        Box {
                            if (draft.isEmpty())
                                Text(
                                    when {
                                        agentId.isEmpty() -> ui("你想完成什么？")
                                        else -> ui("输入消息，@文件，/命令")
                                    },
                                    color = muted,
                                    fontSize = 16.sp,
                                    lineHeight = lineHeight,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            body()
                        }
                    },
                )
                if (!singleRow && (!short || expanded)) {
                    // Move only the glyph. The animated row clips any hit area beyond its edge.
                    val target = 44.dp
                    val firstLineCenter = textTop + with(LocalDensity.current) { lineHeight.toDp() } / 2
                    Box(
                        Modifier.size(target).tactile { expanded = !expanded }.semantics { role = Role.Button },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (expanded) I.CloseFullscreen else I.OpenInFull,
                            if (expanded) ui("收起输入框") else ui("展开输入框"),
                            Modifier.offset(
                                x = (target - iconSize) / 2,
                                y = (firstLineCenter - target / 2).coerceIn(-fieldTop, 0.dp),
                            ).size(22.dp),
                            tint = muted,
                        )
                    }
                }
            }, controls = {
                if (!singleRow) Action(I.Add, ui("添加附件"), Modifier.size(iconSize), click = ::addAttachment)
                if (!singleRow) ComposerSelectors(
                    providerId, modelLabel, modeConfig, iconSize, width.compact, waiting, openModel,
                    Modifier.weight(1f),
                )
                actions(iconSize, narrow) {
                    if (showVoice) {
                        key(input, client, agentId) {
                            DictationButton(m, client, iconSize, editor, current, change, agentId, width.voiceFits)
                        }
                    }
                }
            })
        }
    }
    if (picking) {
        AttachmentPicker(
            remaining = (FILE_LIMIT - files.size).coerceAtLeast(0),
            glass = m.glass,
            existing = files,
            dismiss = { picking = false },
        ) { selected, captures, edits ->
            attachments.add { before -> context.stageAttachments(before, selected, captures, edits) }
            filesOpen = true
        }
    }
}

// Measure the space left by attachments, usage, voice and send, including in split view.
@Composable
internal fun ComposerSelectors(
    providerId: String,
    modelLabel: String,
    config: ComposerModel?,
    iconSize: Dp,
    compact: Boolean,
    waiting: Boolean,
    open: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier) {
        val fontSize = if (compact) 14.sp else 15.sp
        val density = LocalDensity.current
        val em = with(density) { fontSize.toDp() }
        val showMode = config != null && config.modes.isNotEmpty() && maxWidth >= iconSize * 2
        val iconsOnly = showMode && maxWidth - iconSize < 31.dp + em * 2
        val mode = config?.modes?.find { it.id == config.mode }
        val modeLabel = mode?.str("label", mode.id) ?: config?.mode.orEmpty().ifBlank { ui("权限") }

        // Keep the provider's name intact before adding effort, then the full permission label.
        val measurer = rememberTextMeasurer()
        val style = LocalCouiTextStyle.current.copy(fontSize = fontSize)
        fun textWidth(label: String, weight: FontWeight = FontWeight.Medium) =
            measurer.measure(label, style.copy(fontWeight = weight), softWrap = false, maxLines = 1).size.width
        val selectorTrim = with(density) { 2 * 3.dp.roundToPx() + 5.dp.roundToPx() }
        val chevronSize = 16.dp
        val spare = with(density) {
            constraints.maxWidth - selectorTrim - 20.dp.roundToPx() - textWidth(modelLabel) -
                (if (showMode) iconSize.roundToPx() else 0)
        }
        val effortWidth = config?.effortLabel?.let {
            with(density) { 4.dp.roundToPx() } + textWidth(it, FontWeight.Normal)
        } ?: 0
        val effort = config?.effortLabel?.takeIf { !iconsOnly && spare >= effortWidth }
        // Both selectors show chevrons together, only when the full labels fit.
        val showFullSelectors = showMode && maxWidth >= 102.dp + em * 14 && with(density) {
            val modeWidth = selectorTrim + 18.dp.roundToPx() + textWidth(modeLabel)
            spare + iconSize.roundToPx() - effortWidth >=
                10.dp.roundToPx() + modeWidth + 2 * chevronSize.roundToPx()
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            @Composable
            fun Shortcut(tab: String, label: String, value: String, icon: @Composable () -> Unit) {
                val action = if (waiting) Modifier.semantics { disabled() } else Modifier.tactile { open(tab) }
                Box(
                    Modifier.size(iconSize).then(action).semantics {
                        contentDescription = label
                        stateDescription = value
                        role = Role.Button
                    },
                    contentAlignment = Alignment.Center,
                ) { icon() }
            }

            @Composable
            fun Selector(
                tab: String, label: String, bounds: Modifier, tint: Color,
                suffix: String? = null, icon: @Composable () -> Unit,
            ) {
                val action = if (waiting) Modifier.semantics { disabled() } else Modifier.tactile { open(tab) }
                Row(
                    bounds.then(action).semantics { role = Role.Button }
                        .heightIn(min = iconSize).padding(horizontal = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    icon()
                    Text(
                        label,
                        Modifier.weight(1f, fill = false).padding(start = 5.dp),
                        color = tint, fontWeight = FontWeight.Medium, fontSize = fontSize,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (suffix != null) {
                        Text(
                            suffix, Modifier.padding(start = 4.dp), color = muted,
                            fontSize = fontSize, fontWeight = FontWeight.Normal, maxLines = 1,
                        )
                    }
                    if (showFullSelectors) Icon(I.ExpandMore, null, Modifier.size(chevronSize), tint = muted)
                }
            }
            if (iconsOnly) {
                Shortcut("model", ui("模型"), modelLabel) {
                    ProviderIcon(providerId, size = 20.dp, tint = muted)
                }
            } else {
                Selector("model", modelLabel, Modifier.weight(1f, fill = false), ink, effort) {
                    ProviderIcon(providerId, size = 20.dp, tint = muted)
                }
            }
            if (showMode) {
                val elevated = mode?.optBoolean("isUnattended") == true || config.mode == "full-access"
                val tint = if (!elevated) null else if (LocalDark.current) Color(0xffffb54a) else Color(0xffa55b08)
                val icon = mode?.let(config::modeIcon)?.takeUnless { it == I.SmartToy }
                    ?: if (elevated) I.ShieldAlert else I.Shield
                if (showFullSelectors) {
                    Spacer(Modifier.width(10.dp))
                    Selector("mode", modeLabel, Modifier, tint ?: ink) {
                        Icon(icon, ui("权限"), Modifier.size(18.dp), tint = tint ?: muted)
                    }
                } else {
                    Shortcut("mode", ui("权限"), modeLabel) {
                        Icon(icon, null, Modifier.size(20.dp), tint = tint ?: muted)
                    }
                }
            }
        }
    }
}

// Measure controls first so the editor receives exactly the remaining width.
// Both children stay at the same composition site across IME size changes,
// retaining text focus, selection, the send menu and confirmation dialogs.
@Composable
internal fun ComposerRows(
    singleRow: Boolean,
    fieldModifier: Modifier = Modifier,
    editor: @Composable RowScope.() -> Unit,
    controls: @Composable RowScope.() -> Unit,
) {
    Layout(modifier = Modifier.fillMaxWidth(), content = {
        Row(Modifier.fillMaxWidth().then(fieldModifier),
            verticalAlignment = if (singleRow) Alignment.CenterVertically else Alignment.Top,
            content = editor)
        Row(if (singleRow) Modifier else Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically, content = controls)
    }) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val tools = children[1].measure(loose)
        val field = children[0].measure(
            if (singleRow) loose.copy(maxWidth = loose.maxWidth - tools.width)
            else loose.copy(maxHeight = loose.maxHeight - tools.height)
        )
        val height = if (singleRow) maxOf(field.height, tools.height) else field.height + tools.height
        layout(constraints.maxWidth, height) {
            if (singleRow) {
                field.placeRelative(0, (height - field.height) / 2)
                tools.placeRelative(constraints.maxWidth - tools.width, (height - tools.height) / 2)
            } else {
                field.placeRelative(0, 0)
                tools.placeRelative(0, field.height)
            }
        }
    }
}

@Composable
internal fun ComposerSendControls(
    action: ComposerAction,
    switchProvider: Boolean,
    supportsQueue: Boolean,
    supportsSteer: Boolean,
    size: Dp,
    send: (ComposerAction) -> Unit,
    stopTask: () -> Unit,
    stopping: Boolean,
    guardStop: Boolean,
    narrow: Boolean,
    singleRow: Boolean,
    ready: () -> Boolean,
    unsupported: () -> Unit,
    showBusy: Boolean = true,
    beforeSend: @Composable () -> Unit,
) {
    val canChoose = !stopping && !switchProvider && action.behavior != null
    val anchor = rememberCouiMenuAnchor(horizontalMargin = 12.dp)
    var expanded by remember(action, canChoose) { mutableStateOf(false) }
    var confirmedSteer by remember { mutableStateOf(false) }
    var confirmSteer by remember(action, canChoose) { mutableStateOf(false) }
    var confirmInterrupt by remember(action, canChoose) { mutableStateOf(false) }
    val choose: () -> Unit = { if (ready()) anchor.open { expanded = true } }
    fun submit(choice: ComposerAction) {
        if (!ready()) return
        if (choice == ComposerAction.STEER && !confirmedSteer) {
            if (supportsSteer) confirmSteer = true else choose()
            return
        }
        when (choice.interaction(supportsQueue, switchProvider)) {
            SendInteraction.Send -> send(choice)
            SendInteraction.Choose -> choose()
            SendInteraction.ConfirmInterrupt -> confirmInterrupt = true
            SendInteraction.Unsupported -> unsupported()
            SendInteraction.None -> Unit
        }
    }
    Row(Modifier.couiMenuAnchor(anchor), verticalAlignment = Alignment.CenterVertically) {
        if (canChoose && !narrow) {
            val tint = if (action == ComposerAction.INTERRUPT) palette.error else accent
            Row(
                Modifier.height(size).widthIn(min = size, max = 88.dp)
                    .tactile(choose).semantics {
                        contentDescription = ui("选择方式并发送")
                        stateDescription = action.label
                        role = Role.Button
                    },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    when (action) {
                        ComposerAction.STEER -> ui("追加")
                        ComposerAction.INTERRUPT -> ui("中断")
                        else -> ui("排队")
                    },
                    Modifier.weight(1f, fill = false),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = tint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(I.ExpandMore, null, Modifier.size(14.dp), tint)
            }
        }
        beforeSend()
        if (action.behavior != null) {
            ComposerSendButton(ComposerAction.STOP, size, choose = null, singleRow = true,
                stopping = stopping, blocked = guardStop, send = stopTask)
        }
        val primaryStop = action == ComposerAction.STOP
        ComposerSendButton(action, size, choose.takeIf { canChoose }, singleRow,
            stopping = primaryStop && stopping, blocked = if (primaryStop) guardStop else stopping,
            showBusy = showBusy,
        ) {
            if (primaryStop) stopTask() else submit(action)
        }
        if (canChoose) {
            Menu(
                modifier = Modifier.width(256.dp),
                expanded = expanded,
                anchor = anchor,
                headerText = ui("选择方式并发送") + "\n" + ui("不支持追加时可能中断本轮"),
                items = listOf(
                    CouiMenuItem(
                        ComposerAction.QUEUE,
                        if (supportsQueue) ComposerAction.QUEUE.label else ui("主机不支持排队"),
                        I.PlaylistAdd,
                        selected = action == ComposerAction.QUEUE && supportsQueue,
                        enabled = supportsQueue,
                    ),
                    CouiMenuItem(
                        ComposerAction.STEER,
                        if (supportsSteer) ComposerAction.STEER.label else ui("主机不支持追加"),
                        I.ScheduleSend,
                        selected = action == ComposerAction.STEER && supportsSteer,
                        enabled = supportsSteer,
                    ),
                    CouiMenuItem(
                        ComposerAction.INTERRUPT, ComposerAction.INTERRUPT.label, I.Bolt,
                        selected = action == ComposerAction.INTERRUPT,
                        dividerBefore = true, iconTint = palette.error,
                    ),
                ),
                showSelectionCheckmark = true,
                onDismissRequest = { expanded = false },
                onItemClick = {
                    if (expanded) {
                        expanded = false
                        submit(it.value)
                    }
                },
            )
        }
    }
    if (confirmSteer) {
        Confirm(
            ui("追加到当前任务？"),
            ui("尝试补充当前任务。提供方不支持时，主机可能改为中断本轮。"),
            { confirmSteer = false },
            ui("尝试追加"),
        ) {
            confirmSteer = false
            confirmedSteer = true
            send(ComposerAction.STEER)
        }
    }
    if (confirmInterrupt) {
        Confirm(
            ui("中断并发送？"),
            ui("当前任务将停止，再开始处理这条消息。"),
            { confirmInterrupt = false },
            ComposerAction.INTERRUPT.label,
        ) { send(ComposerAction.INTERRUPT) }
    }
}

@Composable
internal fun ComposerSendButton(
    action: ComposerAction, size: Dp, choose: (() -> Unit)?, singleRow: Boolean,
    stopping: Boolean = false, blocked: Boolean = false, showBusy: Boolean = true, send: () -> Unit,
) {
    val enabled = !blocked && !stopping && action != ComposerAction.BUSY && action != ComposerAction.EMPTY
    val visual = if (action == ComposerAction.BUSY && !showBusy) ComposerAction.EMPTY else action
    val ms = if (LocalMotion.current) PaseoMotion.Fade else 0
    val bg by
        animateColorAsState(
            when (visual) {
                ComposerAction.EMPTY -> muted.copy(alpha = .14f)
                ComposerAction.STOP -> ink
                ComposerAction.INTERRUPT -> palette.error
                else -> accent
            },
            tween(ms),
            label = "action color",
        )
    val touch = when {
        !enabled -> Modifier
        choose == null -> Modifier.tactile(send)
        else -> Modifier.tactile(send, ui("选择方式并发送"), choose)
    }
    Box(
        Modifier.size(size)
            .then(touch)
            .semantics {
                contentDescription = if (stopping) ui("正在停止…") else action.label
                role = Role.Button
                if (!enabled) disabled()
                if (stopping || action == ComposerAction.BUSY) liveRegion = LiveRegionMode.Polite
            }
            .padding(if (singleRow) 5.dp else 0.dp)
            .background(bg, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            if (stopping) ComposerAction.BUSY else visual,
            transitionSpec = {
                (fadeIn(tween(ms)) + scaleIn(tween(ms), initialScale = .68f)) togetherWith
                    (fadeOut(tween(ms / 2)) + scaleOut(tween(ms / 2), targetScale = .64f))
            },
            label = "composer action",
        ) { state ->
            if (state == ComposerAction.BUSY)
                Spinner(
                    Modifier.size(19.dp),
                    color = if (stopping) palette.surface else palette.onPrimary,
                    strokeWidth = 2.dp,
                )
            else
                Icon(
                    when (state) {
                        ComposerAction.STOP -> I.Stop
                        ComposerAction.QUEUE -> I.PlaylistAdd
                        ComposerAction.STEER -> I.ScheduleSend
                        ComposerAction.INTERRUPT -> I.Bolt
                        else -> I.ArrowUpward
                    },
                    null,
                    Modifier.size(if (singleRow) 20.dp else 23.dp),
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

@Composable
private fun ComposerSuggestions(
    client: Daemon,
    agentId: String,
    cwd: String,
    token: ComposerToken,
    maxHeight: Dp,
    current: () -> Boolean,
    choose: (String) -> Unit,
) {
    val (command, query) = token.command to token.query
    val request = if (command) "" else query
    var rows by remember(client, agentId, cwd, command, request) { mutableStateOf(listOf<ComposerSuggestion>()) }
    LaunchedEffect(client, agentId, cwd, command, request) {
        delay(150)
        if (!current()) return@LaunchedEffect
        try {
            rows = client.composerSuggestions(agentId, cwd, command, request)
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
        if (items.isEmpty()) Hint(ui("当前提供方没有返回可选项"), Modifier.padding(20.dp))
        ModelChoices(items, current) {
            close()
            choose(it)
        }
    }
}
