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
| `abort_request` | [VoiceEvents.kt](../app/src/main/java/com/kevinzonda/paseo/VoiceEvents.kt) |
| `access.account.avatar.get.request` | [DeviceAccessAvatar.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccessAvatar.kt) |
| `access.account.avatar.set.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccess.kt) |
| `access.account.revoke.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccess.kt) |
| `access.account.update.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccess.kt) |
| `access.account.upsert_external.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccess.kt) |
| `access.accounts.list.request` | [DeviceAccessSheet.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccessSheet.kt) |
| `access.credential.revoke.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccess.kt) |
| `access.invitation.create.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccess.kt) |
| `access.invitation.list.request` | [DeviceAccessSheet.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccessSheet.kt) |
| `access.invitation.revoke.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccess.kt) |
| `access.policy.set.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccess.kt) |
| `access.session.evict.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccess.kt) |
| `access.session.set_scope.request` | [DeviceAccess.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccess.kt) |
| `access.status.get.request` | [DeviceAccessSheet.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccessSheet.kt) |
| `agent.archive.sync.request` | [ArchiveSync.kt](../app/src/main/java/com/kevinzonda/paseo/ArchiveSync.kt)（动态） |
| `agent.background_work.list.request` | [AgentTasksUi.kt](../app/src/main/java/com/kevinzonda/paseo/AgentTasksUi.kt) |
| `agent.background_work.stop.request` | [AgentTasksUi.kt](../app/src/main/java/com/kevinzonda/paseo/AgentTasksUi.kt) |
| `agent.config.apply.request` | [LiveAgentOptions.kt](../app/src/main/java/com/kevinzonda/paseo/LiveAgentOptions.kt) |
| `agent.create.request` | [NewChat.kt](../app/src/main/java/com/kevinzonda/paseo/NewChat.kt) |
| `agent.detach.request` | [ChildDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/ChildDirectory.kt) |
| `agent.fork_context.request` | [Chat.kt](../app/src/main/java/com/kevinzonda/paseo/Chat.kt)、[StreamMessage.kt](../app/src/main/java/com/kevinzonda/paseo/StreamMessage.kt) |
| `agent.metadata.update.request` | [EntityDetails.kt](../app/src/main/java/com/kevinzonda/paseo/EntityDetails.kt) |
| `agent.provider.switch.request` | [QueueDraft.kt](../app/src/main/java/com/kevinzonda/paseo/QueueDraft.kt) |
| `agent.provider_subagents.archive.request` | [AgentTracks.kt](../app/src/main/java/com/kevinzonda/paseo/AgentTracks.kt) |
| `agent.provider_subagents.list.request` | [Subagents.kt](../app/src/main/java/com/kevinzonda/paseo/Subagents.kt) |
| `agent.provider_subagents.timeline.get.request` | [Subagents.kt](../app/src/main/java/com/kevinzonda/paseo/Subagents.kt) |
| `agent.queue.promote.request` | [QueueUi.kt](../app/src/main/java/com/kevinzonda/paseo/QueueUi.kt) |
| `agent.queue.sync.request` | [LiveQueue.kt](../app/src/main/java/com/kevinzonda/paseo/LiveQueue.kt) |
| `agent.queue.withdraw.request` | [QueueUi.kt](../app/src/main/java/com/kevinzonda/paseo/QueueUi.kt) |
| `agent.rewind.request` | [StreamMessage.kt](../app/src/main/java/com/kevinzonda/paseo/StreamMessage.kt) |
| `agent.skills.get_status.request` | [HostSkills.kt](../app/src/main/java/com/kevinzonda/paseo/HostSkills.kt) |
| `agent.skills.reconcile.request` | [HostSkills.kt](../app/src/main/java/com/kevinzonda/paseo/HostSkills.kt) |
| `agent.skills.save_selection.request` | [HostSkills.kt](../app/src/main/java/com/kevinzonda/paseo/HostSkills.kt) |
| `agent.skills.uninstall.request` | [HostSkills.kt](../app/src/main/java/com/kevinzonda/paseo/HostSkills.kt) |
| `agent.timeline.list_prompts.request` | [TimelineSearch.kt](../app/src/main/java/com/kevinzonda/paseo/TimelineSearch.kt) |
| `agent.timeline.search.request` | [TimelineSearch.kt](../app/src/main/java/com/kevinzonda/paseo/TimelineSearch.kt) |
| `agent.timeline.set_subscription.request` | [PaseoModel.kt](../app/src/main/java/com/kevinzonda/paseo/PaseoModel.kt) |
| `agent.unarchive.request` | [Tools.kt](../app/src/main/java/com/kevinzonda/paseo/Tools.kt) |
| `agent_permission_response` | [PaseoModel.kt](../app/src/main/java/com/kevinzonda/paseo/PaseoModel.kt) |
| `archive_agent_request` | [AgentTracks.kt](../app/src/main/java/com/kevinzonda/paseo/AgentTracks.kt)、[Chat.kt](../app/src/main/java/com/kevinzonda/paseo/Chat.kt)、[NavigationMenus.kt](../app/src/main/java/com/kevinzonda/paseo/NavigationMenus.kt)、[PaseoModel.kt](../app/src/main/java/com/kevinzonda/paseo/PaseoModel.kt) |
| `archive_workspace_request` | [Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/Daemon.kt)、[WorkspaceArchive.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceArchive.kt) |
| `audio_played` | [VoiceEvents.kt](../app/src/main/java/com/kevinzonda/paseo/VoiceEvents.kt) |
| `authentication.cancel.request` | [Authentication.kt](../app/src/main/java/com/kevinzonda/paseo/Authentication.kt) |
| `authentication.disconnect.request` | [Authentication.kt](../app/src/main/java/com/kevinzonda/paseo/Authentication.kt) |
| `authentication.input.request` | [Authentication.kt](../app/src/main/java/com/kevinzonda/paseo/Authentication.kt) |
| `authentication.list_sources.request` | [Authentication.kt](../app/src/main/java/com/kevinzonda/paseo/Authentication.kt) |
| `authentication.observe_attempt.request` | [Authentication.kt](../app/src/main/java/com/kevinzonda/paseo/Authentication.kt) |
| `authentication.revoke.request` | [Authentication.kt](../app/src/main/java/com/kevinzonda/paseo/Authentication.kt) |
| `authentication.start.request` | [Authentication.kt](../app/src/main/java/com/kevinzonda/paseo/Authentication.kt) |
| `branch_suggestions_request` | [EntityDetails.kt](../app/src/main/java/com/kevinzonda/paseo/EntityDetails.kt)、[GitActions.kt](../app/src/main/java/com/kevinzonda/paseo/GitActions.kt)、[WorkspacePlacementUi.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspacePlacementUi.kt) |
| `cancel_agent_request` | [Composer.kt](../app/src/main/java/com/kevinzonda/paseo/Composer.kt) |
| `capture_terminal_request` | [TerminalCapture.kt](../app/src/main/java/com/kevinzonda/paseo/TerminalCapture.kt) |
| `checkout.commits.file_diff.request` | [Workspace.kt](../app/src/main/java/com/kevinzonda/paseo/Workspace.kt) |
| `checkout.commits.list.request` | [Workspace.kt](../app/src/main/java/com/kevinzonda/paseo/Workspace.kt) |
| `checkout.diff.get.request` | [GitReview.kt](../app/src/main/java/com/kevinzonda/paseo/GitReview.kt) |
| `checkout.discard_changes.request` | [GitReviewUi.kt](../app/src/main/java/com/kevinzonda/paseo/GitReviewUi.kt) |
| `checkout.forge.get_check_details.request` | [GitPrProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/GitPrProtocol.kt) |
| `checkout.forge.set_auto_merge.request` | [GitPrProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/GitPrProtocol.kt) |
| `checkout.github.get_check_details.request` | [GitPrProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/GitPrProtocol.kt) |
| `checkout.github.set_auto_merge.request` | [GitPrProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/GitPrProtocol.kt) |
| `checkout.refresh.request` | [GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/GitOperations.kt) |
| `checkout.rename_branch.request` | [GitActions.kt](../app/src/main/java/com/kevinzonda/paseo/GitActions.kt)、[GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/GitOperations.kt) |
| `checkout.worktrees.list.request` | [WorkspaceCreation.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceCreation.kt) |
| `checkout_commit_request` | [GitActions.kt](../app/src/main/java/com/kevinzonda/paseo/GitActions.kt) |
| `checkout_merge_from_base_request` | [GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/GitOperations.kt) |
| `checkout_merge_request` | [GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/GitOperations.kt) |
| `checkout_pr_create_request` | [GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/GitOperations.kt)、[Workspace.kt](../app/src/main/java/com/kevinzonda/paseo/Workspace.kt) |
| `checkout_pr_merge_request` | [GitPrProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/GitPrProtocol.kt) |
| `checkout_pr_status_request` | [GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/GitOperations.kt)、[Workspace.kt](../app/src/main/java/com/kevinzonda/paseo/Workspace.kt) |
| `checkout_pull_request` | [GitActions.kt](../app/src/main/java/com/kevinzonda/paseo/GitActions.kt)（动态） |
| `checkout_push_request` | [GitActions.kt](../app/src/main/java/com/kevinzonda/paseo/GitActions.kt)（动态） |
| `checkout_status_request` | [EntityDetails.kt](../app/src/main/java/com/kevinzonda/paseo/EntityDetails.kt)、[GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/GitOperations.kt)、[Workspace.kt](../app/src/main/java/com/kevinzonda/paseo/Workspace.kt)、[WorkspaceArchive.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceArchive.kt)、[WorkspaceExplorer.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceExplorer.kt) |
| `checkout_switch_branch_request` | [GitActions.kt](../app/src/main/java/com/kevinzonda/paseo/GitActions.kt)、[GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/GitOperations.kt) |
| `clear_agent_attention` | [PaseoModel.kt](../app/src/main/java/com/kevinzonda/paseo/PaseoModel.kt) |
| `client_heartbeat` | [NotificationController.kt](../app/src/main/java/com/kevinzonda/paseo/NotificationController.kt) |
| `close_items_request` | [ArchiveSelection.kt](../app/src/main/java/com/kevinzonda/paseo/ArchiveSelection.kt) |
| `create_terminal_request` | [WorkspaceTabs.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceTabs.kt) |
| `creation.subscribe.request` | [CreationRecovery.kt](../app/src/main/java/com/kevinzonda/paseo/CreationRecovery.kt)、[Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/Daemon.kt) |
| `daemon.auth.password.set.request` | [DaemonManagement.kt](../app/src/main/java/com/kevinzonda/paseo/DaemonManagement.kt) |
| `daemon.clients.list.request` | [DeviceAccessSheet.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccessSheet.kt) |
| `daemon.config.reload.request` | [DaemonManagement.kt](../app/src/main/java/com/kevinzonda/paseo/DaemonManagement.kt) |
| `daemon.get_pairing_offer.request` | [DeviceAccessSheet.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccessSheet.kt) |
| `daemon.get_status.request` | [DaemonManagement.kt](../app/src/main/java/com/kevinzonda/paseo/DaemonManagement.kt)、[HostDaemonLifecycle.kt](../app/src/main/java/com/kevinzonda/paseo/HostDaemonLifecycle.kt) |
| `daemon.tailscale.set.request` | [DaemonManagement.kt](../app/src/main/java/com/kevinzonda/paseo/DaemonManagement.kt) |
| `daemon.update.request` | [Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/Daemon.kt)、[HostDaemonLifecycle.kt](../app/src/main/java/com/kevinzonda/paseo/HostDaemonLifecycle.kt) |
| `delete_agent_request` | [ChatLifecycle.kt](../app/src/main/java/com/kevinzonda/paseo/ChatLifecycle.kt) |
| `diagnostics.request` | [DaemonManagement.kt](../app/src/main/java/com/kevinzonda/paseo/DaemonManagement.kt) |
| `dictation_stream_cancel` | [Dictation.kt](../app/src/main/java/com/kevinzonda/paseo/Dictation.kt) |
| `dictation_stream_chunk` | [Dictation.kt](../app/src/main/java/com/kevinzonda/paseo/Dictation.kt) |
| `dictation_stream_finish` | [Dictation.kt](../app/src/main/java/com/kevinzonda/paseo/Dictation.kt) |
| `dictation_stream_start` | [Dictation.kt](../app/src/main/java/com/kevinzonda/paseo/Dictation.kt) |
| `directory_suggestions_request` | [CommandCenter.kt](../app/src/main/java/com/kevinzonda/paseo/CommandCenter.kt)、[Composer.kt](../app/src/main/java/com/kevinzonda/paseo/Composer.kt)、[HostDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/HostDirectory.kt)、[WorkspaceExplorer.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceExplorer.kt) |
| `fetch_agent_history_request` | [ArchivedWorkspaces.kt](../app/src/main/java/com/kevinzonda/paseo/ArchivedWorkspaces.kt)、[CommandArchives.kt](../app/src/main/java/com/kevinzonda/paseo/CommandArchives.kt) |
| `fetch_agent_request` | [AgentTracks.kt](../app/src/main/java/com/kevinzonda/paseo/AgentTracks.kt)、[ChatLifecycle.kt](../app/src/main/java/com/kevinzonda/paseo/ChatLifecycle.kt)、[ChildDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/ChildDirectory.kt)、[EntityDetails.kt](../app/src/main/java/com/kevinzonda/paseo/EntityDetails.kt)、[HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/HostChannels.kt)、[NotificationController.kt](../app/src/main/java/com/kevinzonda/paseo/NotificationController.kt)、[PaseoModel.kt](../app/src/main/java/com/kevinzonda/paseo/PaseoModel.kt) |
| `fetch_agent_timeline_request` | [HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/HostChannels.kt)、[PaseoModel.kt](../app/src/main/java/com/kevinzonda/paseo/PaseoModel.kt) |
| `fetch_agents_request` | [HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/HostChannels.kt)、[PaseoModel.kt](../app/src/main/java/com/kevinzonda/paseo/PaseoModel.kt)、[Tools.kt](../app/src/main/java/com/kevinzonda/paseo/Tools.kt) |
| `fetch_recent_provider_sessions_request` | [ImportSessions.kt](../app/src/main/java/com/kevinzonda/paseo/ImportSessions.kt) |
| `fetch_workspace_request` | [ArchivedWorkspaces.kt](../app/src/main/java/com/kevinzonda/paseo/ArchivedWorkspaces.kt)、[EntityDetails.kt](../app/src/main/java/com/kevinzonda/paseo/EntityDetails.kt) |
| `fetch_workspaces_request` | [PaseoModel.kt](../app/src/main/java/com/kevinzonda/paseo/PaseoModel.kt) |
| `file.upload.request` | [Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/Daemon.kt) |
| `file_explorer_request` | [HostDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/HostDirectory.kt)、[RichResourcesPreview.kt](../app/src/main/java/com/kevinzonda/paseo/RichResourcesPreview.kt)、[RichResourcesTransfers.kt](../app/src/main/java/com/kevinzonda/paseo/RichResourcesTransfers.kt)、[Workspace.kt](../app/src/main/java/com/kevinzonda/paseo/Workspace.kt)、[WorkspaceExplorer.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceExplorer.kt) |
| `forge.search.request` | [WorkspacePlacementUi.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspacePlacementUi.kt) |
| `fs.entry.create.request` | [Workspace.kt](../app/src/main/java/com/kevinzonda/paseo/Workspace.kt) |
| `fs.entry.delete.request` | [Workspace.kt](../app/src/main/java/com/kevinzonda/paseo/Workspace.kt)（动态） |
| `fs.entry.duplicate.request` | [Workspace.kt](../app/src/main/java/com/kevinzonda/paseo/Workspace.kt)（动态） |
| `fs.entry.rename.request` | [Workspace.kt](../app/src/main/java/com/kevinzonda/paseo/Workspace.kt)（动态） |
| `fs.file.subscribe.request` | [HtmlFile.kt](../app/src/main/java/com/kevinzonda/paseo/HtmlFile.kt) |
| `fs.file.write.request` | [Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/Daemon.kt)、[Workspace.kt](../app/src/main/java/com/kevinzonda/paseo/Workspace.kt) |
| `get_daemon_config_request` | [HostAgentSettings.kt](../app/src/main/java/com/kevinzonda/paseo/HostAgentSettings.kt)、[HostSettings.kt](../app/src/main/java/com/kevinzonda/paseo/HostSettings.kt)、[LiveAgentOptions.kt](../app/src/main/java/com/kevinzonda/paseo/LiveAgentOptions.kt)、[PluginGallery.kt](../app/src/main/java/com/kevinzonda/paseo/PluginGallery.kt) |
| `get_providers_snapshot_request` | [Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/Daemon.kt)、[HostAgentSettings.kt](../app/src/main/java/com/kevinzonda/paseo/HostAgentSettings.kt)、[ImportSessions.kt](../app/src/main/java/com/kevinzonda/paseo/ImportSessions.kt)、[ProviderCatalog.kt](../app/src/main/java/com/kevinzonda/paseo/ProviderCatalog.kt)、[ProviderSettings.kt](../app/src/main/java/com/kevinzonda/paseo/ProviderSettings.kt)、[ScheduleEditor.kt](../app/src/main/java/com/kevinzonda/paseo/ScheduleEditor.kt) |
| `github_search_request` | [WorkspacePlacementUi.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspacePlacementUi.kt) |
| `heartbeat.live.sync.request` | [AgentTracks.kt](../app/src/main/java/com/kevinzonda/paseo/AgentTracks.kt) |
| `hosts.add.request` | [HubProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/HubProtocol.kt) |
| `hosts.link.ack.request` | [HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/HostChannels.kt) |
| `hosts.link.open.request` | [HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/HostChannels.kt) |
| `hosts.list.request` | [HubProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/HubProtocol.kt) |
| `hosts.remove.request` | [HubProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/HubProtocol.kt) |
| `hosts.route.close.request` | [HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/HostChannels.kt) |
| `hosts.route.frame.request` | [HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/HostChannels.kt) |
| `hosts.route.open.request` | [HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/HostChannels.kt) |
| `hosts.update.request` | [HubProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/HubProtocol.kt) |
| `hub.management.daemon.connect.request` | [HubProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/HubProtocol.kt) |
| `hub.management.daemon.disconnect.request` | [HubProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/HubProtocol.kt) |
| `hub.management.daemon.get_status.request` | [HubProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/HubProtocol.kt) |
| `hub.management.daemon.permissions.update.request` | [HubProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/HubProtocol.kt) |
| `import_agent_request` | [ImportSessions.kt](../app/src/main/java/com/kevinzonda/paseo/ImportSessions.kt) |
| `kill_terminal_request` | [Terminal.kt](../app/src/main/java/com/kevinzonda/paseo/Terminal.kt) |
| `list_available_editors_request` | [HostProjectActions.kt](../app/src/main/java/com/kevinzonda/paseo/HostProjectActions.kt) |
| `list_commands_request` | [Composer.kt](../app/src/main/java/com/kevinzonda/paseo/Composer.kt)、[Tools.kt](../app/src/main/java/com/kevinzonda/paseo/Tools.kt) |
| `list_terminals_request` | [NavigationTabs.kt](../app/src/main/java/com/kevinzonda/paseo/NavigationTabs.kt)、[NotificationController.kt](../app/src/main/java/com/kevinzonda/paseo/NotificationController.kt)、[TerminalDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/TerminalDirectory.kt) |
| `mcp_server.access.list.request` | [McpManagement.kt](../app/src/main/java/com/kevinzonda/paseo/McpManagement.kt) |
| `mcp_server.approval_codes.create.request` | [McpManagement.kt](../app/src/main/java/com/kevinzonda/paseo/McpManagement.kt) |
| `mcp_server.approvals.decide.request` | [McpManagement.kt](../app/src/main/java/com/kevinzonda/paseo/McpManagement.kt) |
| `mcp_server.configure.request` | [McpManagement.kt](../app/src/main/java/com/kevinzonda/paseo/McpManagement.kt) |
| `mcp_server.credentials.revoke.request` | [McpManagement.kt](../app/src/main/java/com/kevinzonda/paseo/McpManagement.kt) |
| `mcp_server.get_status.request` | [McpManagement.kt](../app/src/main/java/com/kevinzonda/paseo/McpManagement.kt) |
| `mcp_server.tokens.create.request` | [McpManagement.kt](../app/src/main/java/com/kevinzonda/paseo/McpManagement.kt) |
| `open_in_editor_request` | [HostProjectActions.kt](../app/src/main/java/com/kevinzonda/paseo/HostProjectActions.kt) |
| `open_project_request` | [HostProjectActions.kt](../app/src/main/java/com/kevinzonda/paseo/HostProjectActions.kt) |
| `plugin.catalog.get.request` | [PluginInstaller.kt](../app/src/main/java/com/kevinzonda/paseo/PluginInstaller.kt) |
| `plugin.directory.inspect.request` | [PluginInstaller.kt](../app/src/main/java/com/kevinzonda/paseo/PluginInstaller.kt) |
| `plugin.directory.install.request` | [PluginSources.kt](../app/src/main/java/com/kevinzonda/paseo/PluginSources.kt) |
| `plugin.disable.request` | [PluginGallery.kt](../app/src/main/java/com/kevinzonda/paseo/PluginGallery.kt)（动态） |
| `plugin.enable.request` | [PluginGallery.kt](../app/src/main/java/com/kevinzonda/paseo/PluginGallery.kt)（动态） |
| `plugin.list.request` | [PluginGallery.kt](../app/src/main/java/com/kevinzonda/paseo/PluginGallery.kt) |
| `plugin.logs.get.request` | [PluginGallery.kt](../app/src/main/java/com/kevinzonda/paseo/PluginGallery.kt) |
| `plugin.registry.get.request` | [PluginDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/PluginDirectory.kt) |
| `plugin.registry.list.request` | [PluginDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/PluginDirectory.kt) |
| `plugin.reload.request` | [PluginGallery.kt](../app/src/main/java/com/kevinzonda/paseo/PluginGallery.kt)（动态） |
| `plugin.remove.request` | [PluginProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/PluginProtocol.kt) |
| `plugin.rpc.invoke.request` | [Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/Daemon.kt)、[PluginProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/PluginProtocol.kt)、[PluginRpc.kt](../app/src/main/java/com/kevinzonda/paseo/PluginRpc.kt)、[PluginSettings.kt](../app/src/main/java/com/kevinzonda/paseo/PluginSettings.kt) |
| `plugin.rpc.subscribe.request` | [PluginStreams.kt](../app/src/main/java/com/kevinzonda/paseo/PluginStreams.kt) |
| `plugin.set_required.request` | [PluginGallery.kt](../app/src/main/java/com/kevinzonda/paseo/PluginGallery.kt)（动态） |
| `plugin.source.install.request` | [PluginProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/PluginProtocol.kt) |
| `plugin.source.status.request` | [PluginInstaller.kt](../app/src/main/java/com/kevinzonda/paseo/PluginInstaller.kt) |
| `plugin.source.update.apply.request` | [PluginProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/PluginProtocol.kt) |
| `plugin.source.update.preview.request` | [PluginDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/PluginDirectory.kt)、[PluginInstaller.kt](../app/src/main/java/com/kevinzonda/paseo/PluginInstaller.kt) |
| `project.add.request` | [HostDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/HostDirectory.kt)、[ProjectManagementUi.kt](../app/src/main/java/com/kevinzonda/paseo/ProjectManagementUi.kt)、[WorkspaceCreation.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceCreation.kt) |
| `project.create_directory.request` | [HostDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/HostDirectory.kt) |
| `project.github.clone.request` | [GithubProjects.kt](../app/src/main/java/com/kevinzonda/paseo/GithubProjects.kt) |
| `project.icon.get.request` | [NavigationOverview.kt](../app/src/main/java/com/kevinzonda/paseo/NavigationOverview.kt) |
| `project.icon.set.request` | [ProjectManagementUi.kt](../app/src/main/java/com/kevinzonda/paseo/ProjectManagementUi.kt) |
| `project.list.request` | [ProjectManagementUi.kt](../app/src/main/java/com/kevinzonda/paseo/ProjectManagementUi.kt)、[ScheduleEditor.kt](../app/src/main/java/com/kevinzonda/paseo/ScheduleEditor.kt)、[WorkspacePlacementUi.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspacePlacementUi.kt) |
| `project.remove.request` | [Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/Daemon.kt)、[ProjectManagement.kt](../app/src/main/java/com/kevinzonda/paseo/ProjectManagement.kt) |
| `project.rename.request` | [ProjectManagementUi.kt](../app/src/main/java/com/kevinzonda/paseo/ProjectManagementUi.kt) |
| `project.suggestions.request` | [ProjectManagementUi.kt](../app/src/main/java/com/kevinzonda/paseo/ProjectManagementUi.kt) |
| `provider.controls.list.request` | [AgentProfileEditor.kt](../app/src/main/java/com/kevinzonda/paseo/AgentProfileEditor.kt)、[DraftProviderOptions.kt](../app/src/main/java/com/kevinzonda/paseo/DraftProviderOptions.kt) |
| `provider.installation.check_updates.request` | [ProviderMaintenance.kt](../app/src/main/java/com/kevinzonda/paseo/ProviderMaintenance.kt) |
| `provider.installation.inspect.request` | [ProviderMaintenance.kt](../app/src/main/java/com/kevinzonda/paseo/ProviderMaintenance.kt) |
| `provider.installation.update.request` | [ProviderMaintenance.kt](../app/src/main/java/com/kevinzonda/paseo/ProviderMaintenance.kt) |
| `provider.installation.update.subscribe.request` | [ProviderMaintenance.kt](../app/src/main/java/com/kevinzonda/paseo/ProviderMaintenance.kt) |
| `provider.instance.secrets.set.request` | [HostAgentSettings.kt](../app/src/main/java/com/kevinzonda/paseo/HostAgentSettings.kt) |
| `provider.usage.list.request` | [HostUsage.kt](../app/src/main/java/com/kevinzonda/paseo/HostUsage.kt) |
| `provider_diagnostic_request` | [ProviderHelp.kt](../app/src/main/java/com/kevinzonda/paseo/ProviderHelp.kt) |
| `pull_request_timeline_request` | [GitPrDetails.kt](../app/src/main/java/com/kevinzonda/paseo/GitPrDetails.kt) |
| `push.unregister.request` | [CloudPush.kt](../app/src/main/java/com/kevinzonda/paseo/CloudPush.kt) |
| `read_project_config_request` | [Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/Daemon.kt)、[ProjectScriptsUi.kt](../app/src/main/java/com/kevinzonda/paseo/ProjectScriptsUi.kt) |
| `refresh_agent_request` | [Chat.kt](../app/src/main/java/com/kevinzonda/paseo/Chat.kt) |
| `refresh_providers_snapshot_request` | [ProviderOperations.kt](../app/src/main/java/com/kevinzonda/paseo/ProviderOperations.kt) |
| `register_push_token` | [CloudPush.kt](../app/src/main/java/com/kevinzonda/paseo/CloudPush.kt) |
| `restart_server_request` | [HostDaemonLifecycle.kt](../app/src/main/java/com/kevinzonda/paseo/HostDaemonLifecycle.kt) |
| `resume_agent_request` | [ChatLifecycle.kt](../app/src/main/java/com/kevinzonda/paseo/ChatLifecycle.kt) |
| `schedule/create` | [ScheduleEditor.kt](../app/src/main/java/com/kevinzonda/paseo/ScheduleEditor.kt) |
| `schedule/delete` | [ScheduleManager.kt](../app/src/main/java/com/kevinzonda/paseo/ScheduleManager.kt)（动态） |
| `schedule/inspect` | [AgentTasksUi.kt](../app/src/main/java/com/kevinzonda/paseo/AgentTasksUi.kt) |
| `schedule/list` | [AgentTasksUi.kt](../app/src/main/java/com/kevinzonda/paseo/AgentTasksUi.kt)、[MultiHostUi.kt](../app/src/main/java/com/kevinzonda/paseo/MultiHostUi.kt)、[ScheduleManager.kt](../app/src/main/java/com/kevinzonda/paseo/ScheduleManager.kt) |
| `schedule/logs` | [ScheduleManager.kt](../app/src/main/java/com/kevinzonda/paseo/ScheduleManager.kt) |
| `schedule/pause` | [ScheduleManager.kt](../app/src/main/java/com/kevinzonda/paseo/ScheduleManager.kt)（动态） |
| `schedule/resume` | [ScheduleManager.kt](../app/src/main/java/com/kevinzonda/paseo/ScheduleManager.kt)（动态） |
| `schedule/run-once` | [ScheduleManager.kt](../app/src/main/java/com/kevinzonda/paseo/ScheduleManager.kt)（动态） |
| `schedule/update` | [ScheduleEditor.kt](../app/src/main/java/com/kevinzonda/paseo/ScheduleEditor.kt) |
| `send_agent_message_request` | [HostChannels.kt](../app/src/main/java/com/kevinzonda/paseo/HostChannels.kt)、[QueueDraft.kt](../app/src/main/java/com/kevinzonda/paseo/QueueDraft.kt) |
| `session.events.set_subscription.request` | [Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/Daemon.kt) |
| `set_agent_feature_request` | [LiveAgentOptions.kt](../app/src/main/java/com/kevinzonda/paseo/LiveAgentOptions.kt) |
| `set_agent_mode_request` | [LiveAgentOptions.kt](../app/src/main/java/com/kevinzonda/paseo/LiveAgentOptions.kt) |
| `set_agent_model_request` | [LiveAgentOptions.kt](../app/src/main/java/com/kevinzonda/paseo/LiveAgentOptions.kt) |
| `set_agent_thinking_request` | [LiveAgentOptions.kt](../app/src/main/java/com/kevinzonda/paseo/LiveAgentOptions.kt) |
| `set_daemon_config_request` | [HostAgentSettings.kt](../app/src/main/java/com/kevinzonda/paseo/HostAgentSettings.kt)、[HostSettings.kt](../app/src/main/java/com/kevinzonda/paseo/HostSettings.kt)、[PluginGallery.kt](../app/src/main/java/com/kevinzonda/paseo/PluginGallery.kt)、[PluginProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/PluginProtocol.kt) |
| `set_voice_mode` | [VoicePanel.kt](../app/src/main/java/com/kevinzonda/paseo/VoicePanel.kt) |
| `shutdown_server_request` | [HostDaemonLifecycle.kt](../app/src/main/java/com/kevinzonda/paseo/HostDaemonLifecycle.kt) |
| `speech.local_models.delete.request` | [SpeechModelProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/SpeechModelProtocol.kt) |
| `speech.local_models.download.request` | [SpeechModelProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/SpeechModelProtocol.kt) |
| `speech.local_models.list.request` | [SpeechModelProtocol.kt](../app/src/main/java/com/kevinzonda/paseo/SpeechModelProtocol.kt) |
| `stash_list_request` | [GitOperations.kt](../app/src/main/java/com/kevinzonda/paseo/GitOperations.kt) |
| `stash_pop_request` | [GitActions.kt](../app/src/main/java/com/kevinzonda/paseo/GitActions.kt) |
| `stash_save_request` | [GitActions.kt](../app/src/main/java/com/kevinzonda/paseo/GitActions.kt) |
| `subscribe_checkout_diff_request` | [GitReview.kt](../app/src/main/java/com/kevinzonda/paseo/GitReview.kt)、[WorkspaceExplorer.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceExplorer.kt) |
| `subscribe_terminal_request` | [Terminal.kt](../app/src/main/java/com/kevinzonda/paseo/Terminal.kt) |
| `subscribe_terminals_request` | [TerminalDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/TerminalDirectory.kt) |
| `subscription.release.request` | [Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/Daemon.kt)、[DeviceAccessSheet.kt](../app/src/main/java/com/kevinzonda/paseo/DeviceAccessSheet.kt)、[WorkspaceExplorer.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceExplorer.kt) |
| `terminal.rename.request` | [Terminal.kt](../app/src/main/java/com/kevinzonda/paseo/Terminal.kt) |
| `terminal_input` | [Terminal.kt](../app/src/main/java/com/kevinzonda/paseo/Terminal.kt) |
| `tunnel.exposure.close.request` | [Tunnels.kt](../app/src/main/java/com/kevinzonda/paseo/Tunnels.kt) |
| `tunnel.exposure.open.request` | [Tunnels.kt](../app/src/main/java/com/kevinzonda/paseo/Tunnels.kt) |
| `tunnel.exposures.list.request` | [TunnelManagement.kt](../app/src/main/java/com/kevinzonda/paseo/TunnelManagement.kt) |
| `tunnel.providers.list.request` | [McpManagement.kt](../app/src/main/java/com/kevinzonda/paseo/McpManagement.kt)、[TunnelManagement.kt](../app/src/main/java/com/kevinzonda/paseo/TunnelManagement.kt) |
| `unsubscribe_checkout_diff_request` | [GitReview.kt](../app/src/main/java/com/kevinzonda/paseo/GitReview.kt) |
| `unsubscribe_terminal_request` | [Terminal.kt](../app/src/main/java/com/kevinzonda/paseo/Terminal.kt) |
| `unsubscribe_terminals_request` | [TerminalDirectory.kt](../app/src/main/java/com/kevinzonda/paseo/TerminalDirectory.kt) |
| `update_agent_request` | [Chat.kt](../app/src/main/java/com/kevinzonda/paseo/Chat.kt)、[NavigationMenus.kt](../app/src/main/java/com/kevinzonda/paseo/NavigationMenus.kt) |
| `usage.list_reports.request` | [ComposerQuota.kt](../app/src/main/java/com/kevinzonda/paseo/ComposerQuota.kt)、[Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/Daemon.kt)、[HostUsage.kt](../app/src/main/java/com/kevinzonda/paseo/HostUsage.kt) |
| `validate_branch_request` | [WorkspaceBranchValidation.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceBranchValidation.kt) |
| `voice_audio_chunk` | [VoiceEvents.kt](../app/src/main/java/com/kevinzonda/paseo/VoiceEvents.kt) |
| `workspace.archive.inspect.request` | [ProjectManagement.kt](../app/src/main/java/com/kevinzonda/paseo/ProjectManagement.kt)、[WorkspaceArchive.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceArchive.kt) |
| `workspace.archive.list.request` | [ArchivedWorkspaces.kt](../app/src/main/java/com/kevinzonda/paseo/ArchivedWorkspaces.kt)、[CommandArchives.kt](../app/src/main/java/com/kevinzonda/paseo/CommandArchives.kt) |
| `workspace.archive.sync.request` | [ArchiveSync.kt](../app/src/main/java/com/kevinzonda/paseo/ArchiveSync.kt)（动态） |
| `workspace.archive.undo.request` | [ArchivedWorkspaces.kt](../app/src/main/java/com/kevinzonda/paseo/ArchivedWorkspaces.kt) |
| `workspace.base_branch.set.request` | [EntityDetails.kt](../app/src/main/java/com/kevinzonda/paseo/EntityDetails.kt) |
| `workspace.clear_attention.request` | [WorkspaceLabels.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceLabels.kt) |
| `workspace.create.request` | [WorkspaceCreation.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceCreation.kt) |
| `workspace.github.search_repositories.request` | [GithubProjectSheet.kt](../app/src/main/java/com/kevinzonda/paseo/GithubProjectSheet.kt) |
| `workspace.label.assignment.set.request` | [WorkspaceLabels.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceLabels.kt) |
| `workspace.label.delete.inspect.request` | [WorkspaceLabels.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceLabels.kt) |
| `workspace.label.delete.request` | [WorkspaceLabels.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceLabels.kt) |
| `workspace.label.list.request` | [WorkspaceLabels.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceLabels.kt) |
| `workspace.label.update.request` | [WorkspaceLabels.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceLabels.kt) |
| `workspace.mark_unread.request` | [WorkspaceLabels.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceLabels.kt) |
| `workspace.metadata.update.request` | [EntityDetails.kt](../app/src/main/java/com/kevinzonda/paseo/EntityDetails.kt) |
| `workspace.pin.set.request` | [NavigationMenus.kt](../app/src/main/java/com/kevinzonda/paseo/NavigationMenus.kt) |
| `workspace.recovery.inspect.request` | [ArchivedWorkspaces.kt](../app/src/main/java/com/kevinzonda/paseo/ArchivedWorkspaces.kt) |
| `workspace.recovery.restore.request` | [ArchivedWorkspaces.kt](../app/src/main/java/com/kevinzonda/paseo/ArchivedWorkspaces.kt) |
| `workspace.script.list.request` | [Tools.kt](../app/src/main/java/com/kevinzonda/paseo/Tools.kt)、[TunnelManagement.kt](../app/src/main/java/com/kevinzonda/paseo/TunnelManagement.kt) |
| `workspace.script.start.request` | [Tools.kt](../app/src/main/java/com/kevinzonda/paseo/Tools.kt)（动态） |
| `workspace.script.stop.request` | [Tools.kt](../app/src/main/java/com/kevinzonda/paseo/Tools.kt)（动态） |
| `workspace.script.tunnel.close.request` | [Tunnels.kt](../app/src/main/java/com/kevinzonda/paseo/Tunnels.kt) |
| `workspace.script.tunnel.open.request` | [Tunnels.kt](../app/src/main/java/com/kevinzonda/paseo/Tunnels.kt) |
| `workspace.setup.run.request` | [WorkspaceSetup.kt](../app/src/main/java/com/kevinzonda/paseo/WorkspaceSetup.kt) |
| `workspace.setup.subscribe.request` | [ProjectEvents.kt](../app/src/main/java/com/kevinzonda/paseo/ProjectEvents.kt) |
| `workspace.title.set.request` | [NavigationMenus.kt](../app/src/main/java/com/kevinzonda/paseo/NavigationMenus.kt) |
| `workspace_setup_status_request` | [ProjectEvents.kt](../app/src/main/java/com/kevinzonda/paseo/ProjectEvents.kt) |
| `write_project_config_request` | [Daemon.kt](../app/src/main/java/com/kevinzonda/paseo/Daemon.kt)、[ProjectScriptsUi.kt](../app/src/main/java/com/kevinzonda/paseo/ProjectScriptsUi.kt) |
