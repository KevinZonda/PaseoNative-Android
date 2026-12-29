# Privacy policy

Paseo Native for Android · 30 December 2026

KevinZonda maintains this independent client. You choose which computers to connect to. You do not need a KevinZonda account. The client does not automatically upload your chats or crash reports to the maintainer.

## Connections and content

The app exchanges identifiers and authentication data with your Paseo host. Depending on your actions, it sends messages, files, images, approvals, voice audio, terminal input and repository commands. The host manages its own history and may share content with model, speech, plugin and other services you configure. Check their policies before sending sensitive material.

Direct connections use the address you enter. Plain ws:// is unencrypted. Use it only on a trusted, isolated network. With a protected relay connection, the client and host encrypt the session. The relay still sees metadata such as IP addresses, routing identifiers, timing and traffic volume. Protect pairing links and QR codes like passwords.

Opening links, using a Hub or loading remote media can expose your IP address and requested URL to other services. Automatic previews of images outside the workspace and on the web are off by default. Turning them on can fetch images when you read messages. The app may cache downloaded images.

## Local storage and diagnostics

Saved hosts and credentials, device signing keys, text drafts and offline chats use encryption backed by Android Keystore. The message cache targets 64 MiB per host. Encrypted previews have a separate limit of 64 MiB or 256 items. Older entries can be evicted and Android can reclaim previews. Preferences and diagnostic logs use app-private storage. Some local files have no additional encryption.

Local logging is on by default. It records app events, connection and send timings and crash information. Diagnostics can also display Android process exits and include available stack excerpts in reports. In Settings → About → Diagnostics you can turn recording off, clear records or export a report. Clearing hides older exit records in the app. Android’s originals and exported files remain. Review reports before sharing.

## Permissions and notifications

The camera scans codes and takes photos. Media access supports picking attachments and reading codes from images. Microphone access supports dictation and voice sessions. Revoke permissions in Android settings. Opening a downloaded APK requests installation through Android. Only install files you trust.

Notifications and a foreground service can track tasks while you use other apps. Local alerts may appear on your lock screen. Adjust their visibility in Android settings.

Offline push needs a configured build and is opt-in per host. Google Firebase Cloud Messaging (FCM) provides a device token. The app sends it, an installation identifier and app and project identifiers to Expo for an Expo token. It registers that token and your alert preferences with a compatible host over WSS or a protected relay. It requests hidden previews. Push services still process delivery and task identifiers. Unconfigured builds use connected alerts only.

## Removing data

Settings → Offline chats → Clear offline chats clears conversation and preview caches for the active host. Your drafts and connection stay. Opening or syncing chats can refill the cache. Removing the host also deletes its saved connection and drafts on this device. Turn push off while connected first. If the host is offline, an old registration may persist until it expires.

Clear app storage in Android settings to reset local data. Delete downloads and exports separately. Local cleanup does not erase host files, conversations, access grants or third-party records. Manage those on the host or with the provider.

## Contact

For privacy questions, contact KevinZonda at hi{AT}kevinzonda.com. Replace {AT} with @. Keep private data out of public issues. This policy covers the app version that includes it. Other builds may use different services.
