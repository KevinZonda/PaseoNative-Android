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

## GitHub Actions and local publishing

**Fast CI** checks every main push and pull request. A newer run cancels the old run on the same branch or PR. Plain documentation skips Android setup. Policy edits merge the release assets. App changes run unit tests, compile device tests and check core imports and release notices. Only main pushes populate the shared Gradle cache.

Under **Actions → Build APK → Run workflow**, choose Debug for an installable test APK (7 days), or Release for an unsigned bundle (14 days). Lint, emulator tests and artifact upload are independent options. Emulator tests use the Debug app. Each hosted runner may use a different debug signing key. Back up any test data before uninstalling an older debug build.

**Release candidate** runs on a pushed version tag. Signing stays on your computer. Use a trusted checkout with PowerShell, JDK 17, Python 3.10+, Git, GitHub CLI, OpenSSL 3 and Android Build Tools 37.0.0. Sign in with `gh auth login`. Keep the signing configuration described below outside the repository.

1. Once per repository, run `./tools/publish.ps1 -InitMapping` if the Actions variable `MAPPING_CERT` is absent. It stores a public encryption certificate on GitHub. Back up the corresponding private key and certificate in `~/.android/paseo-native/ci-mapping` securely. They protect R8 mappings and are separate from the APK signing key.
2. Commit an increased versionCode, a versionName such as `0.42.0` and a matching `## 0.42.0` section with notes in CHANGELOG.md. Push main. A successful manual Release build from main with lint and upload enabled can be reused for the identical commit while the artifact is available.
3. Tag that commit with `git tag v0.42.0` and `git push origin v0.42.0`. Wait for Release candidate to succeed. If no matching candidate exists, the workflow runs checks and builds the APK. The unsigned APK, notes and encrypted mapping expire after 14 days.
4. Run `./tools/publish.ps1 -Tag v0.42.0` to verify the run, digest, app ID and version, sign locally and archive the result and private mapping under `~/.android/paseo-native/releases`. Add `-Publish` to sign and create a GitHub Release with just the APK and SHA256 file. Tags like `v0.42.0-beta.1` produce prereleases. This command never creates a tag or overwrites an existing release.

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
