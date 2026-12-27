#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"
prefix=desktop
prepare=()
configure=()
case "${1:-}" in
    --portable)
        shift
        prefix=desktop-portable
        prepare+=(--portable)
        configure+=(-DZUWWIKS_BUNDLE_QT=ON)
        ;;
    --static-qt)
        shift
        prefix=desktop-static-qt
        prepare+=(--portable)
        configure+=(-DZUWWIKS_STATIC_QT=ON)
        ;;
esac
python3 tools/prepare-engines.py "${prepare[@]}" "$@"
cmake -S desktop -B "build/$prefix-compile" -G Ninja -DCMAKE_BUILD_TYPE=Release "${configure[@]}"
cmake --build "build/$prefix-compile"
staging="$(mktemp -d "$root/build/.$prefix.XXXXXX")"
trap 'rm -rf -- "$staging"' EXIT
destination="$root/build/$prefix"
cmake --install "build/$prefix-compile" --strip --prefix "$staging/install"
if [[ -d "$destination" ]]; then
    mv -- "$destination" "$staging/previous"
fi
if ! mv -- "$staging/install" "$destination"; then
    if [[ -d "$staging/previous" ]]; then
        mv -- "$staging/previous" "$destination"
    fi
    exit 1
fi
