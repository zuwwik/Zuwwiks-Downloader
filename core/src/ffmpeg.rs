use crate::{
    direct,
    model::{Config, Job, Progress},
    Result,
};
use flate2::read::GzDecoder;
use ring::digest;
use serde::Deserialize;
use std::{
    collections::BTreeMap,
    fs::{self, File, OpenOptions, TryLockError},
    io::{self, Read},
    os::unix::fs::PermissionsExt,
    path::Path,
    process::Command,
    sync::{
        atomic::{AtomicBool, Ordering},
        OnceLock,
    },
    thread,
    time::Duration,
};

#[derive(Deserialize)]
struct Build {
    sha256: String,
}

#[derive(Deserialize)]
struct Manifest {
    version: String,
    builds: BTreeMap<String, Build>,
}

pub fn prepare(
    config: &Config,
    job: &Job,
    stop: &AtomicBool,
    mut progress: impl FnMut(Progress),
) -> Result<Option<Config>> {
    let Some(cache) = &config.ffmpeg_cache else {
        return Ok(None);
    };
    let options = &job.options;
    let requires_tool = match options.mode.as_str() {
        "image" | "thumbnail" => options.format != "original" || options.image_width != 0,
        _ => !job.media.direct || options.format != "original",
    };
    if !requires_tool {
        return Ok(None);
    }
    let host_has_encoder = config.ffmpeg_bin.as_deref().is_some_and(|path| {
        let required = match options.format.as_str() {
            "mp3" => Some("libmp3lame"),
            "opus" => Some("libopus"),
            "webp" => Some("libwebp"),
            _ => None,
        };
        required.is_none_or(|encoder| {
            installed_encoders(path)
                .split_ascii_whitespace()
                .any(|word| word == encoder)
        })
    });
    if host_has_encoder {
        return Ok(None);
    }
    let manifest: Manifest = serde_json::from_str(include_str!("../../engines/ffmpeg-builds.json"))
        .map_err(|error| error.to_string())?;
    let build = manifest
        .builds
        .get(std::env::consts::ARCH)
        .ok_or("Install FFmpeg and ffprobe with your system package manager")?;
    let parent = cache.parent().ok_or("Invalid FFmpeg cache directory")?;
    let directory = parent.join(format!("ffmpeg-{}", manifest.version));
    if !available(&directory) {
        install(&directory, build, stop, &mut progress)?;
    }
    let mut resolved = config.clone();
    resolved.ffmpeg = Some(directory.to_string_lossy().into_owned());
    resolved.ffmpeg_bin = Some(directory.join("ffmpeg").to_string_lossy().into_owned());
    let path = config
        .environment
        .get("PATH")
        .map(std::ffi::OsString::from)
        .or_else(|| std::env::var_os("PATH"))
        .unwrap_or_default();
    let path_entries = std::iter::once(directory).chain(std::env::split_paths(&path));
    if let Ok(path) = std::env::join_paths(path_entries) {
        resolved
            .environment
            .insert("PATH".into(), path.to_string_lossy().into_owned());
    }
    Ok(Some(resolved))
}

fn available(directory: &Path) -> bool {
    ["ffmpeg", "ffprobe"].iter().all(|name| {
        fs::metadata(directory.join(name))
            .is_ok_and(|entry| entry.is_file() && entry.permissions().mode() & 0o111 != 0)
    })
}

fn install(
    directory: &Path,
    build: &Build,
    stop: &AtomicBool,
    mut progress: impl FnMut(Progress),
) -> Result<()> {
    let mut partial = directory.as_os_str().to_os_string();
    partial.push(".download");
    let partial = std::path::PathBuf::from(partial);
    fs::create_dir_all(&partial).map_err(|error| error.to_string())?;
    let lock = OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(false)
        .open(partial.join("install.lock"))
        .map_err(|error| error.to_string())?;
    loop {
        interrupted(stop)?;
        match lock.try_lock() {
            Ok(()) => break,
            Err(TryLockError::WouldBlock) => thread::sleep(Duration::from_millis(100)),
            Err(error) => return Err(error.to_string()),
        }
    }
    if available(directory) {
        return Ok(());
    }
    let archive = partial.join("ffmpeg.tar.gz");
    if !archive.is_file() {
        let response = direct::agent()
            .get("https://auth.docker.io/token")
            .query("service", "registry.docker.io")
            .query("scope", "repository:mwader/static-ffmpeg:pull")
            .call()
            .map_err(|error| error.to_string())?;
        #[derive(Deserialize)]
        struct RegistryToken {
            token: String,
        }
        let token: RegistryToken = serde_json::from_reader(response.into_reader().take(32 * 1024))
            .map_err(|error| error.to_string())?;
        let authorization = format!("Bearer {}", token.token);
        let url = format!(
            "https://registry-1.docker.io/v2/mwader/static-ffmpeg/blobs/sha256:{}",
            build.sha256
        );
        direct::transfer(
            &partial,
            "ffmpeg.tar.gz",
            || {
                direct::agent()
                    .get(&url)
                    .set("Authorization", &authorization)
            },
            0,
            stop,
            |mut update| {
                update.message = "Downloading FFmpeg".into();
                progress(update);
            },
        )?;
    }
    if checksum(&archive, stop)? != build.sha256 {
        fs::remove_file(&archive).map_err(|error| error.to_string())?;
        return Err("The FFmpeg download failed checksum verification".into());
    }
    let staged = partial.join("bin");
    remove_directory(&staged).map_err(|error| error.to_string())?;
    fs::create_dir(&staged).map_err(|error| error.to_string())?;
    unpack(&archive, &staged, stop)?;
    if !available(&staged) {
        return Err("The FFmpeg package is incomplete".into());
    }
    interrupted(stop)?;
    remove_directory(directory).map_err(|error| error.to_string())?;
    fs::rename(staged, directory).map_err(|error| error.to_string())?;
    fs::remove_file(archive).map_err(|error| error.to_string())
}

fn remove_directory(path: &Path) -> io::Result<()> {
    match fs::remove_dir_all(path) {
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(()),
        result => result,
    }
}

fn checksum(path: &Path, stop: &AtomicBool) -> Result<String> {
    let mut file = File::open(path).map_err(|error| error.to_string())?;
    let mut digest = digest::Context::new(&digest::SHA256);
    let mut block = [0; 64 * 1024];
    loop {
        interrupted(stop)?;
        let size = file.read(&mut block).map_err(|error| error.to_string())?;
        if size == 0 {
            break;
        }
        digest.update(&block[..size]);
    }
    Ok(digest
        .finish()
        .as_ref()
        .iter()
        .map(|byte| format!("{byte:02x}"))
        .collect())
}

fn unpack(archive: &Path, directory: &Path, stop: &AtomicBool) -> Result<()> {
    let input = File::open(archive).map_err(|error| error.to_string())?;
    let mut archive = tar::Archive::new(GzDecoder::new(input));
    for entry in archive.entries().map_err(|error| error.to_string())? {
        interrupted(stop)?;
        let mut entry = entry.map_err(|error| error.to_string())?;
        if !entry.header().entry_type().is_file() {
            continue;
        }
        let path = entry.path().map_err(|error| error.to_string())?;
        let name = match path.to_str() {
            Some("ffmpeg") => "ffmpeg",
            Some("ffprobe") => "ffprobe",
            _ => continue,
        };
        let mut file = File::create_new(directory.join(name)).map_err(|error| error.to_string())?;
        io::copy(&mut entry, &mut file).map_err(|error| error.to_string())?;
        file.set_permissions(fs::Permissions::from_mode(0o755))
            .map_err(|error| error.to_string())?;
    }
    Ok(())
}

fn interrupted(stop: &AtomicBool) -> Result<()> {
    if stop.load(Ordering::Relaxed) {
        Err("Interrupted".into())
    } else {
        Ok(())
    }
}

fn installed_encoders(path: &str) -> &str {
    static ENCODERS: OnceLock<String> = OnceLock::new();
    ENCODERS.get_or_init(|| {
        Command::new(path)
            .args(["-hide_banner", "-encoders"])
            .output()
            .ok()
            .filter(|output| output.status.success())
            .map(|output| String::from_utf8_lossy(&output.stdout).into_owned())
            .unwrap_or_default()
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use flate2::{write::GzEncoder, Compression};

    #[test]
    fn rejects_corrupt_archives_and_installs_only_the_verified_tools() {
        let root = std::env::temp_dir().join(format!(
            "zuwwiks-ffmpeg-{}-{}",
            std::process::id(),
            crate::now_id()
        ));
        let directory = root.join("ffmpeg-9.1-1");
        let pending = root.join("ffmpeg-9.1-1.download");
        fs::create_dir_all(&pending).unwrap();
        let archive = pending.join("ffmpeg.tar.gz");
        let mut tar = tar::Builder::new(GzEncoder::new(
            File::create(&archive).unwrap(),
            Compression::fast(),
        ));
        for name in ["ffmpeg", "ffprobe", "unrelated"] {
            let payload = name.as_bytes();
            let mut header = tar::Header::new_gnu();
            header.set_mode(0o644);
            header.set_size(payload.len() as u64);
            header.set_cksum();
            tar.append_data(&mut header, name, payload).unwrap();
        }
        tar.into_inner().unwrap().finish().unwrap();
        let stop = AtomicBool::new(false);
        let backup = fs::read(&archive).unwrap();
        let mut build = Build {
            sha256: String::new(),
        };
        assert!(install(&directory, &build, &stop, |_| {})
            .unwrap_err()
            .contains("checksum"));
        assert!(!archive.exists());
        assert!(!directory.exists());
        fs::write(&archive, backup).unwrap();
        build.sha256 = checksum(&archive, &stop).unwrap();
        install(&directory, &build, &stop, |_| {}).unwrap();
        assert!(available(&directory));
        assert_eq!(fs::read(directory.join("ffmpeg")).unwrap(), b"ffmpeg");
        assert_eq!(fs::read(directory.join("ffprobe")).unwrap(), b"ffprobe");
        assert!(!directory.join("unrelated").exists());
        assert!(!archive.exists());
        fs::remove_dir_all(root).unwrap();
    }
}
