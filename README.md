<p align="center">
  <img src="docs/logo.svg" width="84" alt="Paseo Native">
</p>

<h1 align="center">Paseo Native</h1>

<p align="center">
  <strong>Pick up a coding session on your Android phone or tablet.</strong><br>
  An unofficial <a href="https://github.com/getpaseo/paseo">Paseo</a> client for Android 14 and up.
</p>

<p align="center">
  <strong>English</strong> · <a href="README.zh-CN.md">简体中文</a>
</p>

<p align="center">
  <a href="#get-started">Get started</a> ·
  <a href="https://github.com/PaseoWork/PaseoNative-Android/releases/latest">Download APK</a> ·
  <a href="CHANGELOG.md">Changelog</a>
</p>

<p align="center">
  <img src="docs/screenshots/en-chat-dark.png" width="22%" alt="Phone showing offline search test results in the Fieldnotes chat">
  <img src="docs/screenshots/en-tablet.png" width="75%" alt="Tablet showing the same chat alongside the Fieldnotes workspace and a Kotlin diff">
</p>

Your agents, repositories and terminals run on your computer. Open the same session on Android to answer a question, approve a command or review a patch. On a tablet, keep the project list, conversation and diff open side by side.

## Get started

1. **Install the app.** Download the `.apk` file under **Assets** on the [latest release](https://github.com/PaseoWork/PaseoNative-Android/releases/latest) and open it on a device running Android 14 or later.
2. **Pair your computer.** With [Paseo](https://github.com/getpaseo/paseo) running and a coding provider configured, run `paseo daemon pair --relay` on your computer. In **Connect to host**, scan the QR code or paste the private pairing link. You can also connect directly over your network.
3. **Open a project.** Resume a conversation from the sidebar or tap **+** to choose a folder on the host and start a chat.

The [setup guide](docs/getting-started.md) covers installing the daemon, direct connections and working offline. This client targets Paseo 0.22.4. Available actions depend on your host and provider.

## Follow the work from your phone

<p align="center">
  <img src="docs/screenshots/en-sidebar.png" width="32%" alt="Project sidebar with a chat awaiting approval">
  <img src="docs/screenshots/en-chat.png" width="32%" alt="Chat with a tool summary and a table of test results">
  <img src="docs/screenshots/en-agents.png" width="32%" alt="Four subagents with running and completed tasks">
</p>

- **Find the task that needs you.** Search across hosts and projects, filter for pending approvals and switch between conversations.
- **Inspect a reply.** Expand tool calls to see commands and edits, copy a table or code block, then queue a follow-up while the agent works.
- **Check on subagents.** See which tasks finished and open an individual run to read its history.

## Review a patch before you reply

<p align="center">
  <img src="docs/screenshots/en-files.png" width="32%" alt="File browser at the root of the Fieldnotes project">
  <img src="docs/screenshots/en-git.png" width="32%" alt="Git diff showing a local search before the network request">
  <img src="docs/screenshots/en-term.png" width="32%" alt="Host terminal showing git status and a color diff">
</p>

- **Files.** Browse the workspace, preview images and documents, or make a small edit on the host.
- **Git.** Compare against a base branch, leave line comments across files and send them together to the agent.
- **Terminal.** Run a test or check `git status` in the same working directory. Switch to direct input for interactive programs.

**Lost your connection?** Search cached messages and keep writing. Text drafts stay on the device until you send them after reconnecting.

<sub>Captured in the Android app with the sample Fieldnotes project and scripted agent responses.</sub>

## Project notes

Built with Kotlin, Jetpack Compose and [COUI-Kit](https://github.com/ItosEO/COUI-Kit). The interface supports English and Simplified Chinese, with light and dark themes and adjustable glass effects.

[Build and test](docs/development.md) · [Architecture (中文)](docs/architecture.md) · [Protocol coverage (中文)](docs/protocol.md) · [Tablet benchmarks (中文)](macrobenchmark/README.md)

## License

[Privacy policy](PRIVACY.md) · [Use and risks](TERMS.md) · [Report a security issue privately](SECURITY.md)

Paseo Native’s original code is licensed under the [Apache License, Version 2.0](LICENSE). See [NOTICE](NOTICE) for attribution. Third-party components retain their [respective licenses](app/src/main/assets/NOTICE.txt).

Open **Settings → About** to read these documents and the [dependency notices](THIRD_PARTY_NOTICES.md) offline.
