#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
build_tools="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}/build-tools/36.0.0"
key="${ZUWWIKS_SIGNING_KEY:-$root/build/signing/release.p12}"
passfile="${ZUWWIKS_SIGNING_PASSWORD_FILE:-$root/build/signing/release.pass}"
alias="${ZUWWIKS_SIGNING_ALIAS:-zuwwiks}"
output="$root/build/packages"

if [[ ! -r "$key" || ! -r "$passfile" ]]; then
    echo 'Provide ZUWWIKS_SIGNING_KEY and ZUWWIKS_SIGNING_PASSWORD_FILE for the release APK.' >&2
    exit 1
fi

"$root/tools/build-android.sh" "$@"
"$root/android/gradlew" -p "$root/android" :app:assembleDebug :app:assembleRelease
mkdir -p "$output"
version="$(sed -n 's/^[[:space:]]*versionName = "\([^"]*\)"/\1/p' "$root/android/app/build.gradle.kts")"
release="$output/zuwwiks-downloader-$version-android-arm64-release.apk"
developer="$output/zuwwiks-downloader-$version-android-arm64-dev.apk"
staging="$(mktemp -d "$output/.android.XXXXXX")"
trap 'rm -rf -- "$staging"' EXIT
"$build_tools/zipalign" -f -P 16 4 "$root/android/app/build/outputs/apk/release/app-release-unsigned.apk" "$staging/aligned.apk"
"$build_tools/apksigner" sign --ks "$key" --ks-key-alias "$alias" --ks-pass "file:$passfile" --out "$staging/release.apk" "$staging/aligned.apk"
"$build_tools/apksigner" verify "$staging/release.apk"
"$build_tools/apksigner" verify "$root/android/app/build/outputs/apk/debug/app-debug.apk"
install -m 644 "$root/android/app/build/outputs/apk/debug/app-debug.apk" "$developer"
mv -- "$staging/release.apk" "$release"
printf '%s\n' "$developer" "$release"
