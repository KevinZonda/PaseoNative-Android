package com.kevinzonda.paseo

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.*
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
import com.itos.coui.motion.couiPressMotion
import com.itos.coui.motion.rememberCouiPressMotion
import kotlinx.coroutines.*

@Composable
internal fun Composer(
    m: PaseoModel,
    queue: LiveQueue,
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
    var expanded by rememberSaveable(key) { mutableStateOf(false) }
    var filesOpen by rememberSaveable(key) { mutableStateOf(false) }
    var restored by rememberSaveable(key) { mutableStateOf(false) }
    val files = state.files
    val online = m.daemon != null && !m.loading
    val waiting = m.sending || m.uploading || state.withdrawing
    val staged = state.staged
    val providerId = staged?.str("provider") ?: a.str("provider")
    val provider = m.providers.find { it.str("provider") == providerId }
    val config = remember(a, provider, staged) { ComposerModel(a, provider, staged) }
    val meter = remember(a) { composerUsage(a.obj("lastUsage")) }
    val hasInput = draft.isNotBlank() || files.isNotEmpty()
    val supportsQueue = m.info.obj("features").opt("agentMessageQueue") == true
    val action = composerAction(
        waiting, a.busy, hasInput, m.sendBehavior,
        switchProvider = staged != null, restored = restored || state.restored,
    )
    LaunchedEffect(key, hasInput) { if (!hasInput) restored = false }
    LaunchedEffect(staged, a.str("provider"), waiting) {
        if (!waiting && staged != null && providerId == a.str("provider") && state.staged === staged)
            state.staged = null
    }
    LaunchedEffect(state.restored) {
        if (state.restored && current()) {
            state.restored = false
            restored = true
            filesOpen = files.isNotEmpty()
            focus.requestFocus()
            keyboard?.show()
        }
    }
    val collapse = remember(key, expanded, filesOpen) { BackMotion() }
    collapse.HandleBack(expanded || filesOpen, finish = true) {
        if (filesOpen) filesOpen = false else expanded = false
    }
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
    val delivery = remember(route, m.daemon) { ComposerDelivery() }
    val attempt = delivery.attempt
    val matches = attempt != null && attempt.matches(draft, files, staged)
    LaunchedEffect(attempt, matches, delivery.failed) {
        if (delivery.failed && !matches) delivery.reset()
    }
    fun send(choice: ComposerAction) {
        if (!current() || m.loading || m.sending || m.uploading || state.withdrawing || state.staged !== staged) return
        val c = m.daemon ?: return
        if (choice == ComposerAction.STOP) {
            if (m.agent?.busy == true && editor.text.isBlank() && files.isEmpty())
                m.agentAction("cancel_agent_request")
            return
        }
        if (choice.behavior == null && choice != ComposerAction.SEND) return
        if (editor.text.isBlank() && files.isEmpty()) return
        if (staged != null && provider?.canSwitchTo() != true) {
            m.error = ui("目标提供方暂不可用，请重新检测或取消切换")
            return
        }
        Diagnostics.record(LogStep.Prepare, choice, files.size)
        val snapshot = editor.text
        val attached = files.toList()
        val outgoing = delivery.begin(choice, snapshot, attached, staged,
            if (choice == ComposerAction.STEER) m.entries.lastOrNull()?.turn.orEmpty() else "")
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
                        check(current() && m.daemon === c) { ui("会话已更改") }
                        c.upload(name, mime, bytes)
                    }.also { outgoing.prepared = it }
                if (!current() || m.loading || m.daemon !== c || state.staged !== staged) {
                    delivery.reset()
                    return@act
                }
                check(m.agent?.str("provider") == a.str("provider")) { ui("提供方已更改，请重新确认") }
                // A new turn may have started on another device during attachment upload.
                check(choice != ComposerAction.SEND || m.agent?.busy != true) {
                    ui("任务已开始，请重新选择发送方式")
                }
                m.send(
                    snapshot,
                    images,
                    docs,
                    choice.behavior ?: "interrupt",
                    staged,
                    messageKey = outgoing.id,
                    failed = { delivery.failed = true },
                ) { receipt ->
                    delivery.receipt = receipt
                    restored = false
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
                        if (!receipt.queued && choice != ComposerAction.QUEUE) scroll()
                    }
                }
            } catch (e: Exception) {
                Diagnostics.record(LogStep.PrepareFailed, failure = e)
                delivery.failed = true
                throw e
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
                filesOpen && !short -> 105.dp - 63.dp * collapse.progress
                else -> 42.dp
            }
        val banner = state.recovered != null || staged != null
        val room =
            (maxHeight - (if (delivery.visible) 38.dp else 0.dp) - attachmentHeight - (if (banner) 42.dp else 0.dp) -
                if (short) 68.dp else 182.dp).coerceAtLeast(32.dp)
        val token =
            if (online && editor.selection.collapsed) composerToken(draft, editor.selection.start)
            else null
        val suggestionHeight =
            if (token != null) (room - 40.dp).coerceIn(0.dp, if (short) 42.dp else 126.dp) else 0.dp
        val available = (room - suggestionHeight).coerceAtLeast(30.dp)
        val compactInput = available.coerceAtMost(if (short) 58.dp else 138.dp)
        val fullInput = available.coerceAtMost(420.dp)
        // A multi-line draft can exceed the compact editor. Move its upper
        // constraint with the gesture too, or it snaps down only on commit.
        val maxInput = when {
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
        val resize = if (LocalMotion.current && collapse.progress == 0f)
            Modifier.animateContentSize(tween(PaseoMotion.Resize), alignment = Alignment.TopStart)
        else Modifier
        Column(
            Modifier.fillMaxWidth()
                .glass(backdrop, if (short) 23.dp else 28.dp, m.glass)
                .padding(
                    horizontal = if (compact) 7.dp else 9.dp,
                    vertical = if (short) 4.dp else 7.dp,
                )
        ) {
            Box(Modifier.fillMaxWidth().then(resize), contentAlignment = Alignment.TopEnd) {
                DeliveryBubble(m, queue, delivery, !waiting && matches && online, ::send)
            }
            Box(resize) {
                if (banner)
                    QueueDraftBanner(state, config.providerLabel, a.busy, waiting) { m.error = it }
            }
            ComposerFiles(
                files,
                m.uploading,
                filesOpen,
                short,
                waiting,
                { filesOpen = !filesOpen },
                collapse.progress,
            ) {
                files.remove(it)
                if (files.isEmpty()) filesOpen = false
            }
            Box(resize) {
                if (token != null && suggestionHeight >= 33.dp)
                    ComposerSuggestions(m, a, token, suggestionHeight) { choice ->
                        val (value, caret) = token.replace(editor.text, choice)
                        editor = TextFieldValue(value, TextRange(caret))
                    }
            }
            Row(
                Modifier.fillMaxWidth().then(resize)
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
                                    if (m.daemon == null) ui("写离线草稿…") else ui("输入消息，@文件，/命令"),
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
                        if (expanded) ui("收起输入框") else ui("展开输入框"),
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
                        if (m.daemon == null) ui("草稿仅存本机，联网后需手动发送") else ui("正在同步会话…"),
                        Modifier.padding(start = 7.dp),
                    )
                }
            } else
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Action(I.Add, ui("添加附件"), Modifier.size(iconSize)) {
                        if (!waiting && files.size < FILE_LIMIT) {
                            restoreIme = imeVisible
                            keyboard?.hide()
                            picking = true
                        } else m.error = if (waiting) ui("正在处理上一条消息") else ui("最多可添加 {0} 个附件", FILE_LIMIT)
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
                    key(route, providerId) {
                        ComposerSendControls(
                            action, staged != null, supportsQueue, m.info.obj("features").optBoolean("agentActiveTurnBehaviors"),
                            iconSize, ::send,
                            unsupported = { m.error = ui("主机不支持消息排队，请等待当前任务结束") },
                        ) {
                            ComposerMeter(meter, iconSize) { menu = "usage" }
                        }
                    }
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
                ui("会话已更改，请重新选择")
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
private fun ComposerSendControls(
    action: ComposerAction,
    switchProvider: Boolean,
    supportsQueue: Boolean,
    supportsSteer: Boolean,
    size: Dp,
    send: (ComposerAction) -> Unit,
    unsupported: () -> Unit,
    meter: @Composable () -> Unit,
) {
    val canChoose = !switchProvider && action.behavior != null
    val anchor = rememberCouiMenuAnchor(horizontalMargin = 12.dp)
    var expanded by remember(action, canChoose) { mutableStateOf(false) }
    var confirmedSteer by remember { mutableStateOf(false) }
    var confirmSteer by remember(action, canChoose) { mutableStateOf(false) }
    var confirmInterrupt by remember(action, canChoose) { mutableStateOf(false) }
    val choose: () -> Unit = { anchor.open { expanded = true } }
    fun submit(choice: ComposerAction) {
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
        if (canChoose) {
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
        meter()
        ComposerSendButton(action, size, choose.takeIf { canChoose }) { submit(action) }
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
private fun ComposerSendButton(action: ComposerAction, size: Dp, choose: (() -> Unit)?, send: () -> Unit) {
    val enabled = action != ComposerAction.BUSY && action != ComposerAction.EMPTY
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
        else -> {
            val source = remember { MutableInteractionSource() }
            val held by source.collectIsPressedAsState()
            val motion = LocalMotion.current
            val press = rememberCouiPressMotion()
            Modifier.couiPressMotion(press, enabled = motion, cancelOnConsumedMove = true)
                .combinedClickable(
                    interactionSource = source, indication = null, onClick = send,
                    onLongClick = choose, onLongClickLabel = ui("选择方式并发送"),
                )
                .graphicsLayer {
                    scaleX = if (motion) press.scale.value else 1f
                    scaleY = scaleX
                    alpha = if (held) .84f else 1f
                }
        }
    }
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
                        ComposerAction.STEER -> I.ScheduleSend
                        ComposerAction.INTERRUPT -> I.Bolt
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
        if (items.isEmpty()) Hint(ui("当前提供方没有返回可选项"), Modifier.padding(20.dp))
        ModelChoices(items, current) {
            close()
            choose(it)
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
    val placement = DraftPlacement(workspace, data, m.info)
    val providerRoot = placement.cwd.ifBlank { placement.root }.takeIf { placement.hasProject || workspace != null }
    val registering = remember(m.daemon) { mutableStateOf(false) }
    val title = data.optString("title")
    val prompt = data.optString("prompt")
    val providerId = data.str("provider")
    val modelId = data.str("model")
    val modeId = data.str("mode")
    val thinkingId = data.str("thinking")
    var menu by remember { mutableStateOf("") }
    val busy = m.tabs.submitting
    val fork = data.optJSONObject("fork")
    DisposableEffect(tab.id) { onDispose { m.tabs.flush() } }
    val available =
        m.providers.filter { it.optBoolean("enabled", true) && it.str("status") != "unavailable" }
    val provider = available.find { it.str("provider") == providerId }
        ?: available.firstOrNull()?.takeUnless { data.has("profileHost") }
    val profileIssue = profileUnavailable(data, provider, m.active?.uid)
    val models = provider?.orderedModels().orEmpty()
    val choices = provider?.rows("modes").orEmpty()
    val selectedModel =
        if (modelId.isBlank()) models.find { it.optBoolean("isDefault") }
        else findComposerModel(models, modelId)
    val thinking = selectedModel?.rows("thinkingOptions").orEmpty()
    DisposableEffect(providerRoot, m.daemon) {
        val load = m.daemon?.let { m.loadProviders(providerRoot) }
        onDispose { load?.cancel() }
    }
    Screen(m, ui("新建会话"), buttons = { NavigationTabs(m) }) {
        if (busy) {
            BusyLine(Modifier.fillMaxWidth())
            Hint(ui("正在创建会话…"), Modifier.padding(18.dp))
            return@Screen
        }
        Form {
            WorkspacePlacementForm(m, tab, placement, registering, ::update)
            Section(ui("智能体"))
            Panel {
                DraftProfilePicker(m, tab, data, available, profileIssue)
                Line(I.AutoAwesome, provider?.str("label", provider.str("provider")) ?: ui("选择提供方")) {
                    menu = "provider"
                }
                Line(I.Memory, ui("模型"), selectedModel?.str("label", selectedModel.id) ?: ui("提供方默认")) {
                    menu = "model"
                }
                if (thinking.isNotEmpty())
                    Line(
                        I.Psychology,
                        ui("思考强度"),
                        thinking.find { it.id == thinkingId }?.str("label", thinkingId) ?: ui("模型默认"),
                    ) {
                        menu = "thinking"
                    }
                Line(
                    I.Shield,
                    ui("权限模式"),
                    choices.find { it.id == modeId }?.str("label", modeId) ?: ui("提供方默认"),
                ) {
                    menu = "mode"
                }
            }
            if (fork != null)
                Panel(Modifier.padding(top = 10.dp)) {
                    Line(
                        I.ForkRight,
                        ui("沿用对话历史"),
                        fork.str("title", m.agent?.title.orEmpty()),
                        end = { Action(I.Close, ui("移除历史")) { update("fork", null) } },
                    )
                }
            Section(ui("消息"))
            Field(title, ui("会话标题（可选）")) { update("title", it) }
            Field(prompt, ui("你想完成什么？"), Modifier.padding(vertical = 12.dp), multi = true) {
                update("prompt", it)
            }
            ComposerFiles(files, false, filesOpen, false, busy, { filesOpen = !filesOpen }) {
                files.remove(it)
            }
            if (files.size < FILE_LIMIT) Line(I.Add, ui("添加附件")) { picking = true }
            Cta(
                ui("创建并发送"),
                !busy &&
                    m.daemon != null &&
                    provider != null &&
                    profileIssue == null &&
                    prompt.isNotBlank() &&
                    placement.ready && !registering.value,
            ) {
                if (registering.value || m.tabs.submitting || m.tabs.draft?.id != tab.id) return@Cta
                val c = m.daemon ?: return@Cta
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
                        val config =
                            json(
                                "title" to title.ifBlank { null },
                                "provider" to provider!!.str("provider"),
                                "cwd" to w.cwd,
                                "model" to modelId.ifBlank { null },
                                "modeId" to
                                    modeId.takeIf { selected -> choices.any { it.id == selected } },
                                "thinkingOptionId" to
                                    thinkingId.takeIf { selected ->
                                        thinking.any { it.id == selected }
                                    },
                            )
                        config.addProfileToLaunch(data, c.host.uid)
                        val (images, docs) =
                            m.prepareComposerFiles(
                                files.toList(),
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
                                "config" to config,
                                "images" to images.takeIf { it.length() > 0 },
                                "attachments" to docs.takeIf { it.length() > 0 },
                            )
                        check(m.daemon === c) { ui("连接已更改") }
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
                        if (m.active?.uid == c.host.uid) m.tabs.submitting = false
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
                ui("草稿已切换，请重新选择")
            }
            files.addAll(batch)
            filesOpen = true
        }
    val close = { menu = "" }
    when (menu) {
        "provider" ->
            Sheet(ui("提供方"), close) {
                ChoiceGroup {
                    available.forEach { p ->
                        val id = p.str("provider")
                        ChoiceRow(p.str("label", id), id == provider?.str("provider"), p.str("status")) {
                            if (id != providerId)
                                m.tabs.editDraft(tab.id, data.withDraftProfile(null, "").put("provider", id))
                            close()
                        }
                    }
                }
                Line(I.Refresh, ui("重新检测"), end = {}) {
                    m.loadProviders(providerRoot)
                    close()
                }
            }
        "model" ->
            Options(ui("模型"), models, selectedModel?.id ?: modelId, close) {
                update("model", it)
                update("thinking", "")
            }
        "mode" -> Options(ui("权限模式"), choices, modeId, close) { update("mode", it) }
        "thinking" -> Options(ui("思考强度"), thinking, thinkingId, close) { update("thinking", it) }
    }
}
