#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
prefix="${1:-$root/build/desktop}"
output="${2:-$root/build/packages}"
program="$prefix/bin/zuwwiks-downloader"
if [[ ! -x "$program" ]]; then
    echo 'Build Linux first with tools/build-desktop.sh.' >&2
    exit 1
fi
case "$(LC_ALL=C readelf -hW "$program")" in
    *X86-64*|*x86-64*) arch=amd64 ;;
    *AArch64*) arch=aarch64 ;;
    *) echo 'Unsupported Linux architecture.' >&2; exit 1 ;;
esac
case "$(LC_ALL=C readelf -lW "$program")" in
    *ld-musl-*) libc=musl ;;
    *ld-linux-*) libc=glibc ;;
    *) echo 'Could not identify the Linux dynamic linker.' >&2; exit 1 ;;
esac
version="$(sed -n 's/^project(ZuwwiksDownloader VERSION \([^ ]*\) .*/\1/p' "$root/desktop/CMakeLists.txt")"
mkdir -p "$output"
variant=""
if [[ -x "$prefix/share/zuwwiks-downloader/python/bin/python3" ]]; then
    case "$(LC_ALL=C readelf -dW "$program")" in
        *libQt6Core*) variant=-portable ;;
        *) variant=-static-qt ;;
    esac
fi
archive="$output/zuwwiks-downloader-$version-linux-$arch-$libc$variant.tar.xz"
temporary="$(mktemp "$output/.zuwwiks-downloader.XXXXXXXX")"
trap 'rm -f -- "$temporary"' EXIT
tar -C "$prefix" --exclude=__pycache__ --exclude='*.pyc' -cJf "$temporary" .
chmod 0644 "$temporary"
mv -f -- "$temporary" "$archive"
printf '%s\n' "$archive"
