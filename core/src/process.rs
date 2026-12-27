use crate::model::{Config, Media, Progress};
use serde::Deserialize;
use serde_json::Value;
use std::{
    io::{BufRead, BufReader, Write},
    os::unix::process::CommandExt,
    process::{Command, Stdio},
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc,
    },
    thread,
    time::{Duration, Instant},
};

#[derive(Debug, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum Event {
    Media {
        media: Box<Media>,
    },
    Progress {
        #[serde(flatten)]
        progress: Progress,
    },
    Error {
        message: String,
    },
    Warning {
        message: String,
    },
    Notice {
        message: String,
    },
    ImageTitle {
        title: String,
    },
    Done,
}

pub fn run(
    config: &Config,
    request: &Value,
    cancelled: &AtomicBool,
    timeout: Option<Duration>,
    mut handle: impl FnMut(Event),
) -> Result<(), String> {
    if !config.script.is_file() {
        return Err("Extractor runtime is missing. Run tools/prepare-engines.py.".into());
    }
    let mut child = Command::new(&config.python)
        .arg("-u")
        .arg(&config.script)
        .envs(&config.environment)
        .env("PYTHONPATH", &config.modules)
        .env("PYTHONDONTWRITEBYTECODE", "1")
        .env("PYTHONUTF8", "1")
        .process_group(0)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|error| format!("Cannot start extractor: {error}"))?;

    let write_result = child
        .stdin
        .take()
        .ok_or("Cannot open extractor input")
        .and_then(|mut input| {
            serde_json::to_writer(&mut input, request)
                .map_err(|_| "Cannot write extractor request")?;
            input.flush().map_err(|_| "Cannot flush extractor request")
        });
    if let Err(error) = write_result {
        stop(&mut child);
        return Err(error.into());
    }

    let stdout = child.stdout.take().expect("piped stdout");
    let stderr = child.stderr.take().expect("piped stderr");
    let (send, receive) = mpsc::sync_channel(128);
    let output_reader = thread::spawn(move || {
        for line in BufReader::new(stdout).lines() {
            let Ok(line) = line else { break };
            if let Ok(event) = serde_json::from_str::<Event>(&line) {
                if send.send(event).is_err() {
                    break;
                }
            }
        }
    });
    let error_reader = thread::spawn(move || last_line(stderr));

    let started = Instant::now();
    let mut failure = None;
    let mut warning = None;
    let mut done = false;
    let mut interrupted = false;
    loop {
        if cancelled.load(Ordering::Relaxed)
            || timeout.is_some_and(|limit| started.elapsed() > limit)
        {
            interrupted = true;
            stop(&mut child);
            break;
        }
        match receive.recv_timeout(Duration::from_millis(100)) {
            Ok(Event::Error { message }) => failure = Some(message),
            Ok(Event::Warning { message }) => warning = Some(message),
            Ok(Event::Done) => done = true,
            Ok(event) => handle(event),
            Err(mpsc::RecvTimeoutError::Timeout) => {}
            Err(mpsc::RecvTimeoutError::Disconnected) => break,
        }
    }
    drop(receive);
    let exit = child.wait().map_err(|error| error.to_string())?;
    let _ = output_reader.join();
    let stderr = error_reader.join().unwrap_or_default();

    if interrupted {
        return Err(if cancelled.load(Ordering::Relaxed) {
            "Interrupted"
        } else {
            "Request timed out"
        }
        .into());
    }
    if exit.success() && done {
        return Ok(());
    }
    Err(failure.or(warning).unwrap_or_else(|| {
        if stderr.is_empty() {
            format!("Extractor exited: {exit}")
        } else {
            stderr
        }
    }))
}

pub fn ffmpeg(
    config: &Config,
    args: &[&std::ffi::OsStr],
    cancelled: &AtomicBool,
) -> Result<(), String> {
    if cancelled.load(Ordering::Relaxed) {
        return Err("Interrupted".into());
    }
    let mut child = Command::new(config.ffmpeg_bin.as_deref().unwrap_or("ffmpeg"))
        .args(args)
        .envs(&config.environment)
        .process_group(0)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|error| format!("Cannot start FFmpeg: {error}"))?;
    let stderr = child.stderr.take().expect("piped stderr");
    let (send, receive) = mpsc::sync_channel(1);
    let reader = thread::spawn(move || send.send(last_line(stderr)));
    let result = loop {
        if cancelled.load(Ordering::Relaxed) {
            stop(&mut child);
            break Err("Interrupted".into());
        }
        match receive.recv_timeout(Duration::from_millis(100)) {
            Ok(message) => {
                break match child.wait() {
                    Ok(status) if status.success() => Ok(()),
                    Ok(status) if message.is_empty() => Err(format!("FFmpeg exited: {status}")),
                    Ok(_) => Err(message),
                    Err(error) => Err(error.to_string()),
                };
            }
            Err(mpsc::RecvTimeoutError::Timeout) => {}
            Err(mpsc::RecvTimeoutError::Disconnected) => {
                stop(&mut child);
                break Err("Cannot read FFmpeg output".into());
            }
        }
    };
    let _ = reader.join();
    result
}

fn last_line(reader: impl std::io::Read) -> String {
    BufReader::new(reader)
        .lines()
        .map_while(Result::ok)
        .last()
        .unwrap_or_default()
}

fn stop(child: &mut std::process::Child) {
    // Terminate the complete process group, including FFmpeg and JS helpers.
    unsafe {
        libc::kill(-(child.id() as i32), libc::SIGKILL);
    }
    let _ = child.wait();
}
