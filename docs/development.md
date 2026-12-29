# Build and test

[Home](../README.md) · [简体中文](development.zh-CN.md) · [Getting started](getting-started.md)

## Install a debug build

Use JDK 17, Android SDK Platform 37.1 and Build Tools 37.0.0. Install missing packages with the Android Studio SDK Manager. The first Gradle sync needs access to Google Maven, Maven Central and the Gradle distribution service.

Open the repository in Android Studio and run **app** on an Android 14+ device or emulator. To build an APK from the repository root instead, use the Gradle wrapper.

**macOS or Linux**

```sh
./gradlew :app:assembleDebug
```

**Windows PowerShell**

```powershell
.\gradlew.bat :app:assembleDebug
```

Transfer `app/build/outputs/apk/debug/app-debug.apk` to your device and open it to install. With a single device connected and USB debugging enabled, you can also run `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

Debug builds use `com.kevinzonda.paseo.debug`. They can coexist with the release app, `com.kevinzonda.paseo`. Each has its own paired hosts, drafts and cache. [Connect to your computer](getting-started.md#connect-your-phone-or-tablet) after installation.

## Run checks

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug
./gradlew :app:connectedDebugAndroidTest
```

Use `.\gradlew.bat` in PowerShell. The second command needs a connected device or emulator. For interop tests, place the [Paseo](https://github.com/getpaseo/paseo) 0.22.4 checkout next to this repository and install its Node dependencies. The [fixture instructions](development.zh-CN.md#复现集成测试) include PowerShell commands for the local daemon, relay and scripted agents. See the [tablet scrolling benchmark](../macrobenchmark/README.md) for performance tests on physical hardware. Both guides are in Chinese.

## Investigate an ANR

After restarting, open Settings → About → Diagnostics → Crashes. Expand a system exit to inspect available main and RenderThread frames. Exports include these excerpts. Clearing diagnostics hides earlier exits and leaves existing exports untouched.

Opening, refreshing or exporting diagnostics checks the last 32 system exits for this app's main process since the last clear. It checks up to six eligible traces, prioritizing ANRs, and extracts up to 48 frames per thread from the first 512 KiB of each. [Android](https://developer.android.com/reference/android/app/ApplicationExitInfo#getTraceInputStream()) may evict a trace or attach it to a later exit if the process recovered. The displayed reason and time refer to the exit. This view cannot capture a stall in a running process.

## Sign a release

```sh
./gradlew :app:assembleRelease "-PsigningFile=$HOME/.android/paseo-native/signing.properties"
```

The properties file contains `storeFile`, `keyAlias`, `storePassword` and `keyPassword`. Relative keystore paths resolve from the properties file. Keep both files outside the repository and use the same signing key for future updates. Omitting the signing file produces an unsigned release. Archive the matching `app/build/outputs/mapping/release/mapping.txt` privately with each release APK for R8 Retrace.

## Optional push notifications

Offline push is disabled by default. Register the matching application ID in Firebase and configure FCM v1 credentials in your Expo EAS project. Keep service account credentials out of the app, repository and Gradle properties.

Add these client settings to your user-level `~/.gradle/gradle.properties` and rebuild.

| Property | Value |
| --- | --- |
| `PN_FIREBASE_PROJECT_ID` | Firebase project ID |
| `PN_FIREBASE_APP_ID` | Firebase Android app ID |
| `PN_FIREBASE_API_KEY` | Android client key restricted to the package and signing certificate |
| `PN_FIREBASE_SENDER_ID` | Firebase project number |
| `PN_EXPO_PROJECT_ID` | EAS project UUID |

Install on a device with Google Play services, grant notification permission and enable alerts for a trusted host over WSS or the encrypted relay. The host must support revoking tokens, notification preferences and hidden previews. Expo and FCM process device and task identifiers. The notification contains a generic alert and opens the app.
