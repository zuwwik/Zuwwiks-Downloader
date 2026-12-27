use crate::{
    files_at,
    model::{Config, Options, Progress},
    process, Result,
};
use std::{
    ffi::OsStr,
    fs,
    path::{Path, PathBuf},
    sync::atomic::{AtomicBool, Ordering},
};

pub fn finish(
    config: &Config,
    directory: &Path,
    options: &Options,
    title: Option<&str>,
    stop: &AtomicBool,
    mut progress: impl FnMut(Progress),
) -> Result<()> {
    let convert = options.format != "original" || options.image_width != 0;
    if !convert && title.is_none() {
        return Ok(());
    }
    let mut images: Vec<_> = files_at(directory)?
        .into_iter()
        .map(|file| PathBuf::from(file.path))
        .filter(|path| {
            matches!(
                extension(path).to_ascii_lowercase().as_str(),
                "jpg" | "jpeg" | "png" | "webp" | "avif" | "bmp" | "gif"
            )
        })
        .collect();
    if convert && !images.is_empty() {
        progress(Progress {
            message: "Processing".into(),
            ..Progress::default()
        });
        for image in &mut images {
            *image = convert_image(config, image, options, stop)?;
        }
    }
    if let (Some(title), [image]) = (title, images.as_slice()) {
        if stop.load(Ordering::Relaxed) {
            return Err("Interrupted".into());
        }
        let target = image.with_file_name(format!("{title}.{}", extension(image)));
        if target != *image {
            fs::rename(image, target).map_err(|error| error.to_string())?;
        }
    }
    Ok(())
}

fn extension(path: &Path) -> &str {
    path.extension().and_then(OsStr::to_str).unwrap_or_default()
}

fn convert_image(
    config: &Config,
    image: &Path,
    options: &Options,
    stop: &AtomicBool,
) -> Result<PathBuf> {
    let suffix = match options.format.as_str() {
        "original" => extension(image),
        "jpeg" => "jpg",
        format => format,
    };
    let stem = image
        .file_stem()
        .and_then(OsStr::to_str)
        .ok_or("Invalid image filename")?;
    let mut target = image.with_extension(suffix);
    if target == image && options.image_width == 0 {
        return Ok(target);
    }
    if target != image && target.exists() {
        target = image.with_file_name(format!("{stem}_converted.{suffix}"));
        let mut index = 2;
        while target.exists() {
            target = image.with_file_name(format!("{stem}_converted_{index}.{suffix}"));
            index += 1;
        }
    }
    let temporary = image.with_file_name(format!(".{stem}.zuwwiks.{suffix}"));
    match fs::remove_file(&temporary) {
        Ok(()) => {}
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
        Err(error) => return Err(error.to_string()),
    }
    let mut args: Vec<&OsStr> = ["-nostdin", "-v", "error", "-n", "-i"]
        .map(OsStr::new)
        .into();
    args.push(image.as_os_str());
    let scale;
    if options.image_width != 0 {
        scale = format!("scale=w='min(iw,{})':h=-1", options.image_width);
        args.extend([OsStr::new("-vf"), OsStr::new(&scale)]);
    }
    if !matches!(suffix.to_ascii_lowercase().as_str(), "gif" | "webp") {
        args.extend([OsStr::new("-frames:v"), OsStr::new("1")]);
    }
    args.push(temporary.as_os_str());
    if let Err(error) = process::ffmpeg(config, &args, stop) {
        let _ = fs::remove_file(&temporary);
        return Err(error);
    }
    fs::rename(temporary, &target).map_err(|error| error.to_string())?;
    if target != image {
        fs::remove_file(image).map_err(|error| error.to_string())?;
    }
    Ok(target)
}
