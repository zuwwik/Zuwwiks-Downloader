mod bridge;
mod direct;
#[cfg(target_os = "linux")]
mod ffmpeg;
mod images;
mod model;
mod process;
#[cfg(target_os = "linux")]
mod publish;

use model::{Config, Job, Options, OutputFile, Probe, Progress, Settings, Status};
use rusqlite::{params, Connection, OptionalExtension};
use serde_json::{json, Value};
use std::{
    collections::{HashMap, VecDeque},
    fs,
    os::unix::fs::{OpenOptionsExt, PermissionsExt},
    path::{Path, PathBuf},
    sync::{
        atomic::{AtomicBool, AtomicU64, Ordering},
        Arc, Condvar, Mutex,
    },
    thread::{self, JoinHandle},
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};
use url::Url;

struct Store {
    db: Connection,
    settings: Settings,
    jobs: Vec<Job>,
    probe: Probe,
    probe_id: u64,
    probe_cancel: Option<Arc<AtomicBool>>,
    account_import: Option<Arc<AtomicBool>>,
    account_error: String,
    active: HashMap<u64, Arc<AtomicBool>>,
    network: bool,
    closing: bool,
    problem: String,
    revision: u64,
    job_order_revision: u64,
    probe_revision: u64,
    settings_revision: u64,
    log_revision: u64,
    logs: VecDeque<LogEntry>,
}

#[derive(serde::Serialize)]
struct LogEntry {
    time: u64,
    level: &'static str,
    source: String,
    message: String,
    job: Option<u64>,
}

struct Shared {
    config: Config,
    store: Mutex<Store>,
    changed: Condvar,
    next_id: AtomicU64,
}

pub struct Engine {
    shared: Arc<Shared>,
    workers: Vec<JoinHandle<()>>,
}

type Result<T> = std::result::Result<T, String>;

const SOURCES: &[(&str, &str)] = &[
    ("youtube_music", "YouTube Music"),
    ("youtube", "YouTube"),
    ("pinterest", "Pinterest"),
    ("soundcloud", "SoundCloud"),
    ("instagram", "Instagram"),
    ("tiktok", "TikTok"),
    ("x", "X / Twitter"),
    ("reddit", "Reddit"),
    ("twitch", "Twitch"),
    ("vimeo", "Vimeo"),
    ("bandcamp", "Bandcamp"),
];

fn source_key(url: &str) -> &'static str {
    let Ok(url) = Url::parse(url) else {
        return "other";
    };
    let host = url.host_str().unwrap_or("");
    let from = |domain: &str| {
        host == domain
            || host
                .strip_suffix(domain)
                .is_some_and(|prefix| prefix.ends_with('.'))
    };
    if host == "music.youtube.com" {
        "youtube_music"
    } else if from("youtube.com") || from("youtu.be") {
        "youtube"
    } else if from("pinimg.com")
        || from("pinterest.com")
        || from("pin.it")
        || host.split('.').any(|part| part == "pinterest")
    {
        "pinterest"
    } else if from("soundcloud.com") || from("snd.sc") {
        "soundcloud"
    } else if from("spotify.com") || from("spotify.link") {
        "spotify"
    } else if from("instagram.com") {
        "instagram"
    } else if from("tiktok.com") {
        "tiktok"
    } else if from("x.com") || from("twitter.com") {
        "x"
    } else if from("reddit.com") || from("redd.it") {
        "reddit"
    } else if from("twitch.tv") {
        "twitch"
    } else if from("vimeo.com") {
        "vimeo"
    } else if from("bandcamp.com") {
        "bandcamp"
    } else {
        "other"
    }
}

fn session_service(source: &str) -> &str {
    if source == "youtube_music" {
        "youtube"
    } else {
        source
    }
}

fn source_label(url: &str) -> &'static str {
    let source = source_key(url);
    if source == "spotify" {
        return "Spotify";
    }
    SOURCES
        .iter()
        .find(|(key, _)| *key == source)
        .map_or("", |(_, label)| *label)
}

fn session_domains(source: &str) -> &'static [&'static str] {
    match session_service(source) {
        "youtube" => &["youtube.com"],
        "pinterest" => &[
            "pinterest.com",
            "pinterest.co.uk",
            "pinterest.de",
            "pinterest.fr",
            "pinterest.ca",
        ],
        "soundcloud" => &["soundcloud.com"],
        "instagram" => &["instagram.com"],
        "tiktok" => &["tiktok.com"],
        "x" => &["x.com", "twitter.com"],
        "reddit" => &["reddit.com"],
        "twitch" => &["twitch.tv"],
        "vimeo" => &["vimeo.com"],
        "bandcamp" => &["bandcamp.com"],
        _ => &[],
    }
}

fn session_path(config: &Config, source: &str) -> Option<PathBuf> {
    (!session_domains(source).is_empty()).then(|| {
        config
            .data
            .join(format!("{}.cookies", session_service(source)))
    })
}

fn has_session(config: &Config, settings: &Settings, source: &str) -> bool {
    session_path(config, source).is_some_and(|path| path.is_file())
        || (session_service(source) == "youtube" && !settings.browser.is_empty())
}

fn folder_for<'a>(settings: &'a Settings, url: &str, mode: &str) -> Option<&'a str> {
    let source = source_key(url);
    [
        format!("source/{source}/{mode}"),
        format!("source/{source}"),
        format!("kind/{mode}"),
    ]
    .iter()
    .find_map(|key| settings.folders.get(key).map(String::as_str))
}

fn source_folder(url: &str) -> String {
    if let Some((_, label)) = SOURCES.iter().find(|(id, _)| *id == source_key(url)) {
        return if *label == "X / Twitter" {
            "X".into()
        } else {
            (*label).into()
        };
    }
    Url::parse(url)
        .ok()
        .and_then(|url| {
            url.host_str()
                .map(|host| safe_name(host.trim_start_matches("www.")))
        })
        .unwrap_or_else(|| "Other".into())
}

fn download_subfolder(url: &str, mode: &str, use_default_root: bool) -> String {
    let kind = match mode {
        "audio" => "Audio",
        "image" => "Photo",
        "thumbnail" => "Covers",
        _ => "Video",
    };
    let source = source_folder(url);
    if use_default_root {
        format!("Zuwwiks Downloader/{source}/{kind}")
    } else {
        format!("{source}/{kind}")
    }
}

fn publication_started(job: &Job) -> bool {
    cfg!(target_os = "linux") && job.flat && staging(job).join(".publish.json").is_file()
}

fn now_id() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64
}

fn validate_url(raw: &str) -> Result<Url> {
    let url = Url::parse(raw.trim()).map_err(|_| "Enter a valid URL".to_owned())?;
    if !matches!(url.scheme(), "http" | "https")
        || url.host_str().is_none()
        || !url.username().is_empty()
        || url.password().is_some()
    {
        return Err("Only HTTP and HTTPS media links are supported".into());
    }
    Ok(url)
}

fn safe_name(value: &str) -> String {
    let name: String = value
        .chars()
        .take(120)
        .map(|ch| {
            if ch.is_control() || matches!(ch, '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|')
            {
                '_'
            } else {
                ch
            }
        })
        .collect();
    let mut name = name;
    while name.len() > 160 {
        name.pop();
    }
    let name = name.trim_matches(['.', ' ']);
    if name.is_empty() {
        "Media".into()
    } else {
        name.into()
    }
}

fn staging(job: &Job) -> PathBuf {
    job.directory.join(format!(".zuwwiks-{}.part", job.id))
}

fn destination(job: &Job) -> PathBuf {
    job.directory
        .join(format!("{} [{}]", safe_name(&job.media.title), job.id))
}

fn files_at(directory: &Path) -> Result<Vec<OutputFile>> {
    fn visit(path: &Path, files: &mut Vec<OutputFile>) -> Result<()> {
        for entry in fs::read_dir(path).map_err(|e| e.to_string())? {
            let entry = entry.map_err(|e| e.to_string())?;
            let metadata = entry.metadata().map_err(|e| e.to_string())?;
            if entry.file_type().map_err(|e| e.to_string())?.is_symlink() {
                continue;
            }
            if metadata.is_dir() {
                if !entry.file_name().to_string_lossy().starts_with('.') {
                    visit(&entry.path(), files)?;
                }
            } else if metadata.is_file() {
                let name = entry.file_name().to_string_lossy().into_owned();
                if name.ends_with(".part")
                    || name.ends_with(".ytdl")
                    || name.ends_with(".validator")
                    || name.starts_with('.')
                {
                    continue;
                }
                files.push(OutputFile::from_path(&entry.path())?);
            }
        }
        Ok(())
    }
    let mut files = Vec::new();
    visit(directory, &mut files)?;
    files.sort_by(|a, b| a.path.cmp(&b.path));
    if files.is_empty() {
        return Err("No media files were produced".into());
    }
    Ok(files)
}

impl Store {
    fn save_settings(&mut self, settings: Settings) -> Result<()> {
        self.db
            .execute(
                "INSERT OR REPLACE INTO settings(id,data) VALUES (1,?1)",
                [serde_json::to_string(&settings).map_err(|error| error.to_string())?],
            )
            .map_err(|error| error.to_string())?;
        self.settings = settings;
        self.revision += 1;
        self.settings_revision = self.revision;
        Ok(())
    }

    fn save_job(&self, job: &Job) -> Result<()> {
        self.db
            .execute(
                "INSERT OR REPLACE INTO jobs (id, data) VALUES (?1, ?2)",
                params![
                    job.id,
                    serde_json::to_string(job).map_err(|e| e.to_string())?
                ],
            )
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    fn replace_job(&mut self, mut job: Job) -> Result<()> {
        job.version = self.revision + 1;
        self.save_job(&job)?;
        if let Some(existing) = self.jobs.iter_mut().find(|item| item.id == job.id) {
            *existing = job;
        } else {
            self.jobs.insert(0, job);
            self.job_order_revision = self.revision + 1;
        }
        self.revision += 1;
        Ok(())
    }

    fn log(&mut self, level: &'static str, source: &str, message: &str, job: Option<u64>) {
        const LIMIT: usize = 200;
        // Extractor diagnostics may contain signed media links or private share URLs.
        let message = message
            .split_whitespace()
            .map(|word| if word.contains("://") { "[URL]" } else { word })
            .collect::<Vec<_>>()
            .join(" ");
        if self.logs.len() == LIMIT {
            self.logs.pop_back();
        }
        self.logs.push_front(LogEntry {
            time: now_id(),
            level,
            source: source.into(),
            message: message.chars().take(600).collect(),
            job,
        });
        self.revision += 1;
        self.log_revision = self.revision;
    }
}

impl Engine {
    pub fn open(config: Config) -> Result<Self> {
        fs::create_dir_all(&config.data).map_err(|e| e.to_string())?;
        fs::set_permissions(&config.data, fs::Permissions::from_mode(0o700))
            .map_err(|e| e.to_string())?;
        fs::create_dir_all(&config.output).map_err(|e| e.to_string())?;
        for entry in fs::read_dir(&config.data)
            .map_err(|e| e.to_string())?
            .flatten()
        {
            if entry
                .file_name()
                .to_string_lossy()
                .starts_with(".browser-cookies-")
            {
                let _ = fs::remove_file(entry.path());
            }
        }
        let db = Connection::open(config.data.join("downloads.db")).map_err(|e| e.to_string())?;
        db.execute_batch("PRAGMA journal_mode=WAL; PRAGMA synchronous=FULL;
            CREATE TABLE IF NOT EXISTS jobs(id INTEGER PRIMARY KEY, data TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS settings(id INTEGER PRIMARY KEY CHECK(id=1), data TEXT NOT NULL);")
            .map_err(|e| e.to_string())?;
        let stored: Option<String> = db
            .query_row("SELECT data FROM settings WHERE id=1", [], |row| row.get(0))
            .optional()
            .map_err(|e| e.to_string())?;
        let mut settings: Settings = stored
            .map(|s| serde_json::from_str(&s))
            .transpose()
            .map_err(|e| e.to_string())?
            .unwrap_or_default();
        if settings.output.as_os_str().is_empty() {
            settings.output = config.output.clone();
        }
        let jobs = {
            let mut query = db
                .prepare("SELECT data FROM jobs ORDER BY id DESC")
                .map_err(|e| e.to_string())?;
            let rows = query
                .query_map([], |row| row.get::<_, String>(0))
                .map_err(|e| e.to_string())?;
            let mut jobs = Vec::new();
            for row in rows {
                let mut job: Job = serde_json::from_str(&row.map_err(|e| e.to_string())?)
                    .map_err(|e| e.to_string())?;
                for file in &mut job.files {
                    if file.kind.is_empty() {
                        file.classify(&job.options.mode);
                    }
                }
                jobs.push(job);
            }
            jobs
        };
        let revision = jobs.iter().map(|job| job.version).max().unwrap_or(0) + 1;
        let mut store = Store {
            db,
            settings,
            jobs,
            probe: Probe {
                state: "idle".into(),
                ..Probe::default()
            },
            probe_id: 0,
            probe_cancel: None,
            account_import: None,
            account_error: String::new(),
            active: HashMap::new(),
            network: config.network,
            closing: false,
            problem: String::new(),
            revision,
            job_order_revision: revision,
            probe_revision: revision,
            settings_revision: revision,
            log_revision: 0,
            logs: VecDeque::new(),
        };
        // Jobs interrupted before a commit are recovered from the completed directory.
        for job in &store.jobs {
            if job.status == Status::Completed && publication_started(job) {
                let _ = fs::remove_dir_all(staging(job));
            }
        }
        let interrupted: Vec<_> = store
            .jobs
            .iter()
            .filter(|job| job.status.running() || job.status == Status::Queued)
            .cloned()
            .collect();
        for mut job in interrupted {
            if publication_started(&job) {
                job.status = Status::Queued;
            } else if destination(&job).is_dir() {
                match files_at(&destination(&job)) {
                    Ok(files) => {
                        job.files = files;
                        for file in &mut job.files {
                            file.classify(&job.options.mode);
                        }
                        job.status = Status::Completed;
                    }
                    Err(error) => {
                        job.status = Status::Failed;
                        job.error = error;
                    }
                }
            } else if job.status == Status::Cancelling {
                let _ = fs::remove_dir_all(staging(&job));
                job.status = Status::Cancelled;
            } else if job.status.running() {
                job.status = Status::Paused;
            }
            store.replace_job(job)?;
        }
        let highest = store.jobs.first().map_or(0, |job| job.id);
        let shared = Arc::new(Shared {
            config,
            store: Mutex::new(store),
            changed: Condvar::new(),
            next_id: AtomicU64::new(now_id().max(highest + 1)),
        });
        let workers = (0..3)
            .map(|_| {
                let shared = Arc::clone(&shared);
                thread::spawn(move || worker_loop(shared))
            })
            .collect();
        Ok(Self { shared, workers })
    }

    pub fn request(&self, request: &Value) -> Result<Value> {
        let operation = request
            .get("op")
            .and_then(Value::as_str)
            .ok_or("Missing operation")?;
        let service = || {
            request
                .get("source")
                .and_then(Value::as_str)
                .unwrap_or("youtube")
        };
        match operation {
            "snapshot" => Ok(self.snapshot_since(
                request.get("since").and_then(Value::as_u64),
                request.get("incremental").and_then(Value::as_bool) == Some(true),
            )),
            "logs" => Ok(json!(self.shared.store.lock().unwrap().logs)),
            "clear_logs" => {
                let mut store = self.shared.store.lock().unwrap();
                if !store.logs.is_empty() {
                    store.logs.clear();
                    store.revision += 1;
                    store.log_revision = store.revision;
                }
                Ok(json!({}))
            }
            "probe" => {
                let url = validate_url(string(request, "url")?)?;
                let auth = request
                    .get("auth")
                    .and_then(Value::as_bool)
                    .unwrap_or(false);
                if auth
                    && !has_session(
                        &self.shared.config,
                        &self.shared.store.lock().unwrap().settings,
                        source_key(url.as_str()),
                    )
                {
                    return Err("Connect an account for this source in Settings".into());
                }
                self.probe(url, auth);
                Ok(json!({}))
            }
            "clear_probe" => {
                let mut store = self.shared.store.lock().unwrap();
                if let Some(stop) = store.probe_cancel.take() {
                    stop.store(true, Ordering::Relaxed);
                }
                store.probe_id += 1;
                store.probe = Probe {
                    state: "idle".into(),
                    ..Probe::default()
                };
                store.revision += 1;
                store.probe_revision = store.revision;
                Ok(json!({}))
            }
            "enqueue" => self.enqueue(request),
            "control" => self.control(request),
            "settings" => self.settings(request),
            "clear_recent" => {
                let mut store = self.shared.store.lock().unwrap();
                let mut settings = store.settings.clone();
                settings.recent_after = store.jobs.iter().map(|job| job.id).max().unwrap_or(0);
                store.save_settings(settings)?;
                Ok(json!({}))
            }
            "folder" => self.folder(request),
            "forget_file" => self.forget_file(request),
            "import_cookies" => self.import_cookies(service(), string(request, "path")?),
            "import_browser" => self.import_browser(service(), string(request, "browser")?),
            "remove_cookies" => {
                let mut store = self.shared.store.lock().unwrap();
                let file = session_path(&self.shared.config, service())
                    .ok_or("Select a supported source")?;
                if file.exists() {
                    fs::remove_file(file).map_err(|e| e.to_string())?;
                }
                if session_service(service()) == "youtube" && !store.settings.browser.is_empty() {
                    let mut settings = store.settings.clone();
                    settings.browser.clear();
                    store.save_settings(settings)?;
                }
                if let Some(stop) = store.account_import.take() {
                    stop.store(true, Ordering::Relaxed);
                }
                store.account_error.clear();
                store.revision += 1;
                Ok(json!({}))
            }
            "network" => {
                let allowed = request
                    .get("allowed")
                    .and_then(Value::as_bool)
                    .ok_or("Missing network state")?;
                let mut store = self.shared.store.lock().unwrap();
                if store.network != allowed {
                    store.network = allowed;
                    if !allowed {
                        let running: Vec<_> = store
                            .jobs
                            .iter()
                            .filter(|job| {
                                matches!(job.status, Status::Downloading | Status::Processing)
                            })
                            .cloned()
                            .collect();
                        for mut job in running {
                            job.status = Status::Queued;
                            store.replace_job(job.clone())?;
                            if let Some(stop) = store.active.get(&job.id) {
                                stop.store(true, Ordering::Relaxed);
                            }
                        }
                    }
                    store.revision += 1;
                    self.shared.changed.notify_all();
                }
                Ok(json!({}))
            }
            "export_pending" | "exported" => {
                let id = request
                    .get("id")
                    .and_then(Value::as_u64)
                    .ok_or("Missing download ID")?;
                let path = string(request, "path")?;
                let uri = string(request, "uri")?;
                let mut store = self.shared.store.lock().unwrap();
                let mut job = store
                    .jobs
                    .iter()
                    .find(|job| job.id == id)
                    .cloned()
                    .ok_or("Unknown download")?;
                let file = job
                    .files
                    .iter_mut()
                    .find(|file| file.path == path)
                    .ok_or("Unknown output file")?;
                if operation == "export_pending" {
                    file.pending_uri = uri.into();
                } else {
                    file.uri = uri.into();
                    file.pending_uri.clear();
                    if let Some(name) = request.get("name").and_then(Value::as_str) {
                        file.name = name.into();
                    }
                }
                file.container_uri = request
                    .get("container_uri")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .into();
                store.replace_job(job)?;
                Ok(json!({}))
            }
            "wallpaper_color" => wallpaper_color(request),
            "palette" => Ok(palette(
                string(request, "color")?,
                request
                    .get("dark")
                    .and_then(Value::as_bool)
                    .unwrap_or(false),
            )?),
            _ => Err(format!("Unknown operation: {operation}")),
        }
    }

    #[cfg(test)]
    fn snapshot(&self) -> Value {
        self.snapshot_since(None, false)
    }

    fn snapshot_since(&self, since: Option<u64>, incremental: bool) -> Value {
        let store = self.shared.store.lock().unwrap();
        if since == Some(store.revision) {
            return Value::Null;
        }
        let incremental_since = since.filter(|revision| incremental && *revision < store.revision);
        let job_updates_since =
            incremental_since.filter(|revision| *revision >= store.job_order_revision);
        let jobs: Vec<_> = store
            .jobs
            .iter()
            .filter(|job| job_updates_since.is_none_or(|revision| job.version > revision))
            .collect();
        let accounts: Vec<_> = SOURCES
            .iter()
            .filter_map(|(id, label)| {
                if session_service(id) != *id {
                    return None;
                }
                let domain = session_domains(id).first()?;
                Some(
                    json!({"id":id, "label":label, "url":format!("https://{domain}"),
                        "connected":has_session(&self.shared.config, &store.settings, id)}),
                )
            })
            .collect();
        let mut snapshot = json!({
            "jobs": jobs, "partial_jobs": job_updates_since.is_some(),
            "sources": SOURCES,
            "revision": store.revision, "error": store.problem, "network": store.network,
            "log_revision": store.log_revision,
            "connected": accounts.iter().any(|account| account["connected"] == true), "accounts": accounts,
            "account_importing": store.account_import.is_some(), "account_error": store.account_error,
            "busy": store.account_import.is_some() || store.probe.state == "loading" || !store.active.is_empty() || (store.network && store.jobs.iter().any(|job| job.status == Status::Queued)),
        });
        if incremental_since.is_none_or(|revision| revision < store.probe_revision) {
            snapshot["probe"] = json!(store.probe);
        }
        if incremental_since.is_none_or(|revision| revision < store.settings_revision) {
            snapshot["settings"] = json!(store.settings);
        }
        snapshot
    }

    fn probe(&self, url: Url, auth: bool) {
        let source = source_label(url.as_str());
        let (id, stop, settings) = {
            let mut store = self.shared.store.lock().unwrap();
            if let Some(stop) = store.probe_cancel.take() {
                stop.store(true, Ordering::Relaxed);
            }
            let stop = Arc::new(AtomicBool::new(false));
            store.probe_cancel = Some(Arc::clone(&stop));
            store.probe_id += 1;
            store.probe = Probe {
                state: "loading".into(),
                url: url.to_string(),
                ..Probe::default()
            };
            store.revision += 1;
            store.probe_revision = store.revision;
            store.log("info", source, "Analyzing link", None);
            (store.probe_id, stop, store.settings.clone())
        };
        let shared = Arc::clone(&self.shared);
        thread::spawn(move || {
            let result = if let Some(result) = direct::spotify(&url).or_else(|| direct::probe(&url))
            {
                result
            } else {
                let mut media = None;
                let request = worker_request(
                    &shared.config,
                    &settings,
                    url.as_str(),
                    auth,
                    json!({"action": "probe"}),
                );
                process::run(
                    &shared.config,
                    &request,
                    &stop,
                    Some(Duration::from_secs(150)),
                    |event| {
                        if let process::Event::Media { media: found } = event {
                            media = Some(*found);
                        }
                    },
                )
                .and_then(|_| media.ok_or("No media information was returned".into()))
            };
            let mut store = shared.store.lock().unwrap();
            if store.probe_id != id || store.closing {
                return;
            }
            store.probe_cancel = None;
            match result {
                Ok(media) => {
                    if media.audio_preview_only {
                        store.log(
                            "warning",
                            source,
                            "SoundCloud only offers a preview for this track.",
                            None,
                        );
                    } else {
                        store.log("info", source, "Link analyzed", None);
                    }
                    store.probe.state = "ready".into();
                    store.probe.media = Some(media);
                }
                Err(error) => {
                    store.log("error", source, &error, None);
                    store.probe.state = "error".into();
                    store.probe.error = error;
                }
            }
            store.revision += 1;
            store.probe_revision = store.revision;
        });
    }

    fn enqueue(&self, request: &Value) -> Result<Value> {
        let options: Options =
            serde_json::from_value(request.get("options").cloned().unwrap_or(json!({})))
                .map_err(|e| e.to_string())?;
        options.validate()?;
        let mut store = self.shared.store.lock().unwrap();
        let mut media = store
            .probe
            .media
            .clone()
            .filter(|media| {
                request
                    .get("url")
                    .and_then(Value::as_str)
                    .is_none_or(|url| url == media.url)
            })
            .ok_or("Analyze the link before downloading")?;
        if media.kind == "spotify" {
            return Err("Spotify links provide metadata and a link to listen on Spotify".into());
        }
        if media.audio_preview_only && options.mode != "thumbnail" {
            return Err("SoundCloud only offers a preview for this track.".into());
        }
        if media.kind == "image" && options.mode != "image" && options.mode != "thumbnail" {
            return Err("Choose an image format for this collection".into());
        }
        if options.auth
            && !has_session(&self.shared.config, &store.settings, source_key(&media.url))
        {
            return Err("Connect an account for this source in Settings".into());
        }
        media.formats.clear();
        media.items.clear();
        let id = self.shared.next_id.fetch_add(1, Ordering::Relaxed);
        let mode = if options.mode == "thumbnail" {
            "image"
        } else {
            &options.mode
        };
        let specific = folder_for(&store.settings, &media.url, mode);
        let default = store.settings.folders.get("default").map(String::as_str);
        let source_folder = if specific.is_some() {
            String::new()
        } else {
            download_subfolder(&media.url, &options.mode, default.is_none())
        };
        let rule = specific.or(default);
        let (directory, publish_to) = if cfg!(target_os = "android") {
            (store.settings.output.clone(), rule.unwrap_or("").to_owned())
        } else {
            (
                rule.map(PathBuf::from)
                    .unwrap_or_else(|| store.settings.output.clone())
                    .join(&source_folder),
                String::new(),
            )
        };
        let job = Job {
            id,
            media,
            options,
            status: Status::Queued,
            progress: Progress::default(),
            error: String::new(),
            warning: String::new(),
            directory,
            publish_to,
            source_folder,
            title_filename: true,
            flat: true,
            version: 0,
            files: Vec::new(),
        };
        store.replace_job(job)?;
        self.shared.changed.notify_all();
        Ok(json!({"id": id}))
    }

    fn control(&self, request: &Value) -> Result<Value> {
        let id = request
            .get("id")
            .and_then(Value::as_u64)
            .ok_or("Missing download ID")?;
        let action = string(request, "action")?;
        let mut store = self.shared.store.lock().unwrap();
        let mut job = store
            .jobs
            .iter()
            .find(|job| job.id == id)
            .cloned()
            .ok_or("Unknown download")?;
        let active = store.active.contains_key(&id);
        match action {
            "pause" if job.status.running() || job.status == Status::Queued => {
                job.status = if active {
                    Status::Pausing
                } else {
                    Status::Paused
                };
            }
            "cancel"
                if job.status != Status::Completed
                    && job.status != Status::Cancelled
                    && !publication_started(&job) =>
            {
                job.status = if active {
                    Status::Cancelling
                } else {
                    Status::Cancelled
                };
                if !active && staging(&job).exists() {
                    fs::remove_dir_all(staging(&job)).map_err(|e| e.to_string())?;
                }
            }
            "resume" if matches!(job.status, Status::Paused | Status::Failed) => {
                job.status = Status::Queued;
                job.error.clear();
            }
            "remove"
                if !active
                    && !publication_started(&job)
                    && matches!(
                        job.status,
                        Status::Completed | Status::Cancelled | Status::Failed
                    ) =>
            {
                if job.status == Status::Failed && staging(&job).exists() {
                    fs::remove_dir_all(staging(&job)).map_err(|e| e.to_string())?;
                }
                store
                    .db
                    .execute("DELETE FROM jobs WHERE id=?1", [id])
                    .map_err(|e| e.to_string())?;
                store.jobs.retain(|job| job.id != id);
                store.revision += 1;
                store.job_order_revision = store.revision;
                return Ok(json!({}));
            }
            _ => return Err("This action is unavailable for the current download".into()),
        }
        store.replace_job(job)?;
        if matches!(action, "pause" | "cancel") {
            if let Some(stop) = store.active.get(&id) {
                stop.store(true, Ordering::Relaxed);
            }
        }
        self.shared.changed.notify_all();
        Ok(json!({}))
    }

    fn settings(&self, request: &Value) -> Result<Value> {
        let mut store = self.shared.store.lock().unwrap();
        let mut settings = serde_json::to_value(&store.settings).map_err(|e| e.to_string())?;
        let updates = request
            .get("values")
            .and_then(Value::as_object)
            .ok_or("Missing settings")?;
        for (key, value) in updates {
            if settings.get(key).is_some() && !matches!(key.as_str(), "folders" | "recent_after") {
                settings[key] = value.clone();
            }
        }
        let settings: Settings = serde_json::from_value(settings).map_err(|e| e.to_string())?;
        if !(1..=3).contains(&settings.parallel)
            || settings.rate > 1_000_000
            || !matches!(settings.theme.as_str(), "system" | "light" | "dark")
            || !matches!(settings.language.as_str(), "system" | "en" | "ru" | "uk")
            || !matches!(
                settings.browser.as_str(),
                "" | "firefox" | "chromium" | "chrome" | "brave" | "vivaldi" | "edge"
            )
        {
            return Err("Invalid settings".into());
        }
        fs::create_dir_all(&settings.output).map_err(|e| e.to_string())?;
        store.save_settings(settings)?;
        self.shared.changed.notify_all();
        Ok(json!({}))
    }

    fn folder(&self, request: &Value) -> Result<Value> {
        let key = string(request, "key")?;
        let path = string(request, "path")?;
        let components: Vec<_> = key.split('/').collect();
        let valid_source = |value: &str| SOURCES.iter().any(|(source, _)| *source == value);
        let valid_kind = |value: &str| matches!(value, "video" | "audio" | "image");
        if !match components.as_slice() {
            ["default"] => true,
            ["kind", kind] => valid_kind(kind),
            ["source", source] => valid_source(source),
            ["source", source, kind] => valid_source(source) && valid_kind(kind),
            _ => false,
        } {
            return Err("Invalid folder rule".into());
        }
        let mut store = self.shared.store.lock().unwrap();
        let mut settings = store.settings.clone();
        if path.is_empty() {
            settings.folders.remove(key);
        } else {
            if cfg!(target_os = "android") {
                if !path.starts_with("content://") {
                    return Err("Select a folder through Android Files".into());
                }
            } else {
                if !Path::new(path).is_absolute() {
                    return Err("Select an absolute path".into());
                }
                fs::create_dir_all(path).map_err(|error| error.to_string())?;
            }
            settings.folders.insert(key.into(), path.into());
        }
        store.save_settings(settings)?;
        Ok(json!({}))
    }

    fn forget_file(&self, request: &Value) -> Result<Value> {
        let id = request
            .get("id")
            .and_then(Value::as_u64)
            .ok_or("Missing download ID")?;
        let path = string(request, "path")?;
        let mut store = self.shared.store.lock().unwrap();
        let mut job = store
            .jobs
            .iter()
            .find(|job| job.id == id && job.status == Status::Completed)
            .cloned()
            .ok_or("Unknown completed download")?;
        let index = job
            .files
            .iter()
            .position(|file| file.path == path)
            .ok_or("Unknown output file")?;
        job.files.remove(index);
        store.replace_job(job)?;
        Ok(json!({}))
    }

    fn import_browser(&self, service: &str, browser: &str) -> Result<Value> {
        if cfg!(target_os = "android") {
            return Err("Share an exported cookie file with the app".into());
        }
        if !matches!(
            browser,
            "firefox" | "chromium" | "chrome" | "brave" | "vivaldi" | "edge"
        ) {
            return Err("Choose a supported browser".into());
        }
        let target =
            session_path(&self.shared.config, service).ok_or("Select a supported source")?;
        let domains = session_domains(service);
        let stop = Arc::new(AtomicBool::new(false));
        {
            let mut store = self.shared.store.lock().unwrap();
            if store.account_import.is_some() {
                return Err("Browser import is already running".into());
            }
            store.account_import = Some(Arc::clone(&stop));
            store.account_error.clear();
            store.revision += 1;
        }
        let shared = Arc::clone(&self.shared);
        let path = shared.config.data.join(format!(
            ".browser-cookies-{}",
            self.shared.next_id.fetch_add(1, Ordering::Relaxed)
        ));
        let request =
            json!({"action":"import_browser", "browser":browser, "path":path, "domains":domains});
        thread::spawn(move || {
            let result = process::run(
                &shared.config,
                &request,
                &stop,
                Some(Duration::from_secs(30)),
                |_| {},
            );
            let mut store = shared.store.lock().unwrap();
            if store
                .account_import
                .as_ref()
                .is_some_and(|current| Arc::ptr_eq(current, &stop))
            {
                if !store.closing && !stop.load(Ordering::Relaxed) {
                    let imported = result
                        .and_then(|_| fs::rename(&path, target).map_err(|error| error.to_string()));
                    if let Err(error) = imported {
                        store.account_error = error;
                    }
                }
                store.account_import = None;
                store.revision += 1;
            }
            let _ = fs::remove_file(path);
        });
        Ok(json!({}))
    }

    fn import_cookies(&self, service: &str, path: &str) -> Result<Value> {
        use std::io::{Read, Write};
        let target =
            session_path(&self.shared.config, service).ok_or("Select a supported source")?;
        let domains = session_domains(service);
        let mut bytes = Vec::new();
        fs::File::open(path)
            .and_then(|file| file.take(8 * 1024 * 1024 + 1).read_to_end(&mut bytes))
            .map_err(|e| e.to_string())?;
        if bytes.len() > 8 * 1024 * 1024 {
            return Err("Cookie file is too large".into());
        }
        let text = std::str::from_utf8(&bytes).map_err(|_| "Invalid cookie file")?;
        if !(text.starts_with("# Netscape HTTP Cookie File")
            || text.starts_with("# HTTP Cookie File"))
        {
            return Err("Select a Netscape-format cookies.txt file".into());
        }
        let mut selected = String::from("# Netscape HTTP Cookie File\n");
        let mut count = 0;
        for line in text.lines() {
            let domain = line
                .split('\t')
                .next()
                .unwrap_or("")
                .trim_start_matches("#HttpOnly_")
                .trim_start_matches('.');
            let domain = domain.to_ascii_lowercase();
            if domains.iter().any(|site| {
                domain == *site
                    || domain
                        .strip_suffix(site)
                        .is_some_and(|prefix| prefix.ends_with('.'))
            }) && line.split('\t').count() == 7
            {
                selected.push_str(line);
                selected.push('\n');
                count += 1;
            }
        }
        if count == 0 {
            return Err("The file contains no cookies for the selected source".into());
        }
        let mut store = self.shared.store.lock().unwrap();
        let temporary = target.with_extension("tmp");
        let mut file = fs::OpenOptions::new()
            .create(true)
            .truncate(true)
            .write(true)
            .mode(0o600)
            .open(&temporary)
            .map_err(|e| e.to_string())?;
        file.write_all(selected.as_bytes())
            .and_then(|_| file.sync_all())
            .map_err(|e| e.to_string())?;
        fs::rename(temporary, target).map_err(|e| e.to_string())?;
        if let Some(stop) = store.account_import.take() {
            stop.store(true, Ordering::Relaxed);
        }
        store.account_error.clear();
        store.revision += 1;
        Ok(json!({"count": count}))
    }
}

impl Drop for Engine {
    fn drop(&mut self) {
        {
            let mut store = self.shared.store.lock().unwrap();
            store.closing = true;
            for target in store.active.values() {
                target.store(true, Ordering::Relaxed);
            }
            if let Some(target) = &store.probe_cancel {
                target.store(true, Ordering::Relaxed);
            }
            if let Some(target) = &store.account_import {
                target.store(true, Ordering::Relaxed);
            }
            self.shared.changed.notify_all();
        }
        for worker in self.workers.drain(..) {
            let _ = worker.join();
        }
    }
}

fn worker_request(
    config: &Config,
    settings: &Settings,
    url: &str,
    auth: bool,
    mut request: Value,
) -> Value {
    request["url"] = json!(url);
    request["ffmpeg"] = json!(config.ffmpeg);
    request["js_runtime"] = json!(config.js_runtime);
    request["rate"] = json!(settings.rate);
    if auth {
        let service = source_key(url);
        if let Some(cookie) = session_path(config, service).filter(|file| file.is_file()) {
            request["cookies"] = json!(cookie);
        } else if session_service(service) == "youtube" && !settings.browser.is_empty() {
            request["browser"] = json!(settings.browser);
        }
    }
    request
}

fn worker_loop(shared: Arc<Shared>) {
    loop {
        let (job, stop, settings) = {
            let mut store = shared.store.lock().unwrap();
            loop {
                if store.closing {
                    return;
                }
                if store.network && store.active.len() < store.settings.parallel {
                    let candidate = store
                        .jobs
                        .iter()
                        .rev()
                        .find(|job| {
                            job.status == Status::Queued && !store.active.contains_key(&job.id)
                        })
                        .cloned();
                    if let Some(mut job) = candidate {
                        job.status = Status::Downloading;
                        job.progress.message = "Starting".into();
                        let id = job.id;
                        if let Err(error) = store.replace_job(job.clone()) {
                            store.problem = error;
                            store = shared
                                .changed
                                .wait_timeout(store, Duration::from_secs(2))
                                .unwrap()
                                .0;
                            continue;
                        }
                        let stop = Arc::new(AtomicBool::new(false));
                        store.active.insert(id, Arc::clone(&stop));
                        store.log("info", source_label(&job.media.url), "Starting", Some(id));
                        break (job, stop, store.settings.clone());
                    }
                }
                store = shared.changed.wait(store).unwrap();
            }
        };
        let result = run_job(&shared, &job, &stop, &settings);
        let mut store = shared.store.lock().unwrap();
        store.active.remove(&job.id);
        let Some(mut current) = store.jobs.iter().find(|item| item.id == job.id).cloned() else {
            continue;
        };
        match result {
            Ok((files, warning)) => {
                current.warning = warning;
                current.status = Status::Completed;
                current.files = files;
                for file in &mut current.files {
                    file.classify(&current.options.mode);
                }
                current.progress.message = "Completed".into();
            }
            Err(error) if stop.load(Ordering::Relaxed) && !publication_started(&current) => {
                current.progress.speed = 0.0;
                if current.status == Status::Cancelling {
                    match fs::remove_dir_all(staging(&current)) {
                        Ok(()) => current.status = Status::Cancelled,
                        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
                            current.status = Status::Cancelled
                        }
                        Err(e) => {
                            current.status = Status::Failed;
                            current.error = e.to_string();
                        }
                    }
                } else if current.status != Status::Queued {
                    current.status = Status::Paused;
                }
                if store.closing && current.status != Status::Cancelled {
                    current.status = Status::Paused;
                }
                if current.status == Status::Failed && current.error.is_empty() {
                    current.error = error;
                }
            }
            Err(error) => {
                current.status = Status::Failed;
                current.error = error;
            }
        }
        current.progress.speed = 0.0;
        let source = source_label(&current.media.url);
        let (level, message) = match current.status {
            Status::Failed => ("error", current.error.as_str()),
            Status::Completed if !current.warning.is_empty() => {
                ("warning", current.warning.as_str())
            }
            Status::Completed => ("info", "Completed"),
            Status::Cancelled => ("info", "Cancelled"),
            Status::Paused => ("info", "Paused"),
            _ => ("info", "Interrupted"),
        };
        store.log(level, source, message, Some(current.id));
        let cleanup = current.status == Status::Completed && publication_started(&current);
        match store.replace_job(current) {
            Ok(()) if cleanup => {
                let _ = fs::remove_dir_all(staging(&job));
            }
            Err(error) => {
                store.problem = format!("Cannot save download state: {error}");
                store.revision += 1;
            }
            _ => {}
        }
        shared.changed.notify_all();
    }
}

fn run_job(
    shared: &Shared,
    job: &Job,
    stop: &AtomicBool,
    settings: &Settings,
) -> Result<(Vec<OutputFile>, String)> {
    let directory = staging(job);
    let mut warning = String::new();
    let final_directory = destination(job);
    #[cfg(target_os = "linux")]
    if publication_started(job) {
        return publish::finish(&directory, &job.directory, job.id, warning);
    }
    if final_directory.is_dir() {
        return files_at(&final_directory).map(|files| (files, warning));
    }
    fs::create_dir_all(&directory).map_err(|e| e.to_string())?;
    let mut image_title = None;
    let mut last = Instant::now() - Duration::from_secs(1);
    let mut on_progress = |progress: Progress| {
        if last.elapsed() < Duration::from_millis(180) && progress.message != "Processing" {
            return;
        }
        last = Instant::now();
        let mut store = shared.store.lock().unwrap();
        let revision = store.revision + 1;
        if let Some(current) = store.jobs.iter_mut().find(|item| item.id == job.id) {
            if !matches!(current.status, Status::Downloading | Status::Processing) {
                return;
            }
            current.status = if progress.message == "Processing" {
                Status::Processing
            } else {
                Status::Downloading
            };
            current.progress = progress;
            current.version = revision;
            store.revision = revision;
        }
    };
    let config = &shared.config;
    #[cfg(target_os = "linux")]
    let resolved = ffmpeg::prepare(config, job, stop, &mut on_progress)?;
    #[cfg(target_os = "linux")]
    let config = resolved.as_ref().unwrap_or(config);
    if job.media.direct
        && job.options.mode == job.media.kind
        && (job.options.format == "original" || job.media.kind == "image")
    {
        direct::download(
            &job.media,
            &directory,
            settings.rate,
            stop,
            &mut on_progress,
        )?;
    } else {
        let request = worker_request(
            config,
            settings,
            &job.media.url,
            job.options.auth,
            json!({"action": "download", "directory": directory, "options": job.options, "media_count": job.media.count,
                "download_url": job.media.download_url, "gallery_video": job.media.gallery_video,
                "thumbnail": job.media.thumbnail, "title": job.media.title,
                "title_filename": job.title_filename}),
        );
        process::run(config, &request, stop, None, |event| match event {
            process::Event::Progress { progress } => on_progress(progress),
            process::Event::Notice { message } => warning = message,
            process::Event::ImageTitle { title } => image_title = Some(title),
            _ => {}
        })?;
    }
    if matches!(job.options.mode.as_str(), "image" | "thumbnail") {
        images::finish(
            config,
            &directory,
            &job.options,
            image_title.as_deref(),
            stop,
            on_progress,
        )?;
    }
    if stop.load(Ordering::Relaxed) {
        return Err("Interrupted".into());
    }
    files_at(&directory)?;
    let covers = directory.join(".covers");
    if covers.is_dir() {
        fs::remove_dir_all(covers).map_err(|error| error.to_string())?;
    }
    let archive = directory.join(".download-archive");
    if archive.is_file() {
        fs::remove_file(archive).map_err(|error| error.to_string())?;
    }
    #[cfg(target_os = "linux")]
    if job.flat {
        return publish::finish(&directory, &job.directory, job.id, warning);
    }
    fs::rename(&directory, &final_directory).map_err(|e| e.to_string())?;
    files_at(&final_directory).map(|files| (files, warning))
}

fn string<'a>(request: &'a Value, key: &str) -> Result<&'a str> {
    request
        .get(key)
        .and_then(Value::as_str)
        .ok_or_else(|| format!("Missing {key}"))
}

fn palette(color: &str, dark: bool) -> Result<Value> {
    use material_colors::{color::Argb, theme::ThemeBuilder};
    let hex = color.trim_start_matches('#');
    let value = u32::from_str_radix(hex, 16).map_err(|_| "Invalid accent color")?;
    if hex.len() != 6 {
        return Err("Invalid accent color".into());
    }
    let theme = ThemeBuilder::with_source(Argb::from_u32(0xff000000 | value)).build();
    let scheme = if dark {
        theme.schemes.dark
    } else {
        theme.schemes.light
    };
    let encoded = serde_json::to_value(scheme).map_err(|e| e.to_string())?;
    let mut colors = serde_json::Map::new();
    for (name, argb) in encoded.as_object().ok_or("Invalid palette")? {
        let red = argb["red"].as_u64().ok_or("Invalid color")?;
        let green = argb["green"].as_u64().ok_or("Invalid color")?;
        let blue = argb["blue"].as_u64().ok_or("Invalid color")?;
        colors.insert(
            name.clone(),
            json!(format!("#{red:02x}{green:02x}{blue:02x}")),
        );
    }
    Ok(Value::Object(colors))
}

fn wallpaper_color(request: &Value) -> Result<Value> {
    use material_colors::{
        color::Argb,
        quantize::{Quantizer, QuantizerCelebi},
        score::Score,
    };
    let values = request["pixels"].as_array().ok_or("No wallpaper pixels")?;
    if values.is_empty() || values.len() > 16384 {
        return Err("Invalid wallpaper sample".into());
    }
    let pixels: Vec<_> = values
        .iter()
        .filter_map(|pixel| pixel.as_u64())
        .map(|value| Argb::from_u32(value as u32))
        .collect();
    if pixels.is_empty() {
        return Err("No wallpaper pixels".into());
    }
    let result = QuantizerCelebi::quantize(&pixels, 64);
    let color = Score::score(&result.color_to_count, Some(1), None, Some(true))[0];
    Ok(json!({"color": format!("#{:02x}{:02x}{:02x}", color.red, color.green, color.blue)}))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_links_and_quality() {
        assert!(validate_url("https://youtu.be/example").is_ok());
        assert!(validate_url("file:///etc/passwd").is_err());
        assert!(validate_url("https://user:pass@example.com/").is_err());
        let options = Options {
            mode: "audio".into(),
            format: "mp4".into(),
            ..Options::default()
        };
        assert!(options.validate().is_err());
        assert_eq!(safe_name("../some/file"), "_some_file");
    }

    #[test]
    fn generates_material_palette() {
        let value = palette("#625b71", false).unwrap();
        assert!(value.is_object());
        assert!(palette("#bad", true).is_err());
    }
    #[test]
    fn folder_rules_follow_source_and_media_type() {
        let settings = Settings {
            folders: [
                ("default", "/downloads"),
                ("kind/audio", "/music"),
                ("source/youtube", "/youtube"),
                ("source/youtube/audio", "/youtube/audio"),
            ]
            .into_iter()
            .map(|(key, path)| (key.into(), path.into()))
            .collect(),
            ..Settings::default()
        };
        assert_eq!(
            folder_for(&settings, "https://youtu.be/test", "audio"),
            Some("/youtube/audio")
        );
        assert_eq!(
            folder_for(
                &settings,
                "https://www.youtube.com/playlist?list=test",
                "video"
            ),
            Some("/youtube")
        );
        assert_eq!(
            folder_for(
                &settings,
                "https://music.youtube.com/playlist?list=test",
                "audio"
            ),
            Some("/music")
        );
        assert_eq!(folder_for(&settings, "https://pin.it/test", "image"), None);
        assert_eq!(
            download_subfolder("https://youtu.be/test", "video", true),
            "Zuwwiks Downloader/YouTube/Video"
        );
        assert_eq!(
            download_subfolder("https://pin.it/test", "thumbnail", false),
            "Pinterest/Covers"
        );
        assert_eq!(
            source_key("https://evil.example/redirect?host=youtube.com"),
            "other"
        );
    }

    #[test]
    fn queue_pauses_resumes_and_recovers_completed_files() {
        let root = std::env::temp_dir().join(format!(
            "zuwwiks-core-test-{}-{}",
            std::process::id(),
            now_id()
        ));
        fs::create_dir_all(&root).unwrap();
        let script = root.join("worker.py");
        fs::write(&script, r#"
import json, pathlib, sys, time
r = json.load(sys.stdin)
def emit(event): print(json.dumps(event), flush=True)
if r["action"] == "probe":
    emit({"type":"media", "media":{"url":r["url"],"title":"Fixture","kind":"video","source":"test"}})
else:
    path = pathlib.Path(r["directory"])
    part = path / "fixture.part"
    for i in range(60):
        part.write_bytes(b"fixture")
        emit({"type":"progress","bytes":i,"total":60,"message":"Downloading"})
        time.sleep(.025)
    part.rename(path / "fixture.mp4")
emit({"type":"done"})
"#).unwrap();
        let config = Config {
            data: root.join("data"),
            output: root.join("output"),
            network: true,
            python: "python3".into(),
            script,
            modules: root.clone(),
            environment: Default::default(),
            ffmpeg: None,
            ffmpeg_bin: None,
            #[cfg(target_os = "linux")]
            ffmpeg_cache: None,
            js_runtime: None,
        };
        let engine = Engine::open(config.clone()).unwrap();
        let cookies = root.join("session.txt");
        fs::write(
            &cookies,
            concat!(
                "# Netscape HTTP Cookie File\n",
                ".x.com\tTRUE\t/\tTRUE\t0\tfixture\tx-only\n",
                ".youtube.com\tTRUE\t/\tTRUE\t0\tfixture\tyoutube-only\n"
            ),
        )
        .unwrap();
        engine
            .request(&json!({"op":"import_cookies", "source":"x", "path":cookies}))
            .unwrap();
        let stored = fs::read_to_string(config.data.join("x.cookies")).unwrap();
        assert!(stored.contains("x-only"));
        assert!(!stored.contains("youtube-only"));
        assert!(!config.data.join("youtube.cookies").exists());
        let request = worker_request(
            &config,
            &Settings::default(),
            "https://x.com/example",
            true,
            json!({}),
        );
        assert_eq!(request["cookies"], json!(config.data.join("x.cookies")));
        assert!(worker_request(
            &config,
            &Settings::default(),
            "https://youtu.be/example",
            true,
            json!({})
        )
        .get("cookies")
        .is_none());
        engine
            .request(&json!({"op":"remove_cookies", "source":"x"}))
            .unwrap();
        assert!(!config.data.join("x.cookies").exists());
        let wait_for = |engine: &Engine, check: &dyn Fn(&Value) -> bool| {
            let start = Instant::now();
            loop {
                let snapshot = engine.snapshot();
                if check(&snapshot) {
                    return snapshot;
                }
                assert!(
                    start.elapsed() < Duration::from_secs(8),
                    "Timed out: {snapshot}"
                );
                thread::sleep(Duration::from_millis(25));
            }
        };
        engine
            .request(&json!({"op":"probe","url":"https://example.com/watch"}))
            .unwrap();
        let analyzed = wait_for(&engine, &|s| s["probe"]["state"] == "ready");
        let id = engine
            .request(&json!({"op":"enqueue","options":{"mode":"video"}}))
            .unwrap()["id"]
            .as_u64()
            .unwrap();
        let started = engine
            .request(&json!({"op":"snapshot", "since":analyzed["revision"], "incremental":true}))
            .unwrap();
        assert_eq!(started["partial_jobs"], false);
        assert_eq!(started["jobs"][0]["id"], id);
        let progressing = wait_for(&engine, &|s| {
            s["jobs"][0]["progress"]["bytes"].as_u64().unwrap_or(0) > 0
                && s["revision"].as_u64().unwrap() > started["revision"].as_u64().unwrap()
        });
        let update = engine
            .request(&json!({"op":"snapshot", "since":started["revision"], "incremental":true}))
            .unwrap();
        assert_eq!(update["partial_jobs"], true);
        assert_eq!(update["jobs"][0]["id"], id);
        assert!(update.get("probe").is_none());
        assert!(update.get("settings").is_none());
        assert!(update["revision"].as_u64().unwrap() >= progressing["revision"].as_u64().unwrap());
        engine
            .request(&json!({"op":"control","id":id,"action":"pause"}))
            .unwrap();
        wait_for(&engine, &|s| s["jobs"][0]["status"] == "paused");
        engine
            .request(&json!({"op":"control","id":id,"action":"resume"}))
            .unwrap();
        let finished = wait_for(&engine, &|s| s["jobs"][0]["status"] == "completed");
        let path = finished["jobs"][0]["files"][0]["path"].as_str().unwrap();
        assert_eq!(fs::read(path).unwrap(), b"fixture");
        let logs = engine.request(&json!({"op":"logs"})).unwrap();
        assert_eq!(logs[0]["message"], "Completed");
        assert_eq!(logs[0]["job"], id);
        engine.request(&json!({"op":"clear_logs"})).unwrap();
        assert_eq!(engine.request(&json!({"op":"logs"})).unwrap(), json!([]));
        let cleared_logs = engine
            .request(&json!({"op":"snapshot", "since":finished["revision"], "incremental":true}))
            .unwrap();
        assert_ne!(cleared_logs["log_revision"], finished["log_revision"]);
        assert_eq!(cleared_logs["jobs"], json!([]));
        drop(engine);
        let reopened = Engine::open(config).unwrap();
        let restored = reopened.snapshot();
        assert_eq!(restored["jobs"][0]["status"], "completed");
        reopened.request(&json!({"op":"clear_recent"})).unwrap();
        let settings_update = reopened
            .request(&json!({"op":"snapshot", "since":restored["revision"], "incremental":true}))
            .unwrap();
        assert_eq!(settings_update["settings"]["recent_after"], id);
        assert_eq!(settings_update["jobs"], json!([]));
        let history = reopened.snapshot();
        assert_eq!(history["settings"]["recent_after"], id);
        assert!(Path::new(path).is_file());
        assert_eq!(history["jobs"].as_array().unwrap().len(), 1);
        reopened
            .request(&json!({"op":"forget_file", "id":id, "path":path}))
            .unwrap();
        assert!(reopened.snapshot()["jobs"][0]["files"]
            .as_array()
            .unwrap()
            .is_empty());
        reopened
            .request(&json!({"op":"control", "id":id, "action":"remove"}))
            .unwrap();
        let removed = reopened
            .request(&json!({"op":"snapshot", "since":history["revision"], "incremental":true}))
            .unwrap();
        assert_eq!(removed["partial_jobs"], false);
        assert_eq!(removed["jobs"], json!([]));
        reopened.request(&json!({"op":"clear_probe"})).unwrap();
        let cleared = reopened
            .request(&json!({"op":"snapshot", "since":removed["revision"], "incremental":true}))
            .unwrap();
        assert_eq!(cleared["partial_jobs"], true);
        assert_eq!(cleared["probe"]["state"], "idle");
        drop(reopened);
        fs::remove_dir_all(root).unwrap();
    }
}
