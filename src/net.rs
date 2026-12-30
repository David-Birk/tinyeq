//! WebSocket-Server für die App (`ws://<tiny>:7070/ws`), Pegel-Push und
//! verzögertes Speichern des Zustands.
//!
//! App → Server: dieselben JSON-Anfragen wie über den Unix-Socket.
//! Server → App: `{"event":"state",…}` nach jeder Änderung, `{"event":"presets",…}`
//! beim Verbinden und wenn sich die Preset-Liste ändert, `{"event":"meters",…}`
//! mit 20 Hz, `{"event":"error",…}` bei ungültigen Anfragen.

use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::thread;
use std::time::Duration;

use anyhow::{Context, Result};
use axum::extract::ws::{Message, WebSocket, WebSocketUpgrade};
use axum::extract::State;
use axum::response::Response;
use axum::routing::get;
use axum::Router;
use futures_util::stream::SplitSink;
use futures_util::{SinkExt, StreamExt};
use tokio::sync::watch;

use crate::control;
use crate::dsp;
use crate::protocol::{Event, Meters, Request, UpdateStatus};
use crate::shared::{AntiClipMemory, Shared};
use crate::state::{self, EqState, Presets};
use crate::update;

const METER_INTERVAL: Duration = Duration::from_millis(50);
/// Länger als Puffer und Glättung, damit ein Schritt wirkt, bevor der nächste folgt.
const ANTI_CLIP_INTERVAL: Duration = Duration::from_millis(100);
const SAVE_DELAY: Duration = Duration::from_millis(500);

static NEXT_CLIENT: AtomicU64 = AtomicU64::new(1);

#[derive(Clone)]
struct App {
    shared: Arc<Shared>,
    meters: watch::Receiver<Meters>,
}

pub fn spawn(shared: Arc<Shared>, port: u16, state_path: PathBuf, presets_path: PathBuf) -> Result<()> {
    let runtime = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .build()?;
    let addr = SocketAddr::from(([0, 0, 0, 0], port));
    let listener = runtime
        .block_on(tokio::net::TcpListener::bind(addr))
        .with_context(|| format!("Port {port} ist belegt"))?;

    thread::Builder::new().name("tinyeq-net".into()).spawn(move || {
        runtime.block_on(async move {
            tokio::spawn(save_on_change(shared.clone(), state_path));
            tokio::spawn(save_presets_on_change(shared.clone(), presets_path));
            tokio::spawn(anti_clip(shared.clone()));
            let (meter_tx, meter_rx) = watch::channel(shared.take_meters());
            tokio::spawn(publish_meters(shared.clone(), meter_tx));

            let app = Router::new()
                .route("/ws", get(upgrade))
                .with_state(App { shared, meters: meter_rx });
            if let Err(e) = axum::serve(listener, app).await {
                eprintln!("WebSocket-Server: {e}");
            }
        })
    })?;
    Ok(())
}

async fn save_on_change(shared: Arc<Shared>, path: PathBuf) {
    let mut changes = shared.changes.subscribe();
    while changes.changed().await.is_ok() {
        // Beim Ziehen kommen viele Änderungen in Folge; erst nach einer Pause schreiben.
        while matches!(tokio::time::timeout(SAVE_DELAY, changes.changed()).await, Ok(Ok(()))) {}
        let state = changes.borrow_and_update().state;
        if let Err(e) = state.save(&path) {
            eprintln!("Speichern nach {} fehlgeschlagen: {e}", path.display());
        }
    }
}

async fn save_presets_on_change(shared: Arc<Shared>, path: PathBuf) {
    let mut presets = shared.presets.subscribe();
    while presets.changed().await.is_ok() {
        let snapshot = presets.borrow_and_update().clone();
        if let Err(e) = state::save_presets(&path, &snapshot) {
            eprintln!("Speichern nach {} fehlgeschlagen: {e}", path.display());
        }
    }
}

async fn anti_clip(shared: Arc<Shared>) {
    let mut tick = tokio::time::interval(ANTI_CLIP_INTERVAL);
    let mut memory = AntiClipMemory::default();
    loop {
        tick.tick().await;
        shared.anti_clip(&mut memory);
    }
}

async fn publish_meters(shared: Arc<Shared>, meters: watch::Sender<Meters>) {
    let mut tick = tokio::time::interval(METER_INTERVAL);
    loop {
        tick.tick().await;
        // Ein Receiver gehört dem Router; erst ab dem zweiten hört eine App zu.
        if meters.receiver_count() > 1 {
            meters.send_replace(shared.take_meters());
        }
    }
}

async fn upgrade(ws: WebSocketUpgrade, State(app): State<App>) -> Response {
    ws.on_upgrade(move |socket| client(socket, app))
}

async fn client(socket: WebSocket, app: App) {
    let id = NEXT_CLIENT.fetch_add(1, Ordering::Relaxed);
    let (mut sink, mut stream) = socket.split();
    let mut changes = app.shared.changes.subscribe();
    let mut presets = app.shared.presets.subscribe();
    let mut meters = app.meters.clone();
    let mut update = app.shared.update.subscribe();

    let initial = changes.borrow_and_update().state;
    let events = {
        let presets = presets.borrow_and_update();
        [daemon_event(&update.borrow_and_update()), presets_event(&presets), state_event(initial, &presets)]
    };
    for event in &events {
        if send(&mut sink, event).await.is_err() {
            return;
        }
    }

    loop {
        let event = tokio::select! {
            msg = stream.next() => match msg {
                Some(Ok(Message::Text(text))) => handle(&app.shared, &text, id),
                Some(Ok(Message::Close(_))) | Some(Err(_)) | None => break,
                Some(Ok(_)) => None,
            },
            changed = changes.changed() => {
                if changed.is_err() {
                    break;
                }
                let change = *changes.borrow_and_update();
                (change.origin != id).then(|| state_event(change.state, &presets.borrow()))
            },
            changed = presets.changed() => {
                if changed.is_err() {
                    break;
                }
                // Danach den Zustand nochmal schicken, weil sich das passende Preset ändern kann.
                let (list, state) = {
                    let presets = presets.borrow_and_update();
                    (presets_event(&presets), state_event(changes.borrow().state, &presets))
                };
                if send(&mut sink, &list).await.is_err() {
                    break;
                }
                Some(state)
            },
            changed = update.changed() => {
                if changed.is_err() {
                    break;
                }
                Some(daemon_event(&update.borrow_and_update()))
            },
            changed = meters.changed() => {
                if changed.is_err() {
                    break;
                }
                let m = *meters.borrow_and_update();
                Some(Event::Meters { peak_db: m.peak_db, clips: m.clips })
            },
        };
        if let Some(event) = event {
            if send(&mut sink, &event).await.is_err() {
                break;
            }
        }
    }
}

fn handle(shared: &Arc<Shared>, text: &str, client: u64) -> Option<Event> {
    let request = match serde_json::from_str::<Request>(text) {
        Ok(request) => request,
        Err(e) => return Some(Event::Error { error: format!("Ungültige Anfrage: {e}") }),
    };
    let response = control::execute(shared, &request, client);
    if !response.ok {
        return Some(Event::Error { error: response.error.unwrap_or_default() });
    }
    // Änderungen kommen über `changes`; nur Abfragen brauchen eine direkte Antwort.
    match (request, response.state) {
        (Request::GetState, Some(state)) => Some(state_event(state, &shared.presets.borrow())),
        (Request::ExportPresets, _) => Some(Event::PresetBackup { presets: shared.presets.borrow().clone() }),
        _ => None,
    }
}

fn state_event(state: EqState, presets: &Presets) -> Event {
    Event::State {
        state,
        suggested_preamp: dsp::suggested_preamp(&state, dsp::SAMPLE_RATE),
        preset: state::matching_preset(&state, presets),
    }
}

fn daemon_event(status: &UpdateStatus) -> Event {
    Event::Daemon { version: update::VERSION.into(), update: status.clone() }
}

fn presets_event(presets: &Presets) -> Event {
    Event::Presets { presets: presets.keys().cloned().collect() }
}

async fn send(sink: &mut SplitSink<WebSocket, Message>, event: &Event) -> Result<(), axum::Error> {
    let text = serde_json::to_string(event).expect("Event ist serialisierbar");
    sink.send(Message::Text(text)).await
}
