# Getting started

[Home](../README.md) · [简体中文](getting-started.zh-CN.md) · [Build and test](development.md)

## Prepare your computer

Paseo Native connects to a [Paseo daemon](https://github.com/getpaseo/paseo) on the machine that has your repositories and coding agents. If you already use Paseo there, keep that daemon running. For a new CLI installation, run these commands on the computer.

```sh
npm install -g @getpaseo/cli
paseo
```

Check that the coding provider you want to use is installed and signed in on that machine. The Android app targets Paseo 0.22.4. Available models, permissions, subagent details and Git actions depend on the host and provider.

## Connect your phone or tablet

[Build and install the APK](development.md#install-a-debug-build) on Android 14 or later. Open **Connect to host** and choose how to reach your computer.

- **Pair through the relay.** Run `paseo daemon pair --relay` on the computer. Scan the QR code, select a QR image from your gallery or paste the pairing link. Keep the link private as it may contain a one-time invitation or password.
- **Connect directly.** Enter a hostname and port reachable from Android or a full address such as `wss://host/path`. Use an unencrypted `ws://` connection only on a trusted, isolated network. On Android, `localhost` refers to the Android device.

If the connection fails, check that the daemon is running, the address is reachable from the device and the invitation is still valid. You can save multiple hosts and switch between them in the sidebar.

## Start or resume a chat

Open an existing chat from the sidebar to continue it. To start a new one, tap **+**, then the workspace name or **Choose workspace** next to the message box. Select **Browse host folders**, navigate to a project and tap **Use this folder**. The pencil lets you enter a path directly. For Git projects you can also select a branch or worktree.

Choose a provider, model and permission mode before sending the first message. Use `@` to reference a file or `/` for commands. You can add up to six attachments per message. Inline images are limited to 3 MiB each and other files to 16 MiB each.

## Review the work

- Expand a group of tool calls to see commands, results and file edits. Tap the subagent indicator to inspect individual runs. Check the target host, directory and command before approving an action.
- Open **…** for Git, files and terminals. Tap a line in a diff to add a comment, then send feedback across files together. On wide screens you can keep changes open beside the chat.
- Type a complete command in the terminal input or switch to direct input for arrow keys and Ctrl combinations. Commands run on the connected computer.
- Closing a chat tab removes the local shortcut. The conversation stays on the host.

## Work offline

Previously loaded messages, recently opened workspace previews and text drafts are available from the local cache. You can read, search and draft while disconnected. Remote actions such as approvals and terminal commands require a connection. After reconnecting, review your draft and send it manually. Reattach files and reselect any temporary provider if the app process restarted.

**Settings → Offline chats → Clear offline chats** clears cached conversations for the current host and keeps drafts. Removing a host also removes its saved connection and drafts from the device.

Remote images in messages can enter the encrypted preview cache after loading. Automatic image previews are off by default. Enabling them can contact an image server and reveal your IP address as you read a chat. See the [privacy policy](../PRIVACY.md).

The default build receives alerts while connected. Offline push requires [additional configuration](development.md#optional-push-notifications).
