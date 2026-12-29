# Security policy

## Report privately

If GitHub shows “Report a vulnerability” under the repository’s Security tab, use it. Otherwise email the maintainer at hi{AT}kevinzonda.com (replace {AT} with @) with the subject “Paseo Native security”. You can verify this contact on https://github.com/KevinZonda. Do not put security details in public issues or pull requests.

Include the app version or commit, Android and daemon versions, connection type, impact and minimal reproduction steps using a test host. Remove pairing URLs, QR codes, credentials, tokens, private file paths and conversations. Check screenshots and exported reports before sending them. Start with a short description if you need a secure way to share more.

## Scope and updates

Reports about the Android client are welcome, especially pairing, access to host content, local storage, notifications and file previews. Include whether the issue still affects the latest release or main if you know. No support window is promised for older builds. For a problem confined to the daemon or another service, use that project’s private reporting channel.

## If a pairing secret leaks

Revoke the affected device or invitation on the host, rotate exposed credentials and review host activity. Removing a host locally alone cannot revoke access on another device.
