use serde::{Deserialize, Serialize};
use std::{collections::BTreeMap, path::PathBuf};

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Runtime {
    pub name: String,
    pub path: String,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Config {
    pub data: PathBuf,
    pub output: PathBuf,
    #[serde(default = "default_network")]
    pub network: bool,
    pub python: String,
    pub script: PathBuf,
    pub modules: PathBuf,
    #[serde(default)]
    pub environment: std::collections::BTreeMap<String, String>,
    #[serde(default)]
    pub ffmpeg: Option<String>,
    #[serde(default)]
    pub ffmpeg_bin: Option<String>,
    #[cfg(target_os = "linux")]
    #[serde(default)]
    pub ffmpeg_cache: Option<PathBuf>,
    #[serde(default)]
    pub js_runtime: Option<Runtime>,
}

fn default_network() -> bool {
    true
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(default)]
pub struct Settings {
    pub output: PathBuf,
    pub parallel: usize,
    pub rate: u64,
    pub wifi_only: bool,
    pub theme: String,
    pub accent: String,
    pub browser: String,
    pub language: String,
    pub folders: BTreeMap<String, String>,
    pub recent_after: u64,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            output: PathBuf::new(),
            parallel: 2,
            rate: 0,
            wifi_only: false,
            theme: "system".into(),
            accent: "system".into(),
            browser: String::new(),
            language: "system".into(),
            folders: BTreeMap::new(),
            recent_after: 0,
        }
    }
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(default)]
pub struct Options {
    pub mode: String,
    pub format: String,
    pub height: u32,
    pub image_width: u32,
    pub fps: u32,
    pub codec: String,
    pub bitrate: u32,
    pub subtitles: bool,
    pub metadata: bool,
    pub cover: bool,
    pub separate_cover: bool,
    pub playlist: bool,
    pub auth: bool,
}

impl Default for Options {
    fn default() -> Self {
        Self {
            mode: "video".into(),
            format: "original".into(),
            height: 0,
            image_width: 0,
            fps: 0,
            codec: "auto".into(),
            bitrate: 0,
            subtitles: false,
            metadata: true,
            cover: false,
            separate_cover: false,
            playlist: true,
            auth: false,
        }
    }
}

impl Options {
    pub fn validate(&self) -> Result<(), String> {
        let supported = match self.mode.as_str() {
            "video" => &["original", "mp4", "mkv", "webm"][..],
            "audio" => &["original", "mp3", "flac", "opus", "aac", "m4a", "wav"][..],
            "image" | "thumbnail" => &["original", "jpeg", "png", "webp"][..],
            _ => return Err("Unsupported media type".into()),
        };
        if !supported.contains(&self.format.as_str()) {
            return Err("Unsupported file format".into());
        }
        if !matches!(
            self.codec.as_str(),
            "auto" | "h264" | "hevc" | "av1" | "vp9"
        ) || self.height > 8640
            || self.image_width > 16384
            || self.fps > 240
            || self.bitrate > 512
        {
            return Err("Invalid quality settings".into());
        }
        Ok(())
    }
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(default)]
pub struct Format {
    pub id: String,
    pub ext: String,
    pub width: u32,
    pub height: u32,
    pub fps: f64,
    pub abr: f64,
    pub size: u64,
    pub vcodec: String,
    pub acodec: String,
    pub note: String,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(default)]
pub struct MediaItem {
    pub title: String,
    pub url: String,
    pub duration: f64,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(default)]
pub struct Media {
    pub url: String,
    pub title: String,
    pub author: String,
    pub thumbnail: String,
    pub download_url: String,
    pub gallery_video: bool,
    pub duration: f64,
    pub source: String,
    pub kind: String,
    pub audio_preview_only: bool,
    pub formats: Vec<Format>,
    pub items: Vec<MediaItem>,
    pub count: usize,
    pub direct: bool,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(default)]
pub struct Progress {
    pub bytes: u64,
    pub total: u64,
    pub speed: f64,
    pub eta: f64,
    pub message: String,
    pub index: u32,
    pub count: u32,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Status {
    Queued,
    Downloading,
    Processing,
    Pausing,
    Paused,
    Cancelling,
    Cancelled,
    Failed,
    Completed,
}

impl Status {
    pub fn running(self) -> bool {
        matches!(
            self,
            Self::Downloading | Self::Processing | Self::Pausing | Self::Cancelling
        )
    }
}

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct OutputFile {
    pub path: String,
    pub name: String,
    pub size: u64,
    #[serde(default)]
    pub kind: String,
    #[serde(default)]
    pub uri: String,
    #[serde(default)]
    pub container_uri: String,
    #[serde(default)]
    pub pending_uri: String,
}

impl OutputFile {
    pub fn from_path(path: &std::path::Path) -> Result<Self, String> {
        let size = std::fs::metadata(path)
            .map_err(|error| error.to_string())?
            .len();
        Ok(Self {
            path: path.to_string_lossy().into_owned(),
            name: path
                .file_name()
                .ok_or("Invalid output file")?
                .to_string_lossy()
                .into_owned(),
            size,
            kind: String::new(),
            uri: String::new(),
            container_uri: String::new(),
            pending_uri: String::new(),
        })
    }
    pub fn classify(&mut self, mode: &str) {
        let extension = self
            .name
            .rsplit_once('.')
            .map_or("", |(_, extension)| extension);
        self.kind = match extension.to_ascii_lowercase().as_str() {
            "mp4" | "webm" | "mov" | "mkv" | "m4v" | "avi" => "video",
            "mp3" | "m4a" | "opus" | "flac" | "wav" | "aac" | "ogg" | "mka" => "audio",
            "jpg" | "jpeg" | "png" | "webp" | "avif" | "gif" | "bmp" => {
                if mode == "image" {
                    "image"
                } else {
                    "thumbnail"
                }
            }
            "vtt" | "srt" | "ass" | "lrc" | "ttml" => "subtitle",
            _ => "other",
        }
        .into();
    }
}

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Job {
    pub id: u64,
    pub media: Media,
    pub options: Options,
    pub status: Status,
    pub progress: Progress,
    pub error: String,
    #[serde(default)]
    pub warning: String,
    pub directory: PathBuf,
    #[serde(default)]
    pub publish_to: String,
    #[serde(default)]
    pub source_folder: String,
    #[serde(default)]
    pub title_filename: bool,
    #[serde(default)]
    pub flat: bool,
    #[serde(default)]
    pub version: u64,
    pub files: Vec<OutputFile>,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
pub struct Probe {
    pub state: String,
    pub url: String,
    pub error: String,
    pub media: Option<Media>,
}
