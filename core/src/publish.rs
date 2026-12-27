use crate::{files_at, model::OutputFile, safe_name, Result};
use serde::{Deserialize, Serialize};
use std::{
    ffi::CString,
    fs,
    io::ErrorKind,
    os::unix::{ffi::OsStrExt, fs::MetadataExt},
    path::{Path, PathBuf},
};

#[derive(Serialize, Deserialize)]
struct Entry {
    source: PathBuf,
    target: String,
}

#[derive(Serialize, Deserialize)]
struct Manifest {
    warning: String,
    entries: Vec<Entry>,
}

const NAME: &str = ".publish.json";

pub fn started(stage: &Path) -> bool {
    stage.join(NAME).is_file()
}

fn save(stage: &Path, manifest: &Manifest) -> Result<()> {
    use std::io::Write;
    let temporary = stage.join(".publish.tmp");
    let mut file = fs::File::create(&temporary).map_err(|error| error.to_string())?;
    serde_json::to_writer(&mut file, manifest).map_err(|error| error.to_string())?;
    file.flush()
        .and_then(|_| file.sync_all())
        .map_err(|error| error.to_string())?;
    fs::rename(temporary, stage.join(NAME)).map_err(|error| error.to_string())
}

fn same_file(source: &Path, target: &Path) -> bool {
    match (fs::metadata(source), fs::symlink_metadata(target)) {
        (Ok(source), Ok(target)) => source.dev() == target.dev() && source.ino() == target.ino(),
        _ => false,
    }
}

fn place(source: &Path, target: &Path) -> std::io::Result<()> {
    match fs::hard_link(source, target) {
        Ok(()) => Ok(()),
        Err(error)
            if matches!(
                error.raw_os_error(),
                Some(libc::EOPNOTSUPP | libc::EPERM | libc::ENOSYS)
            ) =>
        {
            rename_noreplace(source, target)
        }
        Err(error) => Err(error),
    }
}

fn rename_noreplace(source: &Path, target: &Path) -> std::io::Result<()> {
    let c_path = |path: &Path| {
        CString::new(path.as_os_str().as_bytes())
            .map_err(|_| std::io::Error::from(ErrorKind::InvalidInput))
    };
    let source = c_path(source)?;
    let target = c_path(target)?;
    // The libc wrapper may be unavailable in a musl toolchain.
    let status = unsafe {
        libc::syscall(
            libc::SYS_renameat2,
            libc::AT_FDCWD,
            source.as_ptr(),
            libc::AT_FDCWD,
            target.as_ptr(),
            libc::RENAME_NOREPLACE,
        )
    };
    if status == 0 {
        Ok(())
    } else {
        Err(std::io::Error::last_os_error())
    }
}

fn with_suffix(name: &str, suffix: &str) -> String {
    let path = Path::new(name);
    let stem = safe_name(
        path.file_stem()
            .and_then(|part| part.to_str())
            .unwrap_or(name),
    );
    match path.extension().and_then(|part| part.to_str()) {
        Some(extension) => format!("{stem} {suffix}.{extension}"),
        None => format!("{stem} {suffix}"),
    }
}

pub fn finish(
    stage: &Path,
    folder: &Path,
    id: u64,
    warning: String,
) -> Result<(Vec<OutputFile>, String)> {
    let mut manifest = if started(stage) {
        let reader = fs::File::open(stage.join(NAME)).map_err(|error| error.to_string())?;
        serde_json::from_reader(reader).map_err(|error| error.to_string())?
    } else {
        let mut entries = Vec::new();
        for file in files_at(stage)? {
            let relative = Path::new(&file.path)
                .strip_prefix(stage)
                .map_err(|error| error.to_string())?;
            entries.push(Entry {
                source: relative.to_owned(),
                target: file.name,
            });
        }
        let manifest = Manifest { warning, entries };
        save(stage, &manifest)?;
        manifest
    };
    let mut outputs = Vec::with_capacity(manifest.entries.len());
    for index in 0..manifest.entries.len() {
        let source = stage.join(&manifest.entries[index].source);
        let name = source
            .file_name()
            .and_then(|name| name.to_str())
            .ok_or("Invalid output filename")?;
        let mut attempt = 0;
        loop {
            let target = folder.join(&manifest.entries[index].target);
            if same_file(&source, &target) || (!source.exists() && target.is_file()) {
                outputs.push(OutputFile::from_path(&target)?);
                break;
            }
            match place(&source, &target) {
                Ok(()) => {
                    outputs.push(OutputFile::from_path(&target)?);
                    break;
                }
                Err(error) if error.kind() == ErrorKind::AlreadyExists => {
                    attempt += 1;
                    let suffix = if attempt == 1 {
                        format!("[{id}]")
                    } else {
                        format!("[{id}-{attempt}]")
                    };
                    let next = with_suffix(name, &suffix);
                    if manifest.entries[index].target == next {
                        continue;
                    }
                    manifest.entries[index].target = next;
                    save(stage, &manifest)?;
                }
                Err(error) => return Err(error.to_string()),
            }
        }
    }
    Ok((outputs, manifest.warning))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rename_fallback_keeps_an_existing_destination() {
        let root = std::env::temp_dir().join(format!(
            "zuwwiks-rename-{}-{}",
            std::process::id(),
            crate::now_id()
        ));
        fs::create_dir(&root).unwrap();
        let source = root.join("new.mp4");
        let target = root.join("saved.mp4");
        fs::write(&source, b"new").unwrap();
        fs::write(&target, b"saved").unwrap();
        assert_eq!(
            rename_noreplace(&source, &target).unwrap_err().kind(),
            ErrorKind::AlreadyExists
        );
        assert_eq!(fs::read(&target).unwrap(), b"saved");
        assert!(source.is_file());
        fs::remove_file(&target).unwrap();
        rename_noreplace(&source, &target).unwrap();
        assert_eq!(fs::read(&target).unwrap(), b"new");
        assert!(!source.exists());
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn flattens_files_without_overwriting_and_recovers_the_same_paths() {
        let root = std::env::temp_dir().join(format!(
            "zuwwiks-publish-{}-{}",
            std::process::id(),
            crate::now_id()
        ));
        let stage = root.join(".test.part");
        fs::create_dir_all(stage.join("nested")).unwrap();
        fs::write(root.join("track.mp4"), b"existing").unwrap();
        fs::write(stage.join("track.mp4"), b"first").unwrap();
        fs::write(stage.join("nested/track.mp4"), b"second").unwrap();
        fs::write(stage.join("nested/track.cover.jpg"), b"cover").unwrap();
        let (files, _) = finish(&stage, &root, 15, String::new()).unwrap();
        assert_eq!(files.len(), 3);
        assert!(files
            .iter()
            .all(|file| Path::new(&file.path).parent() == Some(root.as_path())));
        assert_eq!(fs::read(root.join("track.mp4")).unwrap(), b"existing");
        let (recovered, _) = finish(&stage, &root, 15, String::new()).unwrap();
        assert_eq!(
            files.iter().map(|f| &f.path).collect::<Vec<_>>(),
            recovered.iter().map(|f| &f.path).collect::<Vec<_>>()
        );
        assert_eq!(fs::read_dir(&root).unwrap().count(), 5);
        fs::remove_dir_all(root).unwrap();
    }
}
