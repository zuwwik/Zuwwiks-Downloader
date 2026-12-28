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
# Set the ELF alignment on the Rust library independently of the NDK defaults.
cargo rustc --release --locked --target aarch64-linux-android -p zuwwiks-core -- \
    -C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384
core_library="$CARGO_TARGET_DIR/aarch64-linux-android/release/libzuwwiks_core.so"
program_headers="$("$ndk_bin/llvm-readelf" -lW "$core_library")"
while read -r segment fields; do
    if [[ "$segment" == LOAD ]] && (( ${fields##* } < 16384 )); then
        echo 'The Rust Android library requires 16 KiB ELF load alignment.' >&2
        exit 1
    fi
done <<< "$program_headers"
install -m 755 "$core_library" android/app/src/main/jniLibs/arm64-v8a/
if [[ "$packages" == true ]]; then
    android/gradlew -p android :app:assembleRelease :app:assembleDebug
else
    android/gradlew -p android :app:assembleLocalRelease
    mkdir -p build/android
    cp android/app/build/outputs/apk/localRelease/app-localRelease.apk build/android/zuwwiks-downloader.apk
fi
