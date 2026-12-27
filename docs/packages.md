# Packages

## Linux

Install Rust, CMake, Ninja, curl, Qt 6.8+ with the QML modules and Python 3.11+. Use Node.js where QuickJS is unavailable. Run `./tools/build-desktop.sh` and `./tools/package-linux.sh`. The archive name records the architecture and libc.

The app uses the system FFmpeg and ffprobe. When a job needs a missing tool or encoder, amd64 and aarch64 builds can cache a checksum-verified, statically linked release. Interrupted downloads can resume when the server supports range requests and supplies a strong validator. [Static FFmpeg builds](https://github.com/wader/static-ffmpeg)

The **Linux packages** workflow builds amd64 and aarch64 on Debian with glibc and Alpine with musl. For Nix, run `nix build` or `nix profile install .` from the project directory.

### Portable and static Qt builds

```sh
./tools/build-desktop.sh --portable
./tools/package-linux.sh build/desktop-portable
```

The portable archive includes Qt and QML modules, Python, FFmpeg and QuickJS. Build on Linux amd64 or aarch64 with glibc, Qt 6.10+, `patchelf` and `readelf`. Extract the archive and run `bin/zuwwiks-downloader`. The host provides glibc, GLib, graphics drivers and a Wayland or X11 session. The minimum glibc version depends on the build host.

For static Qt, set `CMAKE_PREFIX_PATH` to a Qt SDK built with `-static`, Qt Quick, DBus, Wayland and xdg-shell. Run `./tools/build-desktop.sh --static-qt`, then `./tools/package-linux.sh build/desktop-static-qt`. Python and the media tools remain separate executables in the archive. [Qt deployment](https://doc.qt.io/qt-6/qt-generate-deploy-qml-app-script.html), [Qt redistribution terms](https://www.qt.io/development/open-source-lgpl-obligations).

## Android

Install JDK 17+, SDK 37, NDK r28b, the `aarch64-linux-android` Rust target, Python 3.11+, curl and binutils. `./tools/build-android.sh` builds a locally signed test APK. `./tools/package-android.sh` builds a debug APK and signs a release APK. Set `ZUWWIKS_SIGNING_KEY`, `ZUWWIKS_SIGNING_PASSWORD_FILE` and `ZUWWIKS_SIGNING_ALIAS` to use an alternate key. Use the same signing key for updates. [Android app signing](https://developer.android.com/studio/publish/app-signing)

## Third-party components

Python packages retain the notices distributed in their wheels. Android packages include FFmpeg and WebP. The Termux WebP copyright notice is stored in the runtime archive. Before distributing binaries, include the license notices and provide the corresponding source for the specific FFmpeg build. [FFmpeg license information](https://ffmpeg.org/legal.html), [Android runtime source](https://github.com/yausername/youtubedl-android), [Termux WebP recipe](https://github.com/termux/termux-packages/tree/master/packages/libwebp).

[yt-dlp](https://github.com/yt-dlp/yt-dlp) · [gallery-dl](https://github.com/mikf/gallery-dl) · [yt-dlp-ejs](https://github.com/yt-dlp/ejs) · [QuickJS-NG](https://github.com/quickjs-ng/quickjs) · [Material Symbols](https://github.com/google/material-design-icons)
