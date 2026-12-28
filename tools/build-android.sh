#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"

packages=false
if [[ "${1:-}" == --packages ]]; then
    packages=true
    shift
fi

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
ndk="${ANDROID_NDK_HOME:-$sdk/ndk/28.2.13676358}"
ndk_bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
if [[ ! -x "$ndk_bin/aarch64-linux-android29-clang" ]]; then
    echo "Android NDK r28b is required at $ndk (or set ANDROID_NDK_HOME)." >&2
    exit 1
fi

python3 tools/prepare-engines.py --android "$@"
export ANDROID_HOME="$sdk"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$root/build/android-rust}"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ndk_bin/aarch64-linux-android29-clang"
export CC_aarch64_linux_android="$ndk_bin/aarch64-linux-android29-clang"
export AR_aarch64_linux_android="$ndk_bin/llvm-ar"
if [[ -n "${ZUWWIKS_RUST_SYSROOT:-}" ]]; then
    export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="--sysroot $ZUWWIKS_RUST_SYSROOT"
fi
cargo build --release --locked --target aarch64-linux-android -p zuwwiks-core
install -m 755 "$CARGO_TARGET_DIR/aarch64-linux-android/release/libzuwwiks_core.so" android/app/src/main/jniLibs/arm64-v8a/
if [[ "$packages" == true ]]; then
    android/gradlew -p android :app:assembleRelease :app:assembleDebug
else
    android/gradlew -p android :app:assembleLocalRelease
    mkdir -p build/android
    cp android/app/build/outputs/apk/localRelease/app-localRelease.apk build/android/zuwwiks-downloader.apk
fi
