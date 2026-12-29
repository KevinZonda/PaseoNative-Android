# Third-party notices

Paseo Native is an independent Android client. Its [Apache-2.0 license](LICENSE) covers the original code. Third-party code, artwork and fonts retain their own terms. See [NOTICE](NOTICE) for the adapted Paseo provider icons.

## Release dependencies

The [runtime inventory](app/src/main/assets/notices/runtime.txt) groups the resolved artifacts by their declared licenses. It includes dependencies of dependencies and the local AndroidMath AAR. Shrinking may remove unused code. This list describes the release inputs, independent of which optional features a user enables.

Run `:app:checkReleaseNotices` after changing dependencies. Review the added or changed artifacts, their POMs and parent POMs, embedded notices and native components before updating the inventory. This task compares coordinates. It cannot verify license compatibility or detect changes to a file with the same name.

| Component | Terms and credits |
| --- | --- |
| AndroidX, Compose, Kotlin, Coil, OkHttp, ZXing, ZXing-C++, Tink and other Apache components | [Apache-2.0](LICENSE), with additional notices below |
| COUI-Kit 17.0.2 | [MPL-2.0](app/src/main/assets/MPL-2.0.txt) · [unmodified library source](https://repo.maven.apache.org/maven2/io/github/itoseo/coui/17.0.2/coui-17.0.2-sources.jar) · [Skia](app/src/main/assets/notices/skia.txt) |
| OkHttp Public Suffix List | [MPL-2.0 source and notice](app/src/main/assets/notices/public-suffix.txt) |
| CameraX image processing and DataStore | BSD-3-Clause for [libyuv](app/src/main/assets/notices/libyuv.txt) and [Protobuf](app/src/main/assets/notices/protobuf.txt) |
| Google Play services and Firebase | Seven artifacts in the inventory declare the [Android SDK License](https://developer.android.com/studio/terms). The other Firebase entries declare Apache-2.0. The build also collects embedded third-party notices from SDK AARs. |
| Jakarta Inject and Checker Framework qualifiers | [Jakarta notice](app/src/main/assets/notices/jakarta-inject.txt) · [Checker MIT license](app/src/main/assets/notices/checker-qual.txt) |
| Noise-Java and jsoup | [Noise-Java MIT](app/src/main/assets/noise-java-LICENSE) · [jsoup MIT](app/src/main/assets/rich-math/LICENSE-jsoup.txt) |

## Bundled assets and native code

- [Terminal and icons](app/src/main/assets/NOTICE.txt) include [xterm.js](app/src/main/assets/xterm-LICENSE), [addon-fit](app/src/main/assets/addon-fit-LICENSE), [Lucide](app/src/main/assets/lucide-LICENSE.txt) and provider glyphs.
- [Rich content](app/src/main/assets/rich-math/NOTICE.txt) includes [Mermaid](app/src/main/assets/rich-math/LICENSE-Mermaid.txt) and its [embedded credits](app/src/main/assets/notices/mermaid.txt), copied from the header of the bundled JS file.
- The [AndroidMath v1.1.0 archive](app/libs/AndroidMath-v1.1.0.aar) includes [AndroidMath](app/src/main/assets/rich-math/LICENSE-AndroidMath.txt), [FreeType](app/src/main/assets/rich-math/LICENSE-FreeType.txt), the [LLVM runtime](app/src/main/assets/rich-math/LICENSE-libcxx.txt) and math fonts. Its assets/fonts directory contains the GUST Font License, Latin Modern and TeX Gyre credits and the OFL for the STIX-derived XITS font.

In the app, open **Settings → About → Third-party notices** to read the inventory, SDK notices and bundled license files offline. The original license texts are preserved in their published languages.
