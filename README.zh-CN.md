<p align="center">
  <img src="docs/logo.svg" width="84" alt="Paseo Native">
</p>

<h1 align="center">Paseo Native</h1>

<p align="center">
  <strong>在手机和平板上继续电脑里的编程会话。</strong><br>
  适用于 Android 14 及以上版本的非官方 <a href="https://github.com/getpaseo/paseo">Paseo</a> 客户端。
</p>

<p align="center">
  <a href="README.md">English</a> · <strong>简体中文</strong>
</p>

<p align="center">
  <a href="#快速开始">快速开始</a> ·
  <a href="https://github.com/PaseoWork/PaseoNative-Android/releases/latest">下载 APK</a> ·
  <a href="CHANGELOG.md">更新记录</a>
</p>

<p align="center">
  <img src="docs/screenshots/zh-chat-dark.png" width="22%" alt="手机上查看 Fieldnotes 会话中的离线搜索测试结果">
  <img src="docs/screenshots/zh-tablet.png" width="75%" alt="平板三栏并排展示 Fieldnotes 工作区、同一会话和 Kotlin 代码差异">
</p>

智能体、代码仓库和终端都留在你的电脑上。离开工位后，打开手机就能接着回答问题、审批命令、审阅代码。平板横屏时，项目列表、会话和代码差异可以并排显示。

## 快速开始

1. **安装应用。** 在[最新正式版](https://github.com/PaseoWork/PaseoNative-Android/releases/latest)页面的 **Assets** 下下载 `.apk` 文件，在 Android 14 或更高版本的设备上打开并安装。
2. **连接电脑。** 在电脑上启动 [Paseo](https://github.com/getpaseo/paseo)，配置好模型提供方，运行 `paseo daemon pair --relay`。在手机上点「连接主机」，扫码或粘贴配对链接。请妥善保管链接。局域网内也可以直连。
3. **打开项目。** 从侧栏继续已有会话，或点「+」选择主机上的项目目录，发出第一条消息。

[使用指南](docs/getting-started.zh-CN.md)介绍了主机配置、目录选择和离线使用方法。本客户端对照 Paseo 0.22.4 开发，具体操作取决于主机权限和模型提供方。

## 在手机上跟进任务

<p align="center">
  <img src="docs/screenshots/zh-sidebar.png" width="32%" alt="侧栏按项目展示会话和待审批任务">
  <img src="docs/screenshots/zh-chat.png" width="32%" alt="离线搜索会话中的工具调用摘要和测试结果表格">
  <img src="docs/screenshots/zh-agents.png" width="32%" alt="四个子代理各自的任务和执行状态">
</p>

- **找到需要你处理的会话。** 跨主机搜索项目和会话，筛选待审批的任务，在不同会话间切换。
- **查看执行过程。** 展开工具调用，检查命令和文件改动，复制表格或代码。智能体还在运行时，也可以把下一条消息放进队列。
- **跟进子代理。** 看哪些任务已经完成，点进任意一项，单独查看它的执行记录。

## 看完改动，再给反馈

<p align="center">
  <img src="docs/screenshots/zh-files.png" width="32%" alt="浏览 Fieldnotes 项目目录">
  <img src="docs/screenshots/zh-git.png" width="32%" alt="Git 差异显示联网请求前新增的本地搜索逻辑">
  <img src="docs/screenshots/zh-term.png" width="32%" alt="在主机终端查看 Git 状态和彩色差异">
</p>

- **文件。** 浏览工作区，预览图片和文档，也可以直接在主机上修改文件。
- **Git。** 对照基准分支检查差异，在多个文件中逐行评论，再把意见一起发给智能体。
- **终端。** 在同一工作目录里跑测试、查 `git status`。使用交互式程序时，可以切到直连模式逐键输入。

**临时断网也能继续写。** 已缓存的消息仍可搜索和阅读，文字草稿保存在设备上，重连后由你确认发送。

<sub>截图来自 Android 应用，使用 Fieldnotes 示例项目和预设的智能体回复。</sub>

## 项目资料

界面使用 Kotlin、Jetpack Compose 和 [COUI-Kit](https://github.com/ItosEO/COUI-Kit) 构建，支持简体中文和英语，可切换深浅主题并调整玻璃效果。

[构建与联调](docs/development.zh-CN.md) · [代码导航](docs/architecture.md) · [协议覆盖](docs/protocol.md) · [平板性能测试](macrobenchmark/README.md)

## 开源许可

[隐私政策](PRIVACY.zh-CN.md) · [使用与风险说明](TERMS.zh-CN.md) · [私下报告安全问题](SECURITY.zh-CN.md)

Paseo Native 的原创代码采用 [Apache License 2.0](LICENSE)，版权与署名信息见 [NOTICE](NOTICE)。第三方组件沿用[各自的许可证](app/src/main/assets/NOTICE.txt)。

在「设置 → 关于」中可离线阅读上述文档和[第三方声明](THIRD_PARTY_NOTICES.md)。
