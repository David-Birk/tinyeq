//! Steuerung über einen Unix-Socket (`$XDG_RUNTIME_DIR/tinyeq.sock`) für die CLI.

use std::io::{BufRead, BufReader, Write};
use std::os::unix::net::{UnixListener, UnixStream};
use std::path::PathBuf;
use std::sync::atomic::Ordering;
use std::sync::Arc;
use std::{env, fs, thread};

use anyhow::{Context, Result};

use crate::protocol::{self, MeasurePhase, Request, Response};
use crate::shared::{Change, Shared};
use crate::{measure, update};

pub fn socket_path() -> PathBuf {
    env::var_os("XDG_RUNTIME_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(env::temp_dir)
        .join("tinyeq.sock")
}

pub fn spawn_server(shared: Arc<Shared>) -> Result<()> {
    let path = socket_path();
    let _ = fs::remove_file(&path);
    let listener = UnixListener::bind(&path)
        .with_context(|| format!("Socket {} lässt sich nicht anlegen", path.display()))?;

    thread::Builder::new().name("tinyeq-control".into()).spawn(move || {
        for conn in listener.incoming() {
            match conn {
                Ok(stream) => {
                    let shared = shared.clone();
                    thread::spawn(move || {
                        if let Err(e) = serve_client(stream, &shared) {
                            eprintln!("Steuerverbindung: {e:#}");
                        }
                    });
                }
                Err(e) => eprintln!("Steuer-Socket: {e}"),
            }
        }
    })?;
    Ok(())
}

fn serve_client(stream: UnixStream, shared: &Arc<Shared>) -> Result<()> {
    let reader = BufReader::new(stream.try_clone()?);
    let mut writer = stream;
    for line in reader.lines() {
        let line = line?;
        if line.trim().is_empty() {
            continue;
        }
        let response = match serde_json::from_str::<Request>(&line) {
            Ok(request) => execute(shared, &request, 0),
            Err(e) => Response::error(format!("Ungültige Anfrage: {e}")),
        };
        serde_json::to_writer(&mut writer, &response)?;
        writer.write_all(b"\n")?;
    }
    Ok(())
}

/// Wendet eine Anfrage an und verteilt die Änderung. `client` kennzeichnet den Absender
/// (0 = CLI), damit WebSocket-Clients ihre eigenen Regler-Bewegungen nicht zurückbekommen.
pub fn execute(shared: &Arc<Shared>, request: &Request, client: u64) -> Response {
    if *request == Request::Update {
        if shared.measure.borrow().phase == MeasurePhase::Running {
            return Response::error("Erst die Messung abwarten");
        }
        update::start(shared.clone());
    }
    if *request == Request::PinChanged {
        shared.pin_changed.send_replace(());
    }
    match request {
        Request::Measure { input, channel, level } => {
            if let Err(e) = measure::start(shared, input, *channel, *level) {
                return Response::error(e);
            }
        }
        Request::TestTone { input, channel, level } => {
            if let Err(e) = measure::tone(shared, input, *channel, *level) {
                return Response::error(e);
            }
        }
        Request::StopMeasure => shared.measure_stop.store(true, Ordering::Relaxed),
        _ => {}
    }
    let mut state = shared.state.lock().unwrap();
    let mut result = Err(String::new());
    shared.presets.send_if_modified(|presets| {
        result = protocol::apply(&mut state, presets, request);
        matches!(result, Ok(changes) if changes.presets)
    });
    match result {
        Ok(changes) => {
            let snapshot = *state;
            if changes.state {
                shared.dirty.store(true, Ordering::Release);
                let origin = if request.echo_to_origin() { 0 } else { client };
                // Noch unter dem Lock, damit die Änderungen in Reihenfolge ankommen.
                shared.changes.send_replace(Change { state: snapshot, origin });
            }
            drop(state);
            Response::with_state(snapshot, &shared.presets.borrow(), shared.take_meters())
        }
        Err(e) => Response::error(e),
    }
}

/// Client-Seite: eine Anfrage an den laufenden Daemon schicken.
pub fn send(request: &Request) -> Result<Response> {
    let path = socket_path();
    let stream = UnixStream::connect(&path)
        .with_context(|| format!("Keine Verbindung zu {}. Läuft `tinyeq daemon`?", path.display()))?;
    let mut writer = stream.try_clone()?;
    serde_json::to_writer(&mut writer, request)?;
    writer.write_all(b"\n")?;
    let mut line = String::new();
    BufReader::new(stream).read_line(&mut line)?;
    Ok(serde_json::from_str(&line)?)
}
