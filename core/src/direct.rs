use crate::model::{Format, Media, Progress};
use std::{
    fs::{self, OpenOptions},
    io::{Read, Write},
    path::Path,
    sync::{
        atomic::{AtomicBool, Ordering},
        OnceLock,
    },
    time::{Duration, Instant},
};
use url::Url;

pub fn agent() -> &'static ureq::Agent {
    static AGENT: OnceLock<ureq::Agent> = OnceLock::new();
    AGENT.get_or_init(|| {
        ureq::AgentBuilder::new()
            .timeout_connect(Duration::from_secs(15))
            .timeout_read(Duration::from_secs(20))
            .max_idle_connections(8)
            .redirects(8)
            .build()
    })
}

pub fn probe(url: &Url) -> Option<Result<Media, String>> {
    let name = url.path_segments()?.next_back()?;
    let extension = Path::new(name).extension()?.to_str()?.to_ascii_lowercase();
    let kind = match extension.as_str() {
        "png" | "jpg" | "jpeg" | "webp" | "gif" | "avif" | "bmp" => "image",
        "mp4" | "webm" | "mkv" | "mov" => "video",
        "mp3" | "flac" | "ogg" | "opus" | "wav" | "m4a" | "aac" => "audio",
        _ => return None,
    };
    let response = match agent().head(url.as_str()).call() {
        Ok(response) => response,
        Err(_) => return None,
    };
    let content_type = response.header("Content-Type").unwrap_or_default();
    if !(content_type.starts_with(kind) || content_type.starts_with("application/octet-stream")) {
        return None;
    }
    let size = response
        .header("Content-Length")
        .and_then(|v| v.parse().ok())
        .unwrap_or(0);
    Some(Ok(Media {
        title: name.to_owned(),
        url: url.to_string(),
        kind: kind.into(),
        source: url.host_str().unwrap_or("HTTP").into(),
        thumbnail: if kind == "image" {
            url.to_string()
        } else {
            String::new()
        },
        formats: vec![Format {
            ext: extension,
            size,
            id: "original".into(),
            ..Format::default()
        }],
        direct: true,
        ..Media::default()
    }))
}

pub fn spotify(url: &Url) -> Option<Result<Media, String>> {
    let host = url.host_str()?;
    if host != "spotify.link" && host != "open.spotify.com" && !host.ends_with(".spotify.com") {
        return None;
    }
    Some((|| {
        let target = if host == "spotify.link" {
            let response = agent()
                .head(url.as_str())
                .call()
                .map_err(|error| error.to_string())?;
            let link = Url::parse(response.get_url()).map_err(|error| error.to_string())?;
            if link.host_str() != Some("open.spotify.com") {
                return Err("The Spotify share link is unavailable".into());
            }
            link.into()
        } else {
            url.to_string()
        };
        let response = agent()
            .get("https://open.spotify.com/oembed")
            .query("url", &target)
            .call()
            .map_err(|error| error.to_string())?;
        #[derive(serde::Deserialize)]
        struct Card {
            title: Option<String>,
            thumbnail_url: Option<String>,
        }
        let card: Card = serde_json::from_reader(response.into_reader().take(128 * 1024))
            .map_err(|error| error.to_string())?;
        Ok(Media {
            title: card
                .title
                .filter(|title| !title.is_empty())
                .unwrap_or_else(|| "Spotify".into()),
            thumbnail: card.thumbnail_url.unwrap_or_default(),
            url: url.to_string(),
            source: "Spotify".into(),
            kind: "spotify".into(),
            ..Media::default()
        })
    })())
}

pub fn download(
    media: &Media,
    directory: &Path,
    rate: u64,
    stop: &AtomicBool,
    progress: impl FnMut(Progress),
) -> Result<(), String> {
    transfer(
        directory,
        &super::safe_name(&media.title),
        || agent().get(&media.url),
        rate,
        stop,
        progress,
    )
}

pub fn transfer(
    directory: &Path,
    name: &str,
    get: impl Fn() -> ureq::Request,
    rate: u64,
    stop: &AtomicBool,
    mut progress: impl FnMut(Progress),
) -> Result<(), String> {
    let final_path = directory.join(name);
    if final_path.is_file() {
        return Ok(());
    }
    let part = directory.join(format!("{name}.part"));
    let validator = directory.join(format!("{name}.validator"));
    let mut offset = fs::metadata(&part).map(|m| m.len()).unwrap_or(0);
    let etag = fs::read_to_string(&validator).unwrap_or_default();
    if etag.is_empty() {
        offset = 0;
    }
    let mut request = get();
    if offset > 0 {
        request = request
            .set("Range", &format!("bytes={offset}-"))
            .set("If-Range", &etag);
    }
    let mut response = match request.call() {
        Ok(response) => response,
        Err(ureq::Error::Status(416, _)) if offset > 0 => {
            offset = 0;
            get().call().map_err(|error| error.to_string())?
        }
        Err(error) => return Err(error.to_string()),
    };
    let valid_range = response.status() == 206
        && response
            .header("Content-Range")
            .is_some_and(|range| range.starts_with(&format!("bytes {offset}-")));
    if offset > 0 && !valid_range {
        offset = 0;
        if response.status() == 206 {
            response = get().call().map_err(|error| error.to_string())?;
        }
    }
    if let Some(value) = response
        .header("ETag")
        .filter(|value| !value.starts_with("W/"))
    {
        fs::write(&validator, value).map_err(|e| e.to_string())?;
    } else if validator.exists() {
        fs::remove_file(&validator).map_err(|e| e.to_string())?;
    }
    let total = response
        .header("Content-Length")
        .and_then(|v| v.parse::<u64>().ok())
        .map(|size| size + offset)
        .unwrap_or(0);
    let mut input = response.into_reader();
    let mut file = OpenOptions::new()
        .create(true)
        .write(true)
        .append(offset > 0)
        .truncate(offset == 0)
        .open(&part)
        .map_err(|e| e.to_string())?;
    let started = Instant::now();
    let mut last_update = None;
    let mut downloaded = offset;
    let mut buffer = [0u8; 64 * 1024];
    loop {
        if stop.load(Ordering::Relaxed) {
            return Err("Interrupted".into());
        }
        let count = input.read(&mut buffer).map_err(|e| e.to_string())?;
        if count == 0 {
            break;
        }
        file.write_all(&buffer[..count])
            .map_err(|e| e.to_string())?;
        downloaded += count as u64;
        if rate > 0 {
            let expected =
                Duration::from_secs_f64((downloaded - offset) as f64 / (rate * 1024) as f64);
            while started.elapsed() < expected {
                if stop.load(Ordering::Relaxed) {
                    return Err("Interrupted".into());
                }
                std::thread::sleep(
                    Duration::from_millis(50).min(expected.saturating_sub(started.elapsed())),
                );
            }
        }
        let elapsed = started.elapsed();
        if downloaded != total
            && last_update.is_some_and(|last| elapsed - last < Duration::from_millis(180))
        {
            continue;
        }
        last_update = Some(elapsed);
        let speed = (downloaded - offset) as f64 / elapsed.as_secs_f64().max(0.001);
        progress(Progress {
            bytes: downloaded,
            total,
            speed,
            eta: if total > downloaded {
                (total - downloaded) as f64 / speed.max(1.0)
            } else {
                0.0
            },
            message: "Downloading".into(),
            ..Progress::default()
        });
    }
    file.sync_all().map_err(|e| e.to_string())?;
    if total != 0 && total != downloaded {
        return Err("Incomplete download".into());
    }
    fs::rename(&part, &final_path).map_err(|e| e.to_string())?;
    if validator.exists() {
        fs::remove_file(&validator).map_err(|e| e.to_string())?;
    }
    Ok(())
}
