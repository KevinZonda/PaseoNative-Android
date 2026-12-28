# Android 协议覆盖清单

基准为本地 Paseo 0.22.4（`b309021ba`）的 `packages/protocol/src/messages.ts` 和 `client-capabilities.ts`。
统计 SessionInboundMessage 的客户端消息类型，包含请求、响应、控制消息及旧版本兼容定义。二进制操作码、HTTP 请求和主机推送不在分母中。

在 289 个类型中，252 个能定位到 Android 代码（含 17 个拼接名称），其余 37 个逐项说明如下。这个数字只衡量静态引用。权限、版本、服务配置、设备能力和当前会话状态会影响实际可用性。

握手包含 34 项能力中的 33 项。主机密码保留声明按已保存连接判断。Android 不声明桌面浏览器宿主 `browser_host`。

## 未直接发送的消息

| 类型 | 分类 | 处理方式 |
| --- | --- | --- |
| `agent.skills.import_legacy_selection.request` | 迁移 | 仅导入旧版客户端的技能设置。Android 没有这份旧数据。 |
| `agent.timeline.append.request` | 插件专用 | 主机要求插件身份。Android 消费插件事件。 |
| `browser.automation.execute.response` | 桌面端 | 需要桌面浏览器宿主或其代理。Android 不注册 browser_host。 |
| `browser.host.register.request` | 桌面端 | 需要桌面浏览器宿主或其代理。Android 不注册 browser_host。 |
| `chat/create` | 已移除 | 原版 v0.3.0 移除的独立聊天室或循环任务，仅保留兼容定义。 |
| `chat/delete` | 已移除 | 原版 v0.3.0 移除的独立聊天室或循环任务，仅保留兼容定义。 |
| `chat/inspect` | 已移除 | 原版 v0.3.0 移除的独立聊天室或循环任务，仅保留兼容定义。 |
| `chat/list` | 已移除 | 原版 v0.3.0 移除的独立聊天室或循环任务，仅保留兼容定义。 |
| `chat/post` | 已移除 | 原版 v0.3.0 移除的独立聊天室或循环任务，仅保留兼容定义。 |
| `chat/read` | 已移除 | 原版 v0.3.0 移除的独立聊天室或循环任务，仅保留兼容定义。 |
| `chat/wait` | 已移除 | 原版 v0.3.0 移除的独立聊天室或循环任务，仅保留兼容定义。 |
| `create_agent_request` | 已替换 | 使用可按创建键查询进度的 agent.create.request。 |
| `create_paseo_worktree_request` | 其他路径 | 使用 workspace.create.request 创建带工作树的工作区。 |
| `diff.subscribe.request` | 其他路径 | 使用 checkout 差异查询和订阅。未实现通用二进制双端比较协议。 |
| `diff.unsubscribe.request` | 其他路径 | 使用 checkout 差异查询和订阅。未实现通用二进制双端比较协议。 |
| `file_download_token_request` | 其他路径 | 通过当前连接读取文件内容，不另签 HTTP 下载令牌。 |
| `fs.file.unsubscribe.request` | 其他路径 | 使用 subscription.release.request 释放文件订阅。 |
| `hub.execution.agent.create.request` | Hub 专用 | 只接受 Hub 专用连接。Android 通过 Hub API 触发已部署的手动工作流。 |
| `hub.execution.agent.validate.request` | Hub 专用 | 只接受 Hub 专用连接。Android 通过 Hub API 触发已部署的手动工作流。 |
| `hub.execution.control.request` | Hub 专用 | 只接受 Hub 专用连接。Android 通过 Hub API 触发已部署的手动工作流。 |
| `list_available_providers_request` | 其他路径 | 模型、模式及提供方来自提供方快照和控件查询。未分别调用旧列表。 |
| `list_provider_features_request` | 其他路径 | 模型、模式及提供方来自提供方快照和控件查询。未分别调用旧列表。 |
| `list_provider_models_request` | 其他路径 | 模型、模式及提供方来自提供方快照和控件查询。未分别调用旧列表。 |
| `list_provider_modes_request` | 其他路径 | 模型、模式及提供方来自提供方快照和控件查询。未分别调用旧列表。 |
| `loop/inspect` | 已移除 | 原版 v0.3.0 移除的独立聊天室或循环任务，仅保留兼容定义。 |
| `loop/list` | 已移除 | 原版 v0.3.0 移除的独立聊天室或循环任务，仅保留兼容定义。 |
| `loop/logs` | 已移除 | 原版 v0.3.0 移除的独立聊天室或循环任务，仅保留兼容定义。 |
| `loop/run` | 已移除 | 原版 v0.3.0 移除的独立聊天室或循环任务，仅保留兼容定义。 |
| `loop/stop` | 已移除 | 原版 v0.3.0 移除的独立聊天室或循环任务，仅保留兼容定义。 |
| `network.tunnel.create_ticket.request` | 桌面端 | 需要桌面浏览器宿主或其代理。Android 不注册 browser_host。 |
| `paseo_worktree_archive_request` | 其他路径 | 按工作区归档，未单独归档游离工作树。 |
| `paseo_worktree_list_request` | 其他路径 | 通过 checkout.worktrees.list.request 查询。 |
| `ping` | 其他路径 | 由 OkHttp 发送 WebSocket ping，另有客户端活动上报。 |
| `plugin.source.update.request` | 已替换 | 主机要求先检查再应用。使用 plugin.source.update.preview 和 apply。 |
| `project_icon_request` | 其他路径 | 使用 project.icon.get.request。 |
| `start_workspace_script_request` | 其他路径 | 使用 workspace.script.start.request。 |
| `wait_for_finish_request` | 其他路径 | 会话已订阅状态和完成通知，未提供阻塞等待调用。 |

## Android 调用位置

下表按消息名排序，链接指向 Kotlin 实现或分派位置。动态表示运行时拼接的类型。原版自 v0.1.88 起在主机端停用远程编辑器，相关两项只作为旧主机兼容入口。语音模式需要主机语音服务和麦克风权限，本地模型管理还要求主机有模型库。

| 类型 | 实现 |
| --- | --- |
| `abort_request` | [VoiceEvents.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/VoiceEvents.kt) |
| `access.account.avatar.get.request` | [DeviceAccessApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccessApi.kt) |
| `access.account.avatar.set.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccess.kt) |
| `access.account.revoke.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccess.kt) |
| `access.account.update.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccess.kt) |
| `access.account.upsert_external.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccess.kt) |
| `access.accounts.list.request` | [DeviceAccessApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccessApi.kt) |
| `access.credential.revoke.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccess.kt) |
| `access.invitation.create.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccess.kt) |
| `access.invitation.list.request` | [DeviceAccessApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccessApi.kt) |
| `access.invitation.revoke.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccess.kt) |
| `access.policy.set.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccess.kt) |
| `access.session.evict.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccess.kt) |
| `access.session.set_scope.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccess.kt) |
| `access.status.get.request` | [DeviceAccessApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccessApi.kt) |
| `agent.archive.sync.request` | [ArchiveSync.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ArchiveSync.kt)（动态） |
| `agent.background_work.list.request` | [AgentApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/AgentApi.kt) |
| `agent.background_work.stop.request` | [AgentApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/AgentApi.kt) |
| `agent.config.apply.request` | [ProviderLiveConfig.kt](../app/src/main/java/com/kevinzonda/paseo/feature/provider/ProviderLiveConfig.kt) |
| `agent.create.request` | [DraftController.kt](../app/src/main/java/com/kevinzonda/paseo/feature/composer/DraftController.kt) |
| `agent.detach.request` | [AgentApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/AgentApi.kt) |
| `agent.fork_context.request` | [AgentApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/AgentApi.kt) |
| `agent.metadata.update.request` | [EntityApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/EntityApi.kt) |
| `agent.provider.switch.request` | [QueueDraft.kt](../app/src/main/java/com/kevinzonda/paseo/feature/composer/QueueDraft.kt) |
| `agent.provider_subagents.archive.request` | [AgentApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/AgentApi.kt) |
| `agent.provider_subagents.list.request` | [AgentApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/AgentApi.kt) |
| `agent.provider_subagents.timeline.get.request` | [AgentApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/AgentApi.kt) |
| `agent.queue.promote.request` | [AgentApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/AgentApi.kt) |
| `agent.queue.sync.request` | [AgentApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/AgentApi.kt) |
| `agent.queue.withdraw.request` | [AgentApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/AgentApi.kt) |
| `agent.rewind.request` | [SessionActionsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/SessionActionsApi.kt) |
| `agent.skills.get_status.request` | [HostSkillsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostSkillsApi.kt) |
| `agent.skills.reconcile.request` | [HostSkillsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostSkillsApi.kt) |
| `agent.skills.save_selection.request` | [HostSkillsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostSkillsApi.kt) |
| `agent.skills.uninstall.request` | [HostSkillsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostSkillsApi.kt) |
| `agent.timeline.list_prompts.request` | [TimelineApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TimelineApi.kt) |
| `agent.timeline.search.request` | [TimelineApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TimelineApi.kt) |
| `agent.timeline.set_subscription.request` | [TimelineApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TimelineApi.kt) |
| `agent.unarchive.request` | [ToolsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ToolsApi.kt) |
| `agent_permission_response` | [ConversationController.kt](../app/src/main/java/com/kevinzonda/paseo/feature/chat/ConversationController.kt) |
| `archive_agent_request` | [AgentApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/AgentApi.kt)、[SessionActionsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/SessionActionsApi.kt) |
| `archive_workspace_request` | [WorkspaceApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/WorkspaceApi.kt)、[Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/Daemon.kt) |
| `audio_played` | [VoiceEvents.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/VoiceEvents.kt) |
| `authentication.cancel.request` | [Authentication.kt](../app/src/main/java/com/kevinzonda/paseo/feature/host/Authentication.kt) |
| `authentication.disconnect.request` | [Authentication.kt](../app/src/main/java/com/kevinzonda/paseo/feature/host/Authentication.kt) |
| `authentication.input.request` | [Authentication.kt](../app/src/main/java/com/kevinzonda/paseo/feature/host/Authentication.kt) |
| `authentication.list_sources.request` | [Authentication.kt](../app/src/main/java/com/kevinzonda/paseo/feature/host/Authentication.kt) |
| `authentication.observe_attempt.request` | [Authentication.kt](../app/src/main/java/com/kevinzonda/paseo/feature/host/Authentication.kt) |
| `authentication.revoke.request` | [Authentication.kt](../app/src/main/java/com/kevinzonda/paseo/feature/host/Authentication.kt) |
| `authentication.start.request` | [Authentication.kt](../app/src/main/java/com/kevinzonda/paseo/feature/host/Authentication.kt) |
| `branch_suggestions_request` | [GitApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitApi.kt) |
| `cancel_agent_request` | [SessionActionsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/SessionActionsApi.kt) |
| `capture_terminal_request` | [TerminalApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TerminalApi.kt) |
| `checkout.commits.file_diff.request` | [GitApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitApi.kt) |
| `checkout.commits.list.request` | [GitApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitApi.kt) |
| `checkout.diff.get.request` | [GitApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitApi.kt) |
| `checkout.discard_changes.request` | [GitApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitApi.kt) |
| `checkout.forge.get_check_details.request` | [GitPrProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitPrProtocol.kt) |
| `checkout.forge.set_auto_merge.request` | [GitPrProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitPrProtocol.kt) |
| `checkout.github.get_check_details.request` | [GitPrProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitPrProtocol.kt) |
| `checkout.github.set_auto_merge.request` | [GitPrProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitPrProtocol.kt) |
| `checkout.refresh.request` | [GitApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitApi.kt) |
| `checkout.rename_branch.request` | [GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitOperations.kt) |
| `checkout.worktrees.list.request` | [WorkspaceRefsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/WorkspaceRefsApi.kt) |
| `checkout_commit_request` | [GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitOperations.kt) |
| `checkout_merge_from_base_request` | [GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitOperations.kt) |
| `checkout_merge_request` | [GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitOperations.kt) |
| `checkout_pr_create_request` | [GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitOperations.kt) |
| `checkout_pr_merge_request` | [GitPrProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitPrProtocol.kt) |
| `checkout_pr_status_request` | [GitApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitApi.kt) |
| `checkout_pull_request` | [GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitOperations.kt)（动态） |
| `checkout_push_request` | [GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitOperations.kt)（动态） |
| `checkout_status_request` | [GitApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitApi.kt) |
| `checkout_switch_branch_request` | [GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitOperations.kt) |
| `clear_agent_attention` | [PaseoModel.kt](../app/src/main/java/com/kevinzonda/paseo/PaseoModel.kt) |
| `client_heartbeat` | [NotificationController.kt](../app/src/main/java/com/kevinzonda/paseo/feature/notifications/NotificationController.kt) |
| `close_items_request` | [SessionArchiveApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/SessionArchiveApi.kt) |
| `create_terminal_request` | [TerminalApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TerminalApi.kt) |
| `creation.subscribe.request` | [CreationRecoveryApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/CreationRecoveryApi.kt)、[Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/Daemon.kt) |
| `daemon.auth.password.set.request` | [HostDaemonApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostDaemonApi.kt) |
| `daemon.clients.list.request` | [DeviceAccessApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccessApi.kt) |
| `daemon.config.reload.request` | [HostDaemonApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostDaemonApi.kt) |
| `daemon.get_pairing_offer.request` | [DeviceAccessApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccessApi.kt) |
| `daemon.get_status.request` | [HostDaemonApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostDaemonApi.kt) |
| `daemon.tailscale.set.request` | [HostDaemonApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostDaemonApi.kt) |
| `daemon.update.request` | [HostDaemonApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostDaemonApi.kt)、[Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/Daemon.kt) |
| `delete_agent_request` | [ChatLifecycleApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ChatLifecycleApi.kt) |
| `diagnostics.request` | [HostDaemonApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostDaemonApi.kt) |
| `dictation_stream_cancel` | [DictationEvents.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DictationEvents.kt) |
| `dictation_stream_chunk` | [DictationEvents.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DictationEvents.kt) |
| `dictation_stream_finish` | [DictationEvents.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DictationEvents.kt) |
| `dictation_stream_start` | [DictationEvents.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DictationEvents.kt) |
| `directory_suggestions_request` | [FileApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/FileApi.kt)、[HostDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/feature/workspace/HostDirectory.kt) |
| `fetch_agent_history_request` | [SessionArchiveApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/SessionArchiveApi.kt) |
| `fetch_agent_request` | [AgentApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/AgentApi.kt)、[EntityApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/EntityApi.kt)、[HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/HostChannels.kt) |
| `fetch_agent_timeline_request` | [TimelineApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TimelineApi.kt)、[HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/HostChannels.kt) |
| `fetch_agents_request` | [ToolsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ToolsApi.kt)、[DirectorySync.kt](../app/src/main/java/com/kevinzonda/paseo/feature/host/DirectorySync.kt)、[HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/HostChannels.kt) |
| `fetch_recent_provider_sessions_request` | [SessionImportApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/SessionImportApi.kt) |
| `fetch_workspace_request` | [EntityApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/EntityApi.kt) |
| `fetch_workspaces_request` | [DirectorySync.kt](../app/src/main/java/com/kevinzonda/paseo/feature/host/DirectorySync.kt) |
| `file.upload.request` | [Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/Daemon.kt) |
| `file_explorer_request` | [FileApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/FileApi.kt)、[FilePreviewApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/FilePreviewApi.kt)、[HostDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/feature/workspace/HostDirectory.kt)、[RichResourcesTransfers.kt](../app/src/main/java/com/kevinzonda/paseo/feature/media/RichResourcesTransfers.kt) |
| `forge.search.request` | [WorkspaceRefsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/WorkspaceRefsApi.kt) |
| `fs.entry.create.request` | [FileApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/FileApi.kt) |
| `fs.entry.delete.request` | [FileApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/FileApi.kt)（动态） |
| `fs.entry.duplicate.request` | [FileApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/FileApi.kt)（动态） |
| `fs.entry.rename.request` | [FileApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/FileApi.kt)（动态） |
| `fs.file.subscribe.request` | [FilePreviewApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/FilePreviewApi.kt)、[GitApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitApi.kt) |
| `fs.file.write.request` | [FileApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/FileApi.kt)、[Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/Daemon.kt) |
| `get_daemon_config_request` | [HostApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostApi.kt) |
| `get_providers_snapshot_request` | [ProviderApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProviderApi.kt)、[Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/Daemon.kt) |
| `github_search_request` | [WorkspaceRefsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/WorkspaceRefsApi.kt) |
| `heartbeat.live.sync.request` | [AgentApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/AgentApi.kt) |
| `hosts.add.request` | [HubProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HubProtocol.kt) |
| `hosts.link.ack.request` | [HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/HostChannels.kt) |
| `hosts.link.open.request` | [HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/HostChannels.kt) |
| `hosts.list.request` | [HubProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HubProtocol.kt) |
| `hosts.remove.request` | [HubProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HubProtocol.kt) |
| `hosts.route.close.request` | [HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/HostChannels.kt) |
| `hosts.route.frame.request` | [HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/HostChannels.kt) |
| `hosts.route.open.request` | [HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/HostChannels.kt) |
| `hosts.update.request` | [HubProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HubProtocol.kt) |
| `hub.management.daemon.connect.request` | [HubProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HubProtocol.kt) |
| `hub.management.daemon.disconnect.request` | [HubProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HubProtocol.kt) |
| `hub.management.daemon.get_status.request` | [HubProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HubProtocol.kt) |
| `hub.management.daemon.permissions.update.request` | [HubProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HubProtocol.kt) |
| `import_agent_request` | [SessionImportApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/SessionImportApi.kt) |
| `kill_terminal_request` | [TerminalApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TerminalApi.kt) |
| `list_available_editors_request` | [ProjectApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProjectApi.kt) |
| `list_commands_request` | [ComposerApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ComposerApi.kt) |
| `list_terminals_request` | [TerminalApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TerminalApi.kt) |
| `mcp_server.access.list.request` | [McpApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/McpApi.kt) |
| `mcp_server.approval_codes.create.request` | [McpApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/McpApi.kt) |
| `mcp_server.approvals.decide.request` | [McpApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/McpApi.kt) |
| `mcp_server.configure.request` | [McpApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/McpApi.kt) |
| `mcp_server.credentials.revoke.request` | [McpApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/McpApi.kt) |
| `mcp_server.get_status.request` | [McpApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/McpApi.kt) |
| `mcp_server.tokens.create.request` | [McpApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/McpApi.kt) |
| `open_in_editor_request` | [ProjectApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProjectApi.kt) |
| `open_project_request` | [ProjectApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProjectApi.kt) |
| `plugin.catalog.get.request` | [PluginApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginApi.kt) |
| `plugin.directory.inspect.request` | [PluginApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginApi.kt) |
| `plugin.directory.install.request` | [PluginSources.kt](../app/src/main/java/com/kevinzonda/paseo/feature/tools/PluginSources.kt) |
| `plugin.disable.request` | [PluginApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginApi.kt)（动态） |
| `plugin.enable.request` | [PluginApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginApi.kt)（动态） |
| `plugin.list.request` | [PluginApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginApi.kt) |
| `plugin.logs.get.request` | [PluginApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginApi.kt) |
| `plugin.registry.get.request` | [PluginApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginApi.kt) |
| `plugin.registry.list.request` | [PluginApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginApi.kt) |
| `plugin.reload.request` | [PluginApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginApi.kt)（动态） |
| `plugin.remove.request` | [PluginProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginProtocol.kt) |
| `plugin.rpc.invoke.request` | [PluginApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginApi.kt)、[Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/Daemon.kt)、[PluginProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginProtocol.kt) |
| `plugin.rpc.subscribe.request` | [PluginStreams.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginStreams.kt) |
| `plugin.set_required.request` | [PluginApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginApi.kt)（动态） |
| `plugin.source.install.request` | [PluginProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginProtocol.kt) |
| `plugin.source.status.request` | [PluginApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginApi.kt) |
| `plugin.source.update.apply.request` | [PluginProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginProtocol.kt) |
| `plugin.source.update.preview.request` | [PluginApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginApi.kt) |
| `project.add.request` | [ProjectApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProjectApi.kt) |
| `project.create_directory.request` | [HostDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/feature/workspace/HostDirectory.kt) |
| `project.github.clone.request` | [GithubProjects.kt](../app/src/main/java/com/kevinzonda/paseo/feature/workspace/GithubProjects.kt) |
| `project.icon.get.request` | [ProjectApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProjectApi.kt) |
| `project.icon.set.request` | [ProjectApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProjectApi.kt) |
| `project.list.request` | [ProjectApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProjectApi.kt) |
| `project.remove.request` | [ProjectApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProjectApi.kt)、[Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/Daemon.kt) |
| `project.rename.request` | [ProjectApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProjectApi.kt) |
| `project.suggestions.request` | [ProjectApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProjectApi.kt) |
| `provider.controls.list.request` | [ProviderApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProviderApi.kt) |
| `provider.installation.check_updates.request` | [ProviderApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProviderApi.kt) |
| `provider.installation.inspect.request` | [ProviderApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProviderApi.kt) |
| `provider.installation.update.request` | [ProviderApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProviderApi.kt) |
| `provider.installation.update.subscribe.request` | [ProviderApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProviderApi.kt) |
| `provider.instance.secrets.set.request` | [HostApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostApi.kt) |
| `provider.usage.list.request` | [HostUsageApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostUsageApi.kt) |
| `provider_diagnostic_request` | [ProviderApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProviderApi.kt) |
| `pull_request_timeline_request` | [GitApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitApi.kt) |
| `push.unregister.request` | [CloudPushApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/CloudPushApi.kt) |
| `read_project_config_request` | [ProjectApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProjectApi.kt)、[Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/Daemon.kt) |
| `refresh_agent_request` | [SessionActionsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/SessionActionsApi.kt) |
| `refresh_providers_snapshot_request` | [ProviderOperations.kt](../app/src/main/java/com/kevinzonda/paseo/feature/provider/ProviderOperations.kt) |
| `register_push_token` | [CloudPushApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/CloudPushApi.kt) |
| `restart_server_request` | [HostDaemonApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostDaemonApi.kt) |
| `resume_agent_request` | [ChatLifecycleApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ChatLifecycleApi.kt) |
| `schedule/create` | [ScheduleSave.kt](../app/src/main/java/com/kevinzonda/paseo/feature/tools/ScheduleSave.kt) |
| `schedule/delete` | [ScheduleApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ScheduleApi.kt)（动态） |
| `schedule/inspect` | [AgentApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/AgentApi.kt) |
| `schedule/list` | [ScheduleApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ScheduleApi.kt) |
| `schedule/logs` | [ScheduleApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ScheduleApi.kt) |
| `schedule/pause` | [ScheduleApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ScheduleApi.kt)（动态） |
| `schedule/resume` | [ScheduleApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ScheduleApi.kt)（动态） |
| `schedule/run-once` | [ScheduleApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ScheduleApi.kt)（动态） |
| `schedule/update` | [ScheduleSave.kt](../app/src/main/java/com/kevinzonda/paseo/feature/tools/ScheduleSave.kt) |
| `send_agent_message_request` | [QueueDraft.kt](../app/src/main/java/com/kevinzonda/paseo/feature/composer/QueueDraft.kt)、[HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/HostChannels.kt) |
| `session.events.set_subscription.request` | [Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/Daemon.kt) |
| `set_agent_feature_request` | [ProviderLiveConfig.kt](../app/src/main/java/com/kevinzonda/paseo/feature/provider/ProviderLiveConfig.kt) |
| `set_agent_mode_request` | [ProviderLiveConfig.kt](../app/src/main/java/com/kevinzonda/paseo/feature/provider/ProviderLiveConfig.kt) |
| `set_agent_model_request` | [ProviderLiveConfig.kt](../app/src/main/java/com/kevinzonda/paseo/feature/provider/ProviderLiveConfig.kt) |
| `set_agent_thinking_request` | [ProviderLiveConfig.kt](../app/src/main/java/com/kevinzonda/paseo/feature/provider/ProviderLiveConfig.kt) |
| `set_daemon_config_request` | [HostApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostApi.kt)、[PluginApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginApi.kt)、[PluginProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/PluginProtocol.kt) |
| `set_voice_mode` | [VoiceApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/VoiceApi.kt) |
| `shutdown_server_request` | [HostDaemonApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostDaemonApi.kt) |
| `speech.local_models.delete.request` | [SpeechModelProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/SpeechModelProtocol.kt) |
| `speech.local_models.download.request` | [SpeechModelProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/SpeechModelProtocol.kt) |
| `speech.local_models.list.request` | [SpeechModelProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/SpeechModelProtocol.kt) |
| `stash_list_request` | [GitApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitApi.kt) |
| `stash_pop_request` | [GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitOperations.kt) |
| `stash_save_request` | [GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitOperations.kt) |
| `subscribe_checkout_diff_request` | [GitApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitApi.kt) |
| `subscribe_terminal_request` | [TerminalApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TerminalApi.kt) |
| `subscribe_terminals_request` | [TerminalDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/feature/terminal/TerminalDirectory.kt) |
| `subscription.release.request` | [DeviceAccessApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/DeviceAccessApi.kt)、[Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/Daemon.kt) |
| `terminal.rename.request` | [TerminalApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TerminalApi.kt) |
| `terminal_input` | [TerminalApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TerminalApi.kt) |
| `tunnel.exposure.close.request` | [TunnelProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TunnelProtocol.kt) |
| `tunnel.exposure.open.request` | [TunnelProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TunnelProtocol.kt) |
| `tunnel.exposures.list.request` | [TunnelApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TunnelApi.kt) |
| `tunnel.providers.list.request` | [TunnelApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TunnelApi.kt) |
| `unsubscribe_checkout_diff_request` | [GitApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/GitApi.kt) |
| `unsubscribe_terminal_request` | [TerminalApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TerminalApi.kt) |
| `unsubscribe_terminals_request` | [TerminalDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/feature/terminal/TerminalDirectory.kt) |
| `update_agent_request` | [SessionActionsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/SessionActionsApi.kt) |
| `usage.list_reports.request` | [HostUsageApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/HostUsageApi.kt)、[Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/Daemon.kt)、[ProviderApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProviderApi.kt) |
| `validate_branch_request` | [WorkspaceRefsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/WorkspaceRefsApi.kt) |
| `voice_audio_chunk` | [VoiceEvents.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/VoiceEvents.kt) |
| `workspace.archive.inspect.request` | [WorkspaceApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/WorkspaceApi.kt) |
| `workspace.archive.list.request` | [SessionArchiveApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/SessionArchiveApi.kt) |
| `workspace.archive.sync.request` | [ArchiveSync.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ArchiveSync.kt)（动态） |
| `workspace.archive.undo.request` | [SessionArchiveApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/SessionArchiveApi.kt) |
| `workspace.base_branch.set.request` | [EntityApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/EntityApi.kt) |
| `workspace.clear_attention.request` | [WorkspaceApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/WorkspaceApi.kt) |
| `workspace.create.request` | [WorkspaceCreation.kt](../app/src/main/java/com/kevinzonda/paseo/feature/workspace/WorkspaceCreation.kt) |
| `workspace.github.search_repositories.request` | [GithubProjects.kt](../app/src/main/java/com/kevinzonda/paseo/feature/workspace/GithubProjects.kt) |
| `workspace.label.assignment.set.request` | [WorkspaceApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/WorkspaceApi.kt) |
| `workspace.label.delete.inspect.request` | [WorkspaceApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/WorkspaceApi.kt) |
| `workspace.label.delete.request` | [WorkspaceApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/WorkspaceApi.kt) |
| `workspace.label.list.request` | [WorkspaceApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/WorkspaceApi.kt) |
| `workspace.label.update.request` | [WorkspaceApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/WorkspaceApi.kt) |
| `workspace.mark_unread.request` | [WorkspaceApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/WorkspaceApi.kt) |
| `workspace.metadata.update.request` | [EntityApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/EntityApi.kt) |
| `workspace.pin.set.request` | [WorkspaceApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/WorkspaceApi.kt) |
| `workspace.recovery.inspect.request` | [SessionArchiveApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/SessionArchiveApi.kt) |
| `workspace.recovery.restore.request` | [SessionArchiveApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/SessionArchiveApi.kt) |
| `workspace.script.list.request` | [ToolsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ToolsApi.kt) |
| `workspace.script.start.request` | [ToolsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ToolsApi.kt)（动态） |
| `workspace.script.stop.request` | [ToolsApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ToolsApi.kt)（动态） |
| `workspace.script.tunnel.close.request` | [TunnelProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TunnelProtocol.kt) |
| `workspace.script.tunnel.open.request` | [TunnelProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TunnelProtocol.kt) |
| `workspace.setup.run.request` | [WorkspaceApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/WorkspaceApi.kt) |
| `workspace.setup.subscribe.request` | [ProjectEvents.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProjectEvents.kt) |
| `workspace.title.set.request` | [WorkspaceApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/WorkspaceApi.kt) |
| `workspace_setup_status_request` | [ProjectEvents.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProjectEvents.kt) |
| `write_project_config_request` | [ProjectApi.kt](../app/src/main/java/com/kevinzonda/paseo/core/protocol/ProjectApi.kt)、[Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/core/network/Daemon.kt) |
