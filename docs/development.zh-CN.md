# 构建与联调

[首页](../README.zh-CN.md) · [English](development.md) · [代码导航](architecture.md)

界面使用 Kotlin、Jetpack Compose Foundation 和 [COUI-Kit](https://github.com/ItosEO/COUI-Kit)。终端和按需加载的 Mermaid 图表使用 WebView 和随包提供的脚本。应用不需要 Metro 或 React Native。智能体、工作区、终端进程都运行在用户自己的 [Paseo 主机](https://github.com/getpaseo/paseo) 上。

面向 Android 14 及以上的非官方 Paseo 客户端。应用名为 **Paseo Native**，正式包名为 `com.kevinzonda.paseo`，调试包带 `.debug` 后缀，可以并行安装。两者的连接和草稿相互独立。

当前版本为 **0.42.0**，对照 Paseo 0.22.4 开发。签名一致的旧版可以直接覆盖升级。

## 构建

准备 JDK 17、Android SDK 平台 37.1 和 Build Tools 37.0.0。使用 Android Studio 的 SDK Manager 安装缺失的包。首次构建需要访问 Google Maven、Maven Central 和 Gradle 分发站。

用 Android Studio 打开仓库根目录，在 Android 14 或以上版本的设备上运行 **app**。也可以在仓库根目录用命令行构建 APK。

**Windows PowerShell**

```powershell
.\gradlew.bat :app:assembleDebug
```

**macOS 或 Linux**

```sh
./gradlew :app:assembleDebug
```

把 `app/build/outputs/apk/debug/app-debug.apk` 传到设备上，打开安装。只连接了一台已开启 USB 调试的设备时，也可以运行 `adb install -r app/build/outputs/apk/debug/app-debug.apk`。安装后按[使用指南](getting-started.zh-CN.md)连接主机。

### GitHub Actions 与发布

**Fast CI** 在 main 推送或 PR 更新时运行，同一分支或 PR 只保留最新一次检查。普通文档跳过 Android 环境，内置政策文档会验证正式包资源合并。应用代码改动会跑单测、编译设备测试、检查核心层依赖及正式包授权清单。只有 main 推送会写入共享 Gradle 缓存。

在 **Actions → Build APK → Run workflow** 选择 Debug 可下载测试安装包（保留 7 天），选择 Release 可下载未签名产物（保留 14 天）。可单独开关 Lint、模拟器测试和产物上传。模拟器测试运行 Debug 版。不同构建机的调试签名可能不同，卸载旧调试版前请备份需要的测试数据。

**Release candidate** 由版本标签触发。本机归档和签名需要 PowerShell、JDK 17、Python 3.10 以上、Git、GitHub CLI、OpenSSL 3 和 Android Build Tools 37.0.0。请在可信的代码目录用 `gh auth login` 登录，按下文将签名配置保存在仓库外。

1. 首次配置时，如果仓库尚无 Actions 变量 `MAPPING_CERT`，运行 `.\tools\publish.ps1 -InitMapping`。GitHub 仅保存公开加密证书。请妥善备份 `~/.android/paseo-native/ci-mapping` 里的私钥和证书。它们只用于保护 R8 映射文件，与 APK 签名密钥分开。
2. 递增 versionCode，修改 versionName，例如 `0.42.0`，在 CHANGELOG.md 增加对应的 `## 0.42.0` 小节及更新内容，提交并推送到 main。若已在 main 手动构建 Release，并启用 Lint 和产物上传，标签指向同一提交时可复用有效期内的成功产物。
3. 核对目标提交后执行 `git tag v0.42.0` 和 `git push origin v0.42.0`。本仓库仅允许管理员创建 `v*` 标签，保护规则禁止移动或删除标签。没有可复用产物时会自动检查并构建。
4. 启用云端签名时，打开 **Actions → Release candidate → Review deployments**，核对标签、提交、工作流改动和构建产物后批准 **production**。批准后会自动签名，发布 APK 和 SHA256 文件。形如 `v0.42.0-beta.1` 的标签会发布为预览版。
5. **在 14 天内**运行 `.\tools\publish.ps1 -Tag v0.42.0 -ArchiveOnly` 核验未签名产物，在本机解密 R8 映射并归档到 `~/.android/paseo-native/releases`。请勿公开该目录。

若需本机签名，请在推送标签前将仓库变量 `ANDROID_CLOUD_SIGNING` 设为 `false`。工作流成功后运行 `.\tools\publish.ps1 -Tag v0.42.0` 签名并归档。加上 `-Publish` 会创建 GitHub Release。脚本不会创建标签或覆盖已有发布。

#### 云端签名配置

按上文保护 `v*` 标签。将 **production** 环境的部署来源限制为匹配的标签，指定一位用户为必审人，关闭管理员绕过审批。将环境变量 `ANDROID_SIGNING_REVIEWER_ID` 设为该用户的 GitHub 数字 ID（运行 `gh api users/用户名 --jq .id` 获取）。审批人可以批准自己触发的发布。请拒绝来源不明的部署请求。

在该环境的 **Secrets** 中保存 `ANDROID_KEYSTORE_BASE64`（仅含一把签名密钥的密钥库）、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS` 和 `ANDROID_KEY_PASSWORD`。将环境变量 `ANDROID_SIGNING_CERT_SHA256` 设为已有正式 APK 的证书指纹（64 位小写十六进制）。妥善保留离线备份，最后将仓库变量 `ANDROID_CLOUD_SIGNING` 设为 `true`。如果无法启用环境保护，请使用本机签名。

### 本地检查和正式构建

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug
```

正式构建启用 R8 和资源压缩。签名配置从项目外部显式传入，省略参数只会产生未签名的正式包。

```powershell
.\gradlew.bat :app:assembleRelease "-PsigningFile=$env:USERPROFILE/.android/paseo-native/signing.properties"
```

`signing.properties` 需要包含 `storeFile`、`keyAlias`、`storePassword`、`keyPassword`。密钥库路径相对于该配置文件。自行创建签名时请将密钥库和配置一起保存在安全位置，后续覆盖升级必须沿用原签名。发布后将 `app/build/outputs/mapping/release/mapping.txt` 与对应 APK 一起私下保存，供 R8 Retrace 还原异常堆栈。

### 可选的离线推送

默认关闭。请在自己的 Firebase 项目中注册对应的 Android 包名（调试包带 `.debug` 后缀），在 Expo EAS 项目中配置匹配的 FCM v1 凭据。服务账号密钥不得放入仓库、客户端或 Gradle 属性。以下均为客户端配置，可在用户级 `~/.gradle/gradle.properties` 中填写。

| 属性 | 含义 |
| --- | --- |
| `PN_FIREBASE_PROJECT_ID` | Firebase 项目 ID |
| `PN_FIREBASE_APP_ID` | Firebase Android 应用 ID |
| `PN_FIREBASE_API_KEY` | Android 客户端 API 密钥，请限制包名和签名证书 |
| `PN_FIREBASE_SENDER_ID` | Firebase 项目编号 |
| `PN_EXPO_PROJECT_ID` | 对应的 EAS 项目 UUID |

重新构建并安装到具备 Google Play 服务的设备。授予通知权限，选择使用 WSS 或加密中继的可信主机，在「设置 → 会话提醒」中按主机启用。主机须支持令牌撤销、提醒偏好和隐藏预览。客户端通过 Expo 将 FCM 令牌换为 Expo 令牌后向主机注册。Expo 和 FCM 会处理设备及任务标识。推送只显示通用提醒，点击只打开应用。

保持连接时每日续期。关闭后本地立即停止展示，连接条件允许时向主机撤销注册。离线移除主机后，旧注册最多保留 48 小时。

## 排查应用无响应

重新打开应用后，在「设置 → 关于 → 诊断 → 崩溃」查看系统进程退出记录。带展开箭头的条目可查看主线程和 RenderThread 的堆栈节选。导出诊断报告时会包含这些节选。清除诊断记录会隐藏此前的系统退出记录，已导出的文件仍会保留。

只在打开、刷新或导出诊断时读取系统记录。从最近 32 条退出记录中筛选清除后的本应用主进程，优先尝试读取 ANR，最多检查 6 份文本堆栈，每份仅读取开头 512 KiB，每个线程最多 48 帧。Android 可能已回收堆栈。若进程在无响应后恢复，[系统](https://developer.android.com/reference/android/app/ApplicationExitInfo#getTraceInputStream()) 可能把堆栈附在后续退出记录上，显示的退出原因和时间仍以实际退出为准。进程尚未退出时，此页面不能实时捕获卡顿。

## 复现集成测试

在连接 Android 设备或模拟器后，可运行 `./gradlew :app:connectedDebugAndroidTest`，覆盖聊天展开、文本选择和配对码识别。图片测试使用生成的 JPEG，无需访问真实相册。

默认只执行本地测试。另有多项互通测试需要与本项目同级的 Paseo 0.22.4 源码和已安装的 Node 依赖。分别在两个 PowerShell 窗口运行以下脚本，每个窗口从本项目根目录开始。

```powershell
Set-Location ../paseo
$env:PN_DEMO="1"
node --import tsx ../PaseoNative-Android/tools/fixture.mts
```

```powershell
Set-Location ../paseo
node --import tsx ../PaseoNative-Android/tools/relay-fixture.mts
```

等待两个服务就绪后，在本项目根目录执行下列命令。

```powershell
$env:PN_DEMO="1"
$env:PN_FIXTURE="1"
$env:PN_RELAY="1"
.\gradlew.bat :app:testDebugUnitTest
```

这两个进程在回环地址上使用 7864 和 7865 端口。只针对脚本创建的临时目录运行测试。第一项测试会验证历史分页与增量恢复、新建临时文件、检查写入冲突、上传附件、创建并归档测试会话，还会查询脚本、计划和插件。第二项用上游安全通道实现验证签名和分片回传。第三项使用演示进程中的脚本模型、子代理与模拟账号数据，验证多项目、子代理历史、实时更新、上下文和账号额度的请求隔离。它不访问用户的服务或模型账号。省略两处 PN_DEMO 即可跳过第三项。

如需并行运行多套演示，可以在对应服务和测试窗口设置相同的 PN_PORT 和 PN_RELAY_PORT。手工测试时可用 `adb -s <设备编号> reverse tcp:7864 tcp:7864` 再连接 `127.0.0.1:7864`。测试结束按 Ctrl+C 停止两个进程。

### 可选富文本演示和联调测试

在直接连接演示主机和测试的两个窗口中都设置 `$env:PN_RICH="1"`，沿用上面的 PN_FIXTURE 和 PN_PORT 设置。演示主机还需要命令行可用的 FFmpeg，含 libx264 编码器。脚本仅在临时工作区生成图像、音视频、单页 PDF 和源文件。测试会重新载入序列化历史，将消息分派给解析器，验证行号及主机文件字节。未启用此选项时无需 FFmpeg。

### 模拟器语言与配对检查

在装好 APK 的专用测试模拟器上运行。脚本会停止对应应用，先用英文冷启动模拟配对确认页，切到中文后核对同一请求，取消并再次从外部打开，最后恢复原语言设置。它只使用测试邀请，不会确认连接。请按实际模拟器编号替换示例值。调试包请将 `release` 改成 `debug`。

```powershell
Set-Location ../paseo
node --import tsx ../PaseoNative-Android/tools/locale-smoke.mts emulator-5554 release
```
