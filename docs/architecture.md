# Android 代码导航

应用保留单个 Gradle 模块 `:app`。在 [源码目录](../app/src/main/java/com/kevinzonda/paseo) 中，Android 组件入口、语言选择和 [PaseoModel](../app/src/main/java/com/kevinzonda/paseo/PaseoModel.kt) 留在根包。页面仍通过同一个 ViewModel 读状态、发起操作。控制器与 ViewModel 的生命周期一致，连接和草稿各按自己的标识隔离。

## 从用户操作找到代码

| 操作 | 代码位置 | 关键行为 |
| --- | --- | --- |
| 连接、重试、切换地址 | [HostConnectionManager](../app/src/main/java/com/kevinzonda/paseo/feature/host/HostConnectionManager.kt)、[HostSession](../app/src/main/java/com/kevinzonda/paseo/feature/host/HostSession.kt) | 每个配对有独立连接。修改名称复用原连接。换地址时先验证候选连接，首轮目录同步成功才替换原连接。 |
| 刷新目录 | [DirectorySync](../app/src/main/java/com/kevinzonda/paseo/feature/host/DirectorySync.kt) | 分页拉取期间暂存事件，完成后核对连接与请求序号，再回放事件。 |
| 打开和退出聊天 | [NavigationController](../app/src/main/java/com/kevinzonda/paseo/navigation/NavigationController.kt)、[TimelineController](../app/src/main/java/com/kevinzonda/paseo/feature/chat/TimelineController.kt) | 返回动画期间保留当前聊天。最后一个聊天视图卸载后才清理选中项并释放订阅。 |
| 读取历史、恢复位置 | [CacheCoordinator](../app/src/main/java/com/kevinzonda/paseo/core/storage/CacheCoordinator.kt)、[ChatScrollController](../app/src/main/java/com/kevinzonda/paseo/feature/chat/ChatScrollController.kt) | 缓存按主机、工作区和会话区分。主机切换或清空缓存后，旧回调不能更新新目录。 |
| 新建和继续对话 | [DraftController](../app/src/main/java/com/kevinzonda/paseo/feature/composer/DraftController.kt)、[ConversationComposer](../app/src/main/java/com/kevinzonda/paseo/feature/composer/ConversationComposer.kt)、[ComposerSubmission](../app/src/main/java/com/kevinzonda/paseo/feature/composer/ComposerSubmission.kt) | 两条路径都在提交时记录文本和附件。新建走创建请求，普通对话由 [MessageSender](../app/src/main/java/com/kevinzonda/paseo/feature/composer/MessageSender.kt) 处理发送回执。 |
| 队列、审批和停止任务 | [ConversationController](../app/src/main/java/com/kevinzonda/paseo/feature/chat/ConversationController.kt) | 按会话保存队列草稿，审批与停止请求核对主机、会话和连接。 |
| 外观、通用控件和动效 | [AppearanceSettings](../app/src/main/java/com/kevinzonda/paseo/core/preference/AppearanceSettings.kt)、[design](../app/src/main/java/com/kevinzonda/paseo/design) | 外观偏好和 Compose 组件分开管理。包含业务数据的公共页面框架放在 ui 包。 |

## 追踪协议

从[协议覆盖清单](protocol.md)按消息名查找入口。[core/network](../app/src/main/java/com/kevinzonda/paseo/core/network) 处理连接、帧传输和请求关联。[core/protocol](../app/src/main/java/com/kevinzonda/paseo/core/protocol) 提供面向操作的接口。需要处理订阅、重试或回执的流程由对应控制器管理。部分底层接口保留 JSON，便于兼容旧主机和可选字段。

例如，聊天查找从 [TimelineSearch](../app/src/main/java/com/kevinzonda/paseo/feature/chat/TimelineSearch.kt) 进入 [TimelineApi](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TimelineApi.kt)。空查询请求提示列表，有文字时请求匹配位置。翻页时 [TimelineController](../app/src/main/java/com/kevinzonda/paseo/feature/chat/TimelineController.kt) 复用当前会话的游标与时间线版本。

## 修改文案

英文资源位于 [values/strings.xml](../app/src/main/res/values/strings.xml)，中文资源位于 [values-zh/strings.xml](../app/src/main/res/values-zh/strings.xml)。两边使用相同的 `ui_` 资源名，构建时自动生成资源索引。现有 `ui()` 调用仍以中文模板查找译文，修改中文模板时同步更新调用点，并保留编号占位符。主机返回的内容通过参数传入。

[构建与联调](../README.md#构建)介绍本地演示服务、直连、中继和富文本测试。设备测试覆盖用户交互，资源编译后的空格与换行由 [UiResourcesTest](../app/src/androidTest/java/com/kevinzonda/paseo/UiResourcesTest.kt) 校验。
