# Android 代码导航

应用保留单个 Gradle 模块 `:app`。在 [源码目录](../app/src/main/java/com/kevinzonda/paseo) 中，Android 组件入口、语言选择、[PaseoModel](../app/src/main/java/com/kevinzonda/paseo/PaseoModel.kt) 和跨主机缓存协调器留在根包。页面入口从共享 ViewModel 读取状态，子组件按需接收数据和操作。控制器与 ViewModel 的生命周期一致，连接和草稿各按自己的标识隔离。

协议字段、传输、缓存格式和偏好选项放在 `core`，涉及当前页面、权限复核、草稿或操作反馈的流程放在相应功能中。例如 [FileSave](../app/src/main/java/com/kevinzonda/paseo/feature/files/FileSave.kt) 确认工作区和草稿归属，再由 [FileApi](../app/src/main/java/com/kevinzonda/paseo/core/protocol/FileApi.kt) 编码版本条件并解析冲突。[GitWrites](../app/src/main/java/com/kevinzonda/paseo/feature/git/GitWrites.kt) 在提交前重新核对分支、权限和文件状态。运行 `./gradlew :app:checkCoreImports` 可以检查核心包是否直接导入功能、导航、界面组件或 ViewModel。此检查也包含在 `:app:check` 中。

## 从用户操作找到代码

| 操作 | 代码位置 | 关键行为 |
| --- | --- | --- |
| 连接、重试、切换地址 | [HostConnectionManager](../app/src/main/java/com/kevinzonda/paseo/feature/host/HostConnectionManager.kt)、[HostSession](../app/src/main/java/com/kevinzonda/paseo/feature/host/HostSession.kt) | 每个配对有独立连接。修改名称复用原连接。换地址时先验证候选连接，首轮目录同步成功才替换原连接。 |
| 刷新目录 | [DirectorySync](../app/src/main/java/com/kevinzonda/paseo/feature/host/DirectorySync.kt) | 分页拉取期间暂存事件，完成后核对连接与请求序号，再回放事件。 |
| 打开和退出聊天 | [NavigationController](../app/src/main/java/com/kevinzonda/paseo/navigation/NavigationController.kt)、[TimelineController](../app/src/main/java/com/kevinzonda/paseo/feature/chat/TimelineController.kt) | 返回动画期间保留当前聊天。最后一个聊天视图卸载后才清理选中项并释放订阅。 |
| 读取历史、恢复位置 | [CacheCoordinator](../app/src/main/java/com/kevinzonda/paseo/CacheCoordinator.kt)、[History](../app/src/main/java/com/kevinzonda/paseo/core/storage/History.kt)、[ChatScrollController](../app/src/main/java/com/kevinzonda/paseo/feature/chat/ChatScrollController.kt) | 缓存按主机、工作区和会话区分。主机切换或清空缓存后，旧回调不能更新新目录。 |
| 侧栏搜索、折叠和长按 | [NavigationSearch](../app/src/main/java/com/kevinzonda/paseo/navigation/NavigationSearch.kt)、[NavigationProjects](../app/src/main/java/com/kevinzonda/paseo/navigation/NavigationProjects.kt)、[NavigationMenu](../app/src/main/java/com/kevinzonda/paseo/navigation/NavigationMenu.kt) | 搜索结果和浏览列表分别保存滚动位置。菜单按目标 ID 从最新目录查找工作区或会话。 |
| 选择和编辑图片 | [PickerSelection](../app/src/main/java/com/kevinzonda/paseo/feature/composer/PickerSelection.kt)、[PickerSources](../app/src/main/java/com/kevinzonda/paseo/feature/composer/PickerSources.kt)、[PickerImport](../app/src/main/java/com/kevinzonda/paseo/feature/composer/PickerImport.kt) | 选择顺序与显式取消记录分开保存。权限、拍照和系统选择器由来源组件处理，同一弹窗同时只运行一次导入。 |
| 渲染消息和审批 | [ChatTranscript](../app/src/main/java/com/kevinzonda/paseo/feature/chat/ChatTranscript.kt)、[ChatApproval](../app/src/main/java/com/kevinzonda/paseo/feature/chat/ChatApproval.kt) | 消息按轮分组后合并本地图片回执。审批卡片与核对弹窗共用回答草稿。 |
| 新建和继续对话 | [DraftController](../app/src/main/java/com/kevinzonda/paseo/feature/composer/DraftController.kt)、[ConversationComposer](../app/src/main/java/com/kevinzonda/paseo/feature/composer/ConversationComposer.kt)、[ComposerSubmission](../app/src/main/java/com/kevinzonda/paseo/feature/composer/ComposerSubmission.kt) | 两条路径都在提交时记录文本和附件。新建走创建请求，普通对话由 [MessageSender](../app/src/main/java/com/kevinzonda/paseo/feature/composer/MessageSender.kt) 处理发送回执。 |
| 队列、审批和停止任务 | [ConversationController](../app/src/main/java/com/kevinzonda/paseo/feature/chat/ConversationController.kt) | 按会话保存队列草稿，审批与停止请求核对主机、会话和连接。 |
| 外观、通用控件和动效 | [AppearanceSettings](../app/src/main/java/com/kevinzonda/paseo/core/preference/AppearanceSettings.kt)、[design](../app/src/main/java/com/kevinzonda/paseo/design) | 外观偏好和 Compose 组件分开管理。包含业务数据的公共页面框架放在 ui 包。 |

## 追踪协议

从[协议覆盖清单](protocol.md)按消息名查找入口。[core/network](../app/src/main/java/com/kevinzonda/paseo/core/network) 处理连接、帧传输和请求关联。[core/protocol](../app/src/main/java/com/kevinzonda/paseo/core/protocol) 提供面向操作的接口。需要处理订阅、重试或回执的流程由对应控制器管理。部分底层接口保留 JSON，便于兼容旧主机和可选字段。

例如，聊天查找从 [TimelineSearch](../app/src/main/java/com/kevinzonda/paseo/feature/chat/TimelineSearch.kt) 进入 [TimelineApi](../app/src/main/java/com/kevinzonda/paseo/core/protocol/TimelineApi.kt)。空查询请求提示列表，有文字时请求匹配位置。翻页时 [TimelineController](../app/src/main/java/com/kevinzonda/paseo/feature/chat/TimelineController.kt) 复用当前会话的游标与时间线版本。

## 启动配置

[baselineProfiles](../app/src/main/baselineProfiles) 来自 Android 36.1 模拟器上未配对用户冷启动到欢迎页的 ART 记录。更新时使用干净的测试设备安装 Debug 包，冷启动 MainActivity，等首屏稳定后运行以下命令。

```sh
adb shell am broadcast -a androidx.profileinstaller.action.SAVE_PROFILE -n com.kevinzonda.paseo.debug/androidx.profileinstaller.ProfileInstallReceiver
adb shell pm dump-profiles --dump-classes-and-methods com.kevinzonda.paseo.debug
adb shell cat /data/misc/profman/com.kevinzonda.paseo.debug-primary.prof.txt
```

在 `baseline-prof.txt` 中保留本应用带启动标志 S 的方法和对应的类规则，排除构建生成的 R、BuildConfig 及含 `$` 的合成或嵌套名称。`startup-prof.txt` 只保留对应的类规则，用于 DEX 布局。构建 Release 后检查 APK 中的 `assets/dexopt/baseline.prof` 和 `baseline.profm`。

## 修改文案

英文资源位于 [values/strings.xml](../app/src/main/res/values/strings.xml)，中文资源位于 [values-zh/strings.xml](../app/src/main/res/values-zh/strings.xml)。两边使用相同的 `ui_` 资源名，构建时自动生成资源索引。现有 `ui()` 调用仍以中文模板查找译文，修改中文模板时同步更新调用点，并保留编号占位符。主机返回的内容通过参数传入。

[构建与联调](development.zh-CN.md#构建)介绍本地演示服务、直连、中继和富文本测试。设备测试覆盖用户交互，资源编译后的空格与换行由 [UiResourcesTest](../app/src/androidTest/java/com/kevinzonda/paseo/UiResourcesTest.kt) 校验。
