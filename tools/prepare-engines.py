#!/usr/bin/env python3
"""Prepare the same pinned extractor modules for desktop and Android."""
import argparse
import hashlib
import io
import json
import platform
import shutil
import stat
import subprocess
import tarfile
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MAVEN = "https://repo.maven.apache.org/maven2/io/github/junkfood02/youtubedl-android"
ANDROID_LIBS = {
    "library": "579b5fb480892b1abc2b218c2089699d52759cc8d7ba256bf876453f0365faef",
    "ffmpeg": "0a87ffa6cf912b0fe76c1a99b9107f543ee2f247935fae2c71f0822eb7bc5f49",
}
ANDROID_VERSION = "0.18.1"
WEBP_DEB = "libwebp_1.6.0.0.0.1+really1.6.0_aarch64.deb"
WEBP_URL = "https://packages.termux.dev/apt/termux-main/pool/main/libw/libwebp/"
WEBP_SHA256 = "8ba7fcfadd1a9957a7632c6407d6ef3e41d34dbd96a41769b245592ed4559045"
WEBP_LIBRARIES = ("libsharpyuv.so", "libwebp.so", "libwebpdecoder.so", "libwebpdemux.so", "libwebpmux.so")
LINUX_TOOLS = {
    "x86_64": (
        "85ded23b9fabe8c1644fc40a8d2bbdd71157affcbd807359c618cc717ee24d7d",
        "linux64", "9c3dfa79807e9a881b08b9f9b9c43cfe233338279d506fca9b72b55ac88ee6ce",
        "ff74eb4cbfedf13968cb04545b4626bbcd1c05bf976f7dbaa625cb5143ef44b7",
    ),
    "aarch64": (
        "2c005c7171424a598d31c53c8dc4a0ae2e4958eb6fbb37908c885a307c78187c",
        "linuxarm64", "a164377f3067f92de09358d58f1f783b79716b5b0a49f00b6bbc814ce1f64258",
        "6ba18019c976442543df14609e3c8d32943a85dff417900cea3fc9290a61748d",
    ),
}


def matches_digest(path, digest):
    if not path.is_file():
        return False
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest() == digest


def fetch(cache, filename, url, digest):
    path = cache / filename
    if matches_digest(path, digest):
        return path
    with tempfile.TemporaryDirectory(dir=cache) as directory:
        partial = Path(directory) / filename
        subprocess.run(["curl", "-fL", "--retry", "2", "-o", str(partial), url], check=True)
        if not matches_digest(partial, digest):
            raise RuntimeError(f"Checksum mismatch: {filename}")
        partial.replace(path)
    return path


def desktop_tools(cache, arch, portable):
    qjs_digest, ffmpeg_arch, ffmpeg_digest, python_digest = LINUX_TOOLS[arch]
    runtime = ROOT / ".engines" / "qjs"
    qjs = f"qjs-linux-{arch}"
    downloaded = fetch(cache, qjs, f"https://github.com/quickjs-ng/quickjs/releases/download/v0.18.0/{qjs}", qjs_digest)
    shutil.copyfile(downloaded, runtime)
    runtime.chmod(0o755)
    if not portable:
        return
    python_runtime(cache, arch, python_digest)
    output = ROOT / ".engines" / "ffmpeg"
    if all((output / name).is_file() for name in ("ffmpeg", "ffprobe")):
        return
    name = f"ffmpeg-N-130785-g19653953bc-{ffmpeg_arch}-gpl.tar.xz"
    archive = fetch(cache, name,
                    f"https://github.com/yt-dlp/FFmpeg-Builds/releases/download/autobuild-2026-12-25-19-54/{name}",
                    ffmpeg_digest)
    with tempfile.TemporaryDirectory(dir=output.parent) as directory:
        staged = Path(directory) / "bin"
        staged.mkdir()
        with tarfile.open(archive) as package:
            for member in package:
                basename = Path(member.name).name
                if not member.isfile() or basename not in ("ffmpeg", "ffprobe", "LICENSE.txt", "COPYING.GPLv3"):
                    continue
                with package.extractfile(member) as source, (staged / basename).open("wb") as target:
                    shutil.copyfileobj(source, target)
                if basename in ("ffmpeg", "ffprobe"):
                    (staged / basename).chmod(0o755)
        if not all((staged / name).is_file() for name in ("ffmpeg", "ffprobe")):
            raise RuntimeError("The FFmpeg package is incomplete")
        if output.is_dir():
            shutil.rmtree(output)
        staged.rename(output)


def python_runtime(cache, arch, digest):
    filename = f"cpython-3.13.18+20261215-{arch}-unknown-linux-gnu-install_only_stripped.tar.gz"
    url = "https://github.com/astral-sh/python-build-standalone/releases/download/20261215/" + filename.replace("+", "%2B")
    package = fetch(cache, filename, url, digest)
    root = ROOT / ".engines"
    with tempfile.TemporaryDirectory(dir=root) as directory:
        with tarfile.open(package) as archive:
            archive.extractall(directory, filter="data")
        python = Path(directory) / "python"
        for pattern in ("include", "share/man", "share/terminfo", "bin/idle*", "bin/pip*", "bin/*-config",
                        "lib/pkgconfig", "lib/libtcl*.so", "lib/tcl*", "lib/tk*", "lib/thread*", "lib/itcl*",
                        "lib/python*/config-*", "lib/python*/ensurepip", "lib/python*/idlelib",
                        "lib/python*/tkinter", "lib/python*/turtledemo", "lib/python*/lib-dynload/_tkinter*.so"):
            for entry in python.glob(pattern):
                if entry.is_dir() and not entry.is_symlink():
                    shutil.rmtree(entry)
                else:
                    entry.unlink()
        # The standalone interpreter already contains CPython. Keep the shared copy if any
        # packaged extension or launcher links to it.
        executables = [python / "bin/python3", *python.glob("lib/python*/lib-dynload/*.so")]
        dependencies = subprocess.check_output(["readelf", "-dW", *executables], text=True)
        if "Shared library: [libpython" not in dependencies:
            for entry in python.glob("lib/libpython*.so*"):
                entry.unlink()
        target = root / "python"
        if target.exists():
            shutil.rmtree(target)
        python.rename(target)


def android_webp(cache):
    # The FFmpeg AAR bundles 4 KiB-aligned WebP libraries. The Termux build
    # provides the same SONAMEs with 16 KiB-aligned load segments.
    deb = fetch(cache, WEBP_DEB, WEBP_URL + WEBP_DEB.replace("+", "%2B"), WEBP_SHA256)
    data = subprocess.run(["ar", "p", str(deb), "data.tar.xz"], check=True, stdout=subprocess.PIPE).stdout
    prefix = "./data/data/com.termux/files/"
    files = [f"usr/lib/{name}" for name in WEBP_LIBRARIES]
    notice = "usr/share/doc/libwebp/copyright"
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:xz") as package:
        replacements = {}
        for name in [*files, notice]:
            with package.extractfile(prefix + name) as source:
                replacements[name] = source.read()

    return replacements


def install_android_archive(archive, name, assets, cache):
    destination = assets / name
    replacements = android_webp(cache) if name == "ffmpeg.zip" else {}
    links = {}
    with tempfile.TemporaryDirectory(dir=assets) as directory:
        staged = Path(directory) / name
        with archive.open(f"jni/arm64-v8a/lib{name}.so") as data, zipfile.ZipFile(data) as original, \
                zipfile.ZipFile(staged, "w", zipfile.ZIP_DEFLATED) as packed:
            if not (replacements.keys() - {"usr/share/doc/libwebp/copyright"}) <= set(original.namelist()):
                raise RuntimeError("Unexpected WebP libraries in the Android FFmpeg archive")
            for entry in original.infolist():
                path = entry.filename
                if path.startswith("usr/lib/") and path.endswith(".a"):
                    continue
                payload = replacements.pop(path) if path in replacements else original.read(entry)
                if stat.S_ISLNK(entry.external_attr >> 16):
                    links[path] = payload.decode()
                packed.writestr(entry, payload)
            for path, payload in replacements.items():
                packed.writestr(zipfile.ZipInfo(path), payload, compress_type=zipfile.ZIP_DEFLATED)
        staged.replace(destination)
    destination.with_suffix(".links.json").write_text(json.dumps(links))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, default=ROOT / ".engines" / "cache")
    parser.add_argument("--android", action="store_true")
    parser.add_argument("--portable", action="store_true")
    args = parser.parse_args()
    args.cache.mkdir(parents=True, exist_ok=True)
    target = ROOT / ".engines" / "modules"
    target.parent.mkdir(exist_ok=True)
    packages = json.loads((ROOT / "engines/wheels.json").read_text())
    wheels = [fetch(args.cache, package["file"], package["url"], package["sha256"]) for package in packages]
    with tempfile.TemporaryDirectory(dir=target.parent) as temporary:
        staged = Path(temporary) / "modules"
        staged.mkdir()
        for wheel in wheels:
            with zipfile.ZipFile(wheel) as archive:
                archive.extractall(staged)
        if target.exists():
            shutil.rmtree(target)
        staged.rename(target)
    if not args.android:
        arch = platform.machine()
        supported = platform.system() == "Linux" and platform.libc_ver()[0] == "glibc" and arch in LINUX_TOOLS
        if args.portable and not supported:
            parser.error("the bundled Linux runtimes require amd64 or aarch64 with glibc")
        if supported and (args.portable or arch == "x86_64"):
            desktop_tools(args.cache, arch, args.portable)
        return
    source = ROOT / "android/app/src/main"
    assets = source / "assets/runtime"
    libs = source / "jniLibs/arm64-v8a"
    assets.mkdir(parents=True, exist_ok=True)
    libs.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(assets / "modules.zip", "w", zipfile.ZIP_DEFLATED) as archive:
        for path in sorted(target.rglob("*")):
            if path.is_file():
                entry = zipfile.ZipInfo(path.relative_to(target).as_posix())
                archive.writestr(entry, path.read_bytes(), compress_type=zipfile.ZIP_DEFLATED)
    shutil.copyfile(ROOT / "engines/worker.py", assets / "worker.py")
    shutil.copytree(ROOT / "locales", source / "assets/locales", dirs_exist_ok=True)
    for module, digest in ANDROID_LIBS.items():
        filename = f"android-{module}.aar"
        url = f"{MAVEN}/{module}/{ANDROID_VERSION}/{module}-{ANDROID_VERSION}.aar"
        with zipfile.ZipFile(fetch(args.cache, filename, url, digest)) as archive:
            for name in archive.namelist():
                if name.startswith("jni/arm64-v8a/") and name.endswith(".so"):
                    basename = Path(name).name
                    if basename.endswith(".zip.so"):
                        install_android_archive(archive, basename.removeprefix("lib").removesuffix(".so"), assets, args.cache)
                        (libs / basename).unlink(missing_ok=True)
                    else:
                        with archive.open(name) as data, (libs / basename).open("wb") as out:
                            shutil.copyfileobj(data, out)
    digests = {}
    for path in sorted(assets.iterdir()):
        if path.suffix in (".zip", ".py") or path.name.endswith(".links.json"):
            with path.open("rb") as source:
                digests[path.name] = hashlib.file_digest(source, "sha256").hexdigest()
    (assets / "digests.json").write_text(json.dumps(digests))


if __name__ == "__main__":
    main()
