"""Extractor process. The Rust host controls job ownership, cancellation and persistence."""
import io
import json
import logging
import os
import pathlib
import sys
from time import monotonic
from urllib.parse import urlparse


def emit(kind, **fields):
    print(json.dumps({"type": kind, **fields}, ensure_ascii=False), flush=True)


class Logger:
    def debug(self, message):
        pass

    def warning(self, message):
        emit("warning", message=message)

    def error(self, message):
        emit("warning", message=message)


def import_browser(request):
    from yt_dlp.cookies import YoutubeDLCookieJar, YDLLogger, extract_cookies_from_browser

    cookies = extract_cookies_from_browser(request["browser"], logger=YDLLogger())
    session = YoutubeDLCookieJar()
    for cookie in cookies:
        domain = cookie.domain.lstrip(".").lower()
        if any(domain == site or domain.endswith("." + site) for site in request["domains"]):
            session.set_cookie(cookie)
    if not session:
        raise ValueError("The selected browser has no cookies for this source")
    fd = os.open(request["path"], os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as output:
        session.save(output)


def video_options(request):
    options = {
        "quiet": True,
        "no_warnings": False,
        "logger": Logger(),
        "socket_timeout": 20,
        "retries": 3,
        "fragment_retries": 3,
        "continuedl": True,
        "cachedir": False,
        "noplaylist": not request.get("options", {}).get("playlist", False),
        "js_runtimes": {},
    }
    runtime = request.get("js_runtime")
    if runtime:
        options["js_runtimes"] = {runtime["name"]: {"path": runtime["path"]}}
    if request.get("ffmpeg"):
        options["ffmpeg_location"] = request["ffmpeg"]
    if request.get("cookies"):
        options["cookiefile"] = io.StringIO(pathlib.Path(request["cookies"]).read_text())
    elif request.get("browser"):
        options["cookiesfrombrowser"] = (request["browser"],)
    return options


def format_summary(info):
    formats = []
    for item in info.get("formats") or []:
        if item.get("has_drm"):
            continue
        video = item.get("vcodec") or "unknown"
        audio = item.get("acodec") or "unknown"
        if video == audio == "none":
            continue
        formats.append({
            "id": item.get("format_id", ""),
            "ext": item.get("ext", ""),
            "height": item.get("height") or 0,
            "width": item.get("width") or 0,
            "fps": item.get("fps") or 0,
            "vcodec": video,
            "acodec": audio,
            "abr": item.get("abr") or 0,
            "size": item.get("filesize") or item.get("filesize_approx") or 0,
            "note": item.get("format_note") or "",
        })
    return formats


def full_soundcloud_formats(info):
    formats = info.get("formats") or []
    return [item for item in formats
            if not item.get("has_drm") and not (item.get("format_id") or "").endswith("_preview")]


def is_soundcloud(info):
    return (info.get("extractor_key") or "").lower().startswith("soundcloud")


def video_probe(request):
    import yt_dlp

    options = video_options(request)
    options.update({"extract_flat": "in_playlist", "noplaylist": False, "playlistend": 100})
    with yt_dlp.YoutubeDL(options) as ydl:
        info = ydl.extract_info(request["url"], download=False)
    if not info:
        raise ValueError("No media was found")
    entries = info.get("entries")
    soundcloud = is_soundcloud(info)
    preview_only = False
    if soundcloud and entries is None:
        # The SoundCloud extractor labels snippets with the _preview suffix.
        full_formats = full_soundcloud_formats(info)
        preview_only = bool(info.get("formats")) and not full_formats
        info["formats"] = full_formats
    items = []
    if entries is not None:
        for entry in entries:
            if not entry:
                continue
            items.append({"title": entry.get("title") or entry.get("id") or "Media",
                          "url": entry.get("webpage_url") or entry.get("url") or "",
                          "duration": entry.get("duration") or 0})
        if not items:
            raise ValueError("The collection contains no accessible media")
    return {
        "title": info.get("title") or info.get("id") or "Media",
        "author": info.get("uploader") or info.get("channel") or "",
        "thumbnail": info.get("thumbnail") or "",
        "duration": info.get("duration") or 0,
        "source": info.get("extractor_key") or "Video",
        "kind": "audio" if soundcloud else "playlist" if entries is not None else (
            "audio" if info.get("vcodec") == "none" or
            (info.get("formats") and all(f.get("vcodec") == "none" for f in info["formats"]))
            else "video"),
        "audio_preview_only": preview_only,
        "formats": format_summary(info),
        "items": items,
        "count": info.get("playlist_count") or len(items),
        "url": request["url"],
    }


def gallery_config(request):
    from gallery_dl import config, output

    output.initialize_logging(logging.INFO)
    config.set(("extractor",), "timeout", 20)
    config.set(("extractor",), "retries", 3)
    if request.get("cookies"):
        config.setg("cookies", request["cookies"])
        config.setg("cookies-update", False)
    elif browser := request.get("browser"):
        browser, _, profile = browser.partition(":")
        browser, _, keyring = browser.partition("+")
        browser, _, domain = browser.partition("/")
        if profile.startswith(":"):
            profile, container = None, profile[1:]
        else:
            profile, _, container = profile.partition("::")
        config.setg("cookies", [browser, profile, keyring, container, domain])
        config.setg("cookies-select", None)
    output.configure_logging(logging.INFO)
    return config


def gallery_probe(request):
    from gallery_dl import exception, job

    config = gallery_config(request)
    config.setg("file-range", "1-80")
    try:
        extraction = job.DataJob(request["url"], file=None, resolve=127)
    except exception.NoExtractorError as error:
        raise ValueError(f"Unsupported URL '{request['url']}'") from error
    extraction.run()
    items = [(record[1], record[2]) for record in extraction.data if record[0] == 3]
    if not items:
        raise ValueError(str(extraction.exception) if extraction.exception else "No downloadable images were found")
    first, metadata = items[0]
    videos = [(url, item) for url, item in items
              if url.startswith("ytdl:") or str(item.get("extension", "")).lower() in
              ("mp4", "webm", "mov", "m3u8", "mkv")]
    pin = "/pin/" in urlparse(request["url"]).path or urlparse(request["url"]).hostname == "pin.it"
    if videos and (pin or len(videos) == len(items)):
        if not pin and len(videos) > 1:
            return video_probe(request)
        video, details = videos[0]
        image = next((url for url, item in items if (url, item) not in videos), "")
        if not image:
            images = details.get("images") or {}
            if isinstance(images, dict):
                image = (images.get("orig") or {}).get("url", "")
        return {
            "title": str(details.get("title") or details.get("description") or "Pinterest")[:180],
            "author": "", "thumbnail": image, "duration": 0, "source": "Pinterest",
            "kind": "video", "download_url": video.removeprefix("ytdl:"),
            "gallery_video": True, "formats": [], "items": [], "count": 0, "url": request["url"],
        }
    category = metadata.get("category") or urlparse(request["url"]).hostname or "Images"
    title = metadata.get("title") or metadata.get("description") or metadata.get("filename") or category
    return {
        "title": str(title)[:180], "author": "", "thumbnail": first,
        "duration": 0, "source": category, "kind": "image",
        "formats": [{"id": "original", "ext": metadata.get("extension", ""),
                     "height": metadata.get("height") or 0, "width": metadata.get("width") or 0,
                     "fps": 0, "vcodec": "", "acodec": "", "abr": 0, "size": 0, "note": "Original"}],
        "items": [{"title": str(m.get("filename") or m.get("id") or "Image"),
                   "url": u, "duration": 0} for u, m in items],
        "count": len(items), "url": request["url"],
    }


def probe(request):
    hostname = urlparse(request["url"]).hostname or ""
    if hostname == "pin.it":
        import requests

        # Resolve the share link once and preserve the original link in history.
        try:
            with requests.get(request["url"], stream=True, timeout=15) as redirect:
                target = redirect.url
        except requests.RequestException:
            target = request["url"]
        target_host = urlparse(target).hostname or ""
        if target != request["url"] and "pinterest" in target_host.split("."):
            media = probe({**request, "url": target})
            if not media.get("download_url") and media["kind"] != "image":
                media["download_url"] = target
            media["url"] = request["url"]
            return media
    pinterest_pin = "pinterest" in hostname.split(".") and "/pin/" in urlparse(request["url"]).path
    prefer_gallery = not pinterest_pin and any(token in hostname for token in ("pinterest.", "pin.it", "imgur.", "flickr."))
    first, second = (gallery_probe, video_probe) if prefer_gallery else (video_probe, gallery_probe)
    try:
        return first(request)
    except Exception as error:
        try:
            return second(request)
        except Exception:
            raise error


def download_video(request):
    import yt_dlp
    from yt_dlp.postprocessor.common import PostProcessor
    from yt_dlp.postprocessor.embedthumbnail import EmbedThumbnailPP
    from yt_dlp.utils import ExtractorError

    class FullSoundCloudAudio(PostProcessor):
        def run(self, media):
            if is_soundcloud(media):
                formats = full_soundcloud_formats(media)
                if media.get("formats") and not formats:
                    raise ExtractorError("SoundCloud only offers a preview for this track.", expected=True)
                media["formats"] = formats
            return [], media

    class EmbedCover(EmbedThumbnailPP):
        def run(self, media):
            if media.get("ext") not in {"mp3", "mkv", "mka", "ogg", "opus", "flac", "m4a", "mp4", "m4v", "mov"}:
                self.report_warning("This container cannot embed a cover")
                return [], media
            return super().run(media)

    selection = request["options"]
    mode = selection["mode"]
    container = selection.get("format", "original")
    settings = video_options(request)
    destination = pathlib.Path(request["directory"])
    preview_only = mode == "thumbnail"
    separate_cover = preview_only or selection.get("separate_cover", False)
    entire_collection = selection.get("playlist") and request.get("media_count", 0) > 1
    output_folder = destination
    stem = "%(title).160B [%(id)s]"
    if request.get("title_filename"):
        stem = "%(title|Media).160B"
        if request.get("gallery_video"):
            stem = output_title(request).replace("%", "%%")
        elif entire_collection:
            output_folder = destination / "%(id)s"
    thumbnail_path = (output_folder / f"{stem}.cover.%(ext)s" if separate_cover else
                      destination / ".covers" / "%(id)s.%(ext)s")
    settings.update({
        "outtmpl": {
            "default": str(output_folder / f"{stem}.%(ext)s"),
            "thumbnail": str(thumbnail_path),
        },
        "restrictfilenames": False,
        "windowsfilenames": True,
        "overwrites": False,
        "noprogress": True,
        "progress_hooks": [VideoProgress()],
        "postprocessor_hooks": [postprocess],
    })
    if entire_collection:
        settings["ignoreerrors"] = True
    if selection.get("playlist"):
        settings["download_archive"] = str(destination / ".download-archive")
    else:
        settings["playlist_items"] = "1"
    if request.get("rate"):
        settings["ratelimit"] = request["rate"] * 1024
    postprocessors = []
    if preview_only:
        settings["skip_download"] = True
        settings["ignore_no_formats_error"] = True
    elif mode == "audio":
        settings["format"] = "bestaudio/best"
        if container != "original":
            pp = {"key": "FFmpegExtractAudio", "preferredcodec": container}
            if selection.get("bitrate", 0) and container in ("mp3", "aac", "m4a", "opus"):
                pp["preferredquality"] = str(selection["bitrate"])
            postprocessors.append(pp)
        else:
            postprocessors.append({"key": "FFmpegExtractAudio", "preferredcodec": "best"})
    else:
        height = selection.get("height", 0)
        codec = selection.get("codec", "auto")
        quality = f"[height<=?{height}]" if height else ""
        codec_filters = {"h264": "[vcodec^=avc]", "hevc": "[vcodec^=hev]",
                         "av1": "[vcodec^=av01]", "vp9": "[vcodec^=vp9]"}
        quality += codec_filters.get(codec, "")
        fps = selection.get("fps", 0)
        if fps:
            quality += f"[fps<={fps}]"
        if container == "mp4":
            settings["format"] = f"bv*{quality}[ext=mp4]+ba[ext=m4a]/b{quality}[ext=mp4]/bv*{quality}+ba/b{quality}"
        elif container == "webm":
            settings["format"] = f"bv*{quality}[ext=webm]+ba[ext=webm]/b{quality}[ext=webm]"
        else:
            settings["format"] = f"bv*{quality}+ba/b{quality}"
        if container != "original":
            settings["merge_output_format"] = container
            postprocessors.append({"key": "FFmpegVideoRemuxer", "preferedformat": container})
        if selection.get("subtitles"):
            settings.update({"writesubtitles": True, "subtitleslangs": ["all", "-live_chat"]})
    if not preview_only and selection.get("metadata"):
        postprocessors.append({"key": "FFmpegMetadata"})
    embed_cover = not preview_only and selection.get("cover") and container not in ("aac", "wav", "webm")
    settings["writethumbnail"] = bool(embed_cover or separate_cover) and not request.get("gallery_video")
    settings["postprocessors"] = postprocessors
    with yt_dlp.YoutubeDL(settings) as ydl:
        if not preview_only:
            ydl.add_post_processor(FullSoundCloudAudio(ydl), when="pre_process")
        if embed_cover and not request.get("gallery_video"):
            ydl.add_post_processor(EmbedCover(ydl, already_have_thumbnail=separate_cover))
        code = ydl.download([request.get("download_url") or request["url"]])
        if code:
            available = any(item.is_file() and not item.name.endswith((".part", ".ytdl"))
                            and not any(part.startswith(".") for part in item.relative_to(destination).parts)
                            for item in destination.rglob("*"))
            if entire_collection and available:
                emit("notice", message="Some playlist items could not be downloaded")
            else:
                raise ValueError(f"Download exited with status {code}")


def output_title(request):
    title = request.get("title") or "Media"
    if (not title.isprintable() or title.startswith(("_", "-", ".")) or title.endswith("_")
            or "__" in title or any(ch in title for ch in '"*:<>?|/\\')):
        from yt_dlp.utils import sanitize_filename
        title = sanitize_filename(title, restricted=False, is_id=False)
    return title.encode()[:150].decode(errors="ignore").strip(" .") or "Media"


def download_thumbnail(request):
    import requests

    url = request.get("thumbnail") or ""
    if urlparse(url).scheme not in ("http", "https"):
        raise ValueError("This link does not provide a cover image")
    extensions = {
        "image/jpeg": "jpg", "image/png": "png", "image/webp": "webp",
        "image/avif": "avif", "image/gif": "gif", "image/bmp": "bmp",
    }
    with requests.get(url, stream=True, timeout=20) as response:
        response.raise_for_status()
        extension = extensions.get(response.headers.get("Content-Type", "").split(";")[0].lower())
        if not extension:
            raise ValueError("The source did not return a supported image")
        size = int(response.headers.get("Content-Length", "0") or 0)
        destination = pathlib.Path(request["directory"]) / f"{output_title(request)}.cover.{extension}"
        temporary = destination.with_suffix(destination.suffix + ".part")
        written = 0
        with temporary.open("wb") as file:
            for data in response.iter_content(64 * 1024):
                file.write(data)
                written += len(data)
                emit("progress", message="Downloading", bytes=written, total=size)
        if written == 0:
            raise ValueError("The source returned an empty cover")
        temporary.replace(destination)

class VideoProgress:
    def __init__(self):
        self.last_update = 0

    def __call__(self, data):
        if data["status"] == "downloading":
            now = monotonic()
            if now - self.last_update < 0.18:
                return
            self.last_update = now
            info = data.get("info_dict", {})
            emit("progress", bytes=data.get("downloaded_bytes") or 0,
                 total=data.get("total_bytes") or data.get("total_bytes_estimate") or 0,
                 speed=data.get("speed") or 0, eta=data.get("eta") or 0,
                 message="Downloading", index=info.get("playlist_index") or 1,
                 count=info.get("playlist_count") or 1)
        elif data["status"] == "finished":
            self.last_update = 0
            emit("progress", message="Processing", bytes=data.get("downloaded_bytes") or 0,
                 total=data.get("total_bytes") or 0, speed=0, eta=0)


def postprocess(data):
    if data["status"] == "started":
        emit("progress", message="Processing", bytes=0, total=0, speed=0, eta=0)


def download_gallery(request):
    from gallery_dl import job, output

    selection = request["options"]
    config = gallery_config(request)
    config.setg("base-directory", request["directory"])
    config.setg("directory", ())
    config.setg("path-restrict", "windows")
    if not selection.get("playlist", True):
        config.setg("file-range", "1")
    if request.get("rate"):
        config.setg("rate", f"{request['rate']}K")
    config.set(("output",), "mode", "null")
    count = max(1, request.get("media_count", 1))

    class GalleryProgress(output.NullOutput):
        index = 0

        def success(self, path):
            self.index = min(self.index + 1, count)
            emit("progress", message="Downloading", index=self.index, count=count)

        skip = success

    class GalleryDownload(job.DownloadJob):
        def __init__(self, url, parent=None):
            super().__init__(url, parent)
            self.out = parent.out if parent else GalleryProgress()

    if GalleryDownload(request["url"]).run():
        raise ValueError("Image download failed")
    if request.get("title_filename") and (request.get("media_count", 0) <= 1 or not selection.get("playlist")):
        emit("image_title", title=output_title(request))


def main():
    request = json.load(sys.stdin)
    try:
        if request["action"] == "import_browser":
            import_browser(request)
        elif request["action"] == "probe":
            emit("media", media=probe(request))
        elif request["options"]["mode"] == "image":
            download_gallery(request)
        elif request["options"]["mode"] == "thumbnail":
            if request.get("thumbnail") and not (request["options"]["playlist"] and request.get("media_count", 0) > 1):
                download_thumbnail(request)
            else:
                download_video(request)
        else:
            download_video(request)
            if request.get("gallery_video") and request["options"].get("separate_cover") and request.get("thumbnail"):
                download_thumbnail(request)
        emit("done")
    except Exception as error:
        emit("error", message=str(error)[:1800])
        sys.exit(1)


if __name__ == "__main__":
    main()
