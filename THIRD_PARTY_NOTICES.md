# Third-party notices

The MIT license covers the original Zuwwiks Downloader code, including that code in the `v0.3.5` source archive. Third-party components retain their own licenses. Copyright notices and license texts in the Python wheels are preserved in the packages.

## Desktop and Android runtimes

| Component | License | Source and notices |
| --- | --- | --- |
| Qt and Qt Quick | LGPL-3.0 or applicable GPL alternatives, depending on the module | [Qt license terms](https://www.qt.io/development/open-source-lgpl-obligations) · [Qt 6.11.1 source for the v0.3.5 portable archive](https://download.qt.io/archive/qt/6.11/6.11.1/single/) · [Gentoo Qt packaging](https://gitweb.gentoo.org/repo/gentoo.git/tree/dev-qt) |
| FFmpeg and ffprobe in the portable Linux archive | GPL-3.0-or-later for the bundled GPL build | [FFmpeg source revision](https://github.com/FFmpeg/FFmpeg/tree/19653953bc) · [Build and license files](https://github.com/yt-dlp/FFmpeg-Builds/releases/tag/autobuild-2026-12-25-19-54) |
| FFmpeg and Python runtime packages for Android | The Maven artifacts declare GPL-3.0. Bundled FFmpeg reports GPL-3.0-or-later. Each runtime component retains its upstream license. | [Android runtime project](https://github.com/yausername/youtubedl-android) · [FFmpeg artifact](https://repo.maven.apache.org/maven2/io/github/junkfood02/youtubedl-android/ffmpeg/0.18.1/ffmpeg-0.18.1.pom) · [Python runtime artifact](https://repo.maven.apache.org/maven2/io/github/junkfood02/youtubedl-android/library/0.18.1/library-0.18.1.pom) · [FFmpeg 7.1 source series](https://github.com/FFmpeg/FFmpeg/tree/release/7.1) |
| Optional Linux FFmpeg and ffprobe download | GPL-3.0-or-later for the static build | [Static build 9.1-1 and build recipes](https://github.com/wader/static-ffmpeg/tree/9.1-1) |
| CPython | PSF-2.0 and the licenses listed in the Python distribution | [Python license](https://docs.python.org/3/license.html) · [Portable CPython build](https://github.com/astral-sh/python-build-standalone/releases/tag/20261215) |
| QuickJS and QuickJS-NG | MIT | [QuickJS](https://bellard.org/quickjs/) · [QuickJS-NG v0.18.0 license](https://github.com/quickjs-ng/quickjs/blob/v0.18.0/LICENSE) |
| libwebp and libsharpyuv on Android | BSD-3-Clause | [libwebp v1.6.0 source and license](https://github.com/webmproject/libwebp/tree/v1.6.0) · [Termux package recipes](https://github.com/termux/termux-packages/tree/master/packages/libwebp) |
| Kotlin, Kotlin Coroutines, AndroidX and Jetpack Compose | Apache-2.0 | [Kotlin](https://github.com/JetBrains/kotlin) · [Kotlin Coroutines](https://github.com/Kotlin/kotlinx.coroutines) · [AndroidX and Compose](https://github.com/androidx/androidx) |
| Google Material Symbols | Apache-2.0 | [Bundled license text](https://github.com/zuwwik/Zuwwiks-Downloader/blob/v0.3.5/assets/material-symbols-license.txt) |

The portable archive carries Qt libraries. Standard Linux archives use the installed Qt runtime. Android packages carry the native FFmpeg runtime and the Termux WebP copyright notice in `assets/runtime/ffmpeg.zip`.

## Python packages

| Package | License |
| --- | --- |
| yt-dlp | Unlicense |
| yt-dlp-ejs | Unlicense, MIT and ISC |
| gallery-dl | GPL-2.0-only |
| Mutagen | GPL-2.0-or-later |
| Requests | Apache-2.0 |
| urllib3 and charset-normalizer | MIT |
| idna | BSD-3-Clause |
| certifi | MPL-2.0 |

The [wheel manifest](https://github.com/zuwwik/Zuwwiks-Downloader/blob/v0.3.5/engines/wheels.json) records the exact package versions and upstream downloads.

## Rust dependencies and build tools

SQLite is in the public domain and its Rust binding, rusqlite, is MIT. The [Cargo lockfile](https://github.com/zuwwik/Zuwwiks-Downloader/blob/v0.3.5/Cargo.lock) records the exact Rust dependencies. Their licenses are declared in their crate manifests, including MIT or Apache-2.0 for Serde, ureq and material-colors, and Apache-2.0 and ISC for ring. The Gradle wrapper is Apache-2.0. [SQLite copyright](https://www.sqlite.org/copyright.html) · [Gradle source and license](https://github.com/gradle/gradle)
