package com.kevinzonda.paseo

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
import kotlinx.coroutines.*

internal val PaseoModel.composerReady get() = daemon != null && !loading

// Check the live session at the gesture, including confirmation and retry callbacks.
// Never enqueue a send to run when the connection comes back.
internal fun PaseoModel.composerClient(sendingMessage: Boolean = false): Daemon? {
    val client = daemon
    if (client != null && !loading) return client
    error = if (sendingMessage) ui("消息未发送，连接就绪后请手动发送") else ui("连接就绪后请重试")
    return null
}

@Composable
internal fun Composer(
    m: PaseoModel,
    a: Json,
    backdrop: CouiBackdrop,
    modifier: Modifier,
    viewport: ChatViewport,
    jump: (() -> Unit)?,
    pendingCount: Int = 0,
    scroll: (messageId: String, previousUser: String?) -> Unit,
) {
    val host = m.active?.uid
    val key = "draft/$host/${a.id}"
    val route = Conversation(host.orEmpty(), m.workspaceId, a.id)
    val state = remember(route) { m.queueDraft(route) }
    var editor by state::editor
    val draft = editor.text
    val input = rememberComposerInput(key)
    val focus = input.focus
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    fun current() = host == m.active?.uid && a.id == m.agentId && route.workspace == m.workspaceId
    fun persist(text: String) {
        if (m.hosts.none { it.uid == host }) return
        runCatching { m.storage.save(key, text) }.onFailure { m.error = ui("草稿未保存，请检查设备存储") }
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
    val files = state.files
    val online = m.composerReady
    val waiting = m.sending || m.uploading || state.withdrawing
    val staged = state.staged
    val providerId = staged?.str("provider") ?: a.str("provider")
    val provider = m.providers.find { it.str("provider") == providerId }
    val config = remember(a, provider, staged) { ComposerModel(a, provider, staged) }
    val meter = remember(a) { composerUsage(a.obj("lastUsage")) }
    val hasInput = hasComposerInput(draft, files)
    val supportsQueue = m.info.obj("features").opt("agentMessageQueue") == true
    val action = composerAction(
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
    fun stopCurrentTask() {
        if (current() && m.agent?.busy == true && !m.sending && !m.uploading &&
            !state.withdrawing && m.composerClient() != null)
            m.stopTask(route)
    }
    fun send(choice: ComposerAction) {
        if (!current() || m.sending || m.uploading || state.withdrawing || state.staged !== staged) return
        val c = m.composerClient(sendingMessage = true) ?: return
        if (choice.behavior == null && choice != ComposerAction.SEND) return
        if (!hasComposerInput(editor.text, files)) return
        if (staged != null && provider?.canSwitchTo() != true) {
            m.error = ui("目标提供方暂不可用，请重新检测或取消切换")
            return
        }
        Diagnostics.record(LogStep.Prepare, choice, files.size)
        val snapshot = editor.text
        val attached = files.toList()
        val outgoing = delivery.begin(choice, snapshot, attached, staged)
        val uploadImages =
            m.info.obj("features").optBoolean("uploadedImageAttachments") &&
                attached.any { it is PendingFile.Photo }
        m.act {
            if (attached.isNotEmpty()) m.uploading = true
            try {
                val (images, docs) =
                    outgoing.prepared ?: m.prepareComposerFiles(attached, context.contentResolver, uploadImages) {
                        name,
                        mime,
                        bytes ->
                        check(current() && !m.loading && m.daemon === c) { ui("会话已更改") }
                        c.upload(name, mime, bytes)
                    }.also { outgoing.prepared = it }
                if (!current() || state.staged !== staged) {
                    delivery.clear(outgoing)
                    return@act
                }
                check(!m.loading && m.daemon === c) { ui("消息未发送，连接就绪后请手动发送") }
                check(m.agent?.str("provider") == a.str("provider")) { ui("提供方已更改，请重新确认") }
                // A new turn may have started on another device during attachment upload.
                check(choice != ComposerAction.SEND || m.agent?.busy != true) {
                    ui("任务已开始，请重新选择发送方式")
                }
                val previousUser = m.entries.lastOrNull { it.type == "user_message" }?.id
                m.send(
                    snapshot,
                    images,
                    docs,
                    choice.behavior ?: "interrupt",
                    staged,
                    messageKey = outgoing.id,
                    failed = { delivery.fail(outgoing) },
                ) accepted@{ receipt ->
                    if (delivery.attempt !== outgoing) return@accepted
                    state.preferQueue = false
                    if (state.staged === staged) state.staged = null
                    if (editor.text == snapshot) {
                        editor = TextFieldValue()
                        if (
                            current() || runCatching { m.storage.load(key) }.getOrNull() == snapshot
                        )
                            persist("")
                    }
                    files.removeAll(attached)
                    delivery.clear(outgoing)
                    if (current()) {
                        input.filesOpen = false
                        input.expanded = false
                        if (!receipt.queued && choice != ComposerAction.QUEUE) {
                            input.justSent = true
                            scroll(outgoing.id, previousUser)
                        }
                    }
                }
            } catch (e: Exception) {
                Diagnostics.record(LogStep.PrepareFailed, failure = e)
                delivery.fail(outgoing)
                throw e
            } finally {
                if (current()) m.uploading = false
            }
        }
    }
    val close = { menu = "" }
    ComposerSurface(
        m, backdrop, modifier, input, editor, { editor = it }, files,
        config.providerId, config.label, online, waiting,
        current = { current() && !m.sending && !m.uploading },
        modeConfig = config,
        openModel = { tab -> if (m.composerClient() != null) menu = tab },
        stopTask = if (a.busy) ::stopCurrentTask else null,
        stopping = m.isStopping(route),
        agentId = a.id, cwd = a.cwd, uploading = m.uploading,
        viewport = viewport, jump = jump, pendingCount = pendingCount,
        reserved = (if (delivery.failed) 38.dp else 0.dp) +
            (if (state.recovered != null || staged != null) 42.dp else 0.dp),
        notices = { resize ->
            Box(Modifier.fillMaxWidth().then(resize), contentAlignment = Alignment.TopEnd) {
                DeliveryFailure(m, delivery, !waiting && matches, ::send)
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
                iconSize, ::send,
                narrow = narrow,
                singleRow = viewport.singleRow,
                ready = { m.composerClient(sendingMessage = true) != null },
                unsupported = { m.error = ui("主机不支持消息排队，请等待当前任务结束") },
            ) {
                if (!narrow) ComposerMeter(meter, iconSize) { menu = "usage" }
                voiceInput()
            }
        }
    }
    if (!online && menu != "usage") {
        if (menu.isNotEmpty()) LaunchedEffect(menu) { close() }
        return
    }
    when (menu) {
        "usage" -> UsageDetails(m, a, close)
        "model",
        "mode",
        "thinking" -> ModelPanel(m, config, menu, { menu = it }, close, state)
        "provider" -> SwitchProviderSheet(m, route, state, a, close) { menu = "model" }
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
}

@Composable
internal fun rememberComposerInput(key: String): ComposerInput {
    val expanded = rememberSaveable(key) { mutableStateOf(false) }
    val filesOpen = rememberSaveable(key) { mutableStateOf(false) }
    return remember(key) { ComposerInput(FocusRequester(), expanded, filesOpen) }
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
    stopTask: (() -> Unit)? = null,
    stopping: Boolean = false,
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
        val short = singleRow || maxHeight < 300.dp
        val compact = maxWidth < 340.dp
        val iconSize = if (compact && !singleRow) 38.dp else 44.dp
        val attachmentRow = (editable || uploading) && files.isNotEmpty()
        // In landscape, reserve room for the caret before adding optional controls.
        // Budget the full menu width and jump inset even while the latter animates.
        val required = 96.dp + 12.dp + iconSize +
            (if (attachmentRow) iconSize else 0.dp) + (if (stopTask != null) iconSize else 0.dp)
        val narrow = singleRow && (maxWidth < 420.dp || maxWidth < required + 52.dp + 88.dp + iconSize * 3)
        val compactJump = maxWidth >= 420.dp || (pendingCount > 0 && maxWidth >= 280.dp)
        val voiceFits = !narrow || maxWidth >= required + iconSize + (if (compactJump) 52.dp else 0.dp)
        val attachmentHeight =
            when {
                !attachmentRow -> 0.dp
                filesOpen && !short -> 105.dp - 63.dp * collapse.progress
                else -> 42.dp
            }
        val room =
            (maxHeight - reserved - attachmentHeight -
                if (short) 68.dp else 182.dp).coerceAtLeast(32.dp)
        val token =
            if (online && editable && editor.selection.collapsed)
                composerToken(draft, editor.selection.start)?.takeIf {
                    if (it.command) agentId.isNotBlank() else cwd.isNotBlank()
                }
            else null
        val suggestionHeight = when {
            token == null -> 0.dp
            singleRow -> (viewport.extraHeight - reserved).coerceIn(0.dp, 42.dp)
            else -> (room - 40.dp).coerceIn(0.dp, if (short) 42.dp else 126.dp)
        }
        val available = (room - suggestionHeight).coerceAtLeast(30.dp)
        val compactInput = available.coerceAtMost(if (short) 58.dp else 138.dp)
        val fullInput = available.coerceAtMost(420.dp)
        // A multi-line draft can exceed the compact editor. Move its upper
        // constraint with the gesture too, or it snaps down only on commit.
        val justSent = input.justSent
        val maxInput = when {
            // The text field can still report the previous paragraph's height
            // during its first measure after clearing the value.
            justSent && draft.isEmpty() && !expanded -> 30.dp
            !expanded -> compactInput
            filesOpen -> fullInput
            else -> fullInput - (fullInput - compactInput) * collapse.progress
        }
        val minInput = when {
            !expanded -> 30.dp
            filesOpen -> maxInput
            else -> fullInput - (fullInput - 30.dp) * collapse.progress
        }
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
            val jumpInset = if (narrow && !compactJump) 0.dp else {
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
            Modifier.glass(backdrop, if (short) 23.dp else 28.dp, m.glass)
                .padding(horizontal = if (compact) 7.dp else 9.dp, vertical = if (short) 4.dp else 7.dp)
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
                replace = { old, result ->
                    val index = files.indexOf(old)
                    check(current() && !waiting && index >= 0) { ui("会话已更改，请重新选择") }
                    result.checkFits(files, old)
                    val before = files.toList()
                    files[index] = result
                    onFilesChanged(before)
                },
            ) {
                val before = files.toList()
                if (files.remove(it)) onFilesChanged(before)
                if (files.isEmpty()) filesOpen = false
            }
            Box(resize) {
                if (token != null && suggestionHeight >= 33.dp)
                    ComposerSuggestions(m, agentId, cwd, token, suggestionHeight) { choice ->
                        val (value, caret) = token.replace(editor.text, choice)
                        change(TextFieldValue(value, TextRange(caret)))
                    }
            }
            // Starting or finishing a turn must not resize a one-line editor.
            val stopSize = 44.dp
            val fieldModifier = resize
                .padding(top = if (short) 0.dp else 5.dp, bottom = if (short) 0.dp else 4.dp)
                .heightIn(min = if (agentId.isNotEmpty()) stopSize else 0.dp)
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
                        .padding(start = if (singleRow) 3.dp else 9.dp, top = if (singleRow) 0.dp else 5.dp, end = 4.dp)
                        .then(if (singleRow) Modifier.heightIn(max = iconSize)
                            else Modifier.heightIn(min = minInput, max = maxInput)),
                    readOnly = !editable,
                    textStyle = TextStyle(color = ink, fontSize = 16.sp, lineHeight = 23.sp),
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
                                    lineHeight = 23.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            body()
                        }
                    },
                )
                // Keep Stop on the editor side of the dock even with a draft.
                // The send target never turns into a cancel action after a receipt.
                if (stopTask != null) {
                    // Keep line breaks stable while a submission temporarily hides Stop.
                    if (waiting && !stopping) Spacer(Modifier.size(stopSize))
                    else ComposerSendButton(ComposerAction.STOP, stopSize,
                        choose = null, singleRow = true, stopping = stopping, send = stopTask)
                }
                if (!singleRow && (!short || expanded)) {
                    if (stopTask != null) Spacer(Modifier.width(12.dp))
                    Action(
                        if (expanded) I.CloseFullscreen else I.OpenInFull,
                        if (expanded) ui("收起输入框") else ui("展开输入框"),
                        Modifier.size(44.dp),
                        muted,
                    ) {
                        expanded = !expanded
                    }
                }
            }, controls = {
                if (!singleRow) Action(I.Add, ui("添加附件"), Modifier.size(iconSize), click = ::addAttachment)
                if (!singleRow) ComposerSelectors(
                    providerId, modelLabel, modeConfig, iconSize, compact, waiting, openModel,
                    Modifier.weight(1f),
                )
                actions(iconSize, narrow) {
                    val client = m.daemon
                    if (m.showVoiceInput && client != null && online && editable && !waiting &&
                        LocalPageActive.current && (m.info.allowsDictation() || m.info.allowsVoice(agentId))) {
                        key(input, client, agentId) {
                            DictationButton(m, client, iconSize, editor, current, change, agentId, voiceFits)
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
            val before = files.toList()
            val batch = context.stageAttachments(before, selected, captures, edits)
            check(current() && files.toList() == before) {
                ui("会话已更改，请重新选择")
            }
            files.addAll(batch)
            onFilesChanged(before)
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
        // Reserve the two icons, chevrons and spacing, then scale the label budget with the font.
        val fontSize = if (compact) 14.sp else 15.sp
        val split = config != null && config.modes.isNotEmpty() &&
            maxWidth >= 104.dp + with(LocalDensity.current) { fontSize.toDp() } * 14
        val modeWidth = maxWidth * .48f
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            @Composable
            fun Selector(tab: String, label: String, bounds: Modifier, tint: Color, icon: @Composable () -> Unit) {
                val action = if (waiting) Modifier.semantics { disabled() } else Modifier.tactile { open(tab) }
                Row(
                    bounds.then(action).heightIn(min = iconSize).padding(horizontal = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    icon()
                    Text(
                        label,
                        Modifier.weight(1f, fill = false).padding(start = 5.dp),
                        color = tint, fontWeight = FontWeight.Medium, fontSize = fontSize,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Icon(I.ExpandMore, null, Modifier.size(16.dp), tint = muted)
                }
            }
            Selector("model", modelLabel, Modifier.weight(1f, fill = !split), ink) {
                ProviderIcon(providerId, size = 20.dp, tint = muted)
            }
            if (split) {
                val mode = config.modes.find { it.id == config.mode }
                val icon = mode?.let(config::modeIcon)?.takeUnless { it == I.SmartToy } ?: I.Shield
                val elevated = mode?.optBoolean("isUnattended") == true || mode?.id == "full-access"
                val tint = if (!elevated) null else if (LocalDark.current) Color(0xffffb54a) else Color(0xffa55b08)
                Spacer(Modifier.width(10.dp))
                Selector("mode", mode?.str("label", mode.id) ?: ui("权限"),
                    Modifier.widthIn(max = modeWidth), tint ?: ink) {
                    Icon(icon, ui("权限"), Modifier.size(18.dp), tint = tint ?: muted)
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
private fun ComposerSendControls(
    action: ComposerAction,
    switchProvider: Boolean,
    supportsQueue: Boolean,
    supportsSteer: Boolean,
    size: Dp,
    send: (ComposerAction) -> Unit,
    narrow: Boolean,
    singleRow: Boolean,
    ready: () -> Boolean,
    unsupported: () -> Unit,
    beforeSend: @Composable () -> Unit,
) {
    val canChoose = !switchProvider && action.behavior != null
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
        ComposerSendButton(action, size, choose.takeIf { canChoose }, singleRow) { submit(action) }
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
    stopping: Boolean = false, send: () -> Unit,
) {
    val enabled = !stopping && action != ComposerAction.BUSY && action != ComposerAction.EMPTY
    val ms = if (LocalMotion.current) PaseoMotion.Fade else 0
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
            if (stopping) ComposerAction.BUSY else action,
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

private data class Suggestion(
    val value: String,
    val title: String,
    val detail: String = "",
    val folder: Boolean = false,
)

@Composable
private fun ComposerSuggestions(
    m: PaseoModel,
    agentId: String,
    cwd: String,
    token: ComposerToken,
    maxHeight: Dp,
    choose: (String) -> Unit,
) {
    val c = m.daemon ?: return
    val (command, query) = token.command to token.query
    val request = if (command) "" else query
    var rows by remember(c, agentId, cwd, command, request) { mutableStateOf(listOf<Suggestion>()) }
    LaunchedEffect(c, agentId, cwd, command, request) {
        delay(150)
        if (m.daemon !== c || m.loading) return@LaunchedEffect
        try {
            rows =
                if (command)
                    c.rpc("list_commands_request", json("agentId" to agentId)).rows("commands").map {
                        val name = "/" + it.str("name").trimStart('/')
                        Suggestion(name, name, it.str("description"))
                    }
                else {
                    val result =
                        c.rpc(
                            "directory_suggestions_request",
                            json(
                                "cwd" to cwd,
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
        if (items.isEmpty()) Hint(ui("当前提供方没有返回可选项"), Modifier.padding(20.dp))
        ModelChoices(items, current) {
            close()
            choose(it)
        }
    }
}
