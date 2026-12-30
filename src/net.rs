//! WebSocket-Server für die App (`wss://<rechner>:7070/ws`), Koppeln per PIN, Pegel-Push und
//! verzögertes Speichern des Zustands.
//!
//! App → Server: dieselben JSON-Anfragen wie über den Unix-Socket.
//! Server → App: `{"event":"state",…}` nach jeder Änderung, `{"event":"presets",…}`
//! beim Verbinden und wenn sich die Preset-Liste ändert, `{"event":"meters",…}`
//! mit 20 Hz, `{"event":"error",…}` bei ungültigen Anfragen.

use std::io;
use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::thread;
use std::time::Duration;

use anyhow::{Context, Result};
use axum::extract::ws::{Message, WebSocket, WebSocketUpgrade};
use axum::extract::connect_info::Connected;
use axum::extract::{ConnectInfo, State};
use axum::http::{header, HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::serve::{IncomingStream, Listener};
use axum::routing::get;
use axum::Router;
use futures_util::stream::{SplitSink, SplitStream};
use futures_util::{SinkExt, StreamExt};
use serde::Deserialize;
use tokio::io::{AsyncRead, AsyncWrite};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::{mpsc, watch};
use tokio_rustls::rustls::ServerConfig;
use tokio_rustls::TlsAcceptor;

use crate::auth::{self, Auth};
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
const HANDSHAKE_TIME: Duration = Duration::from_secs(10);
/// Reicht für Hunderte Presets beim Import.
const MAX_MESSAGE: usize = 4 * 1024 * 1024;

static NEXT_CLIENT: AtomicU64 = AtomicU64::new(1);

#[derive(Clone)]
struct App {
    shared: Arc<Shared>,
    meters: watch::Receiver<Meters>,
    auth: Arc<Auth>,
}

trait Stream: AsyncRead + AsyncWrite + Unpin + Send {}
impl<T: AsyncRead + AsyncWrite + Unpin + Send> Stream for T {}

/// Nimmt TLS und Klartext auf demselben Port an. Klartext gibt es nur für Apps vor der PIN,
/// solange keine gesetzt ist; das entscheidet `upgrade`.
struct Incoming {
    ready: mpsc::Receiver<(Box<dyn Stream>, Peer)>,
}

#[derive(Clone, Copy, Debug)]
struct Peer {
    tls: bool,
}

impl Listener for Incoming {
    type Io = Box<dyn Stream>;
    type Addr = Peer;

    async fn accept(&mut self) -> (Self::Io, Peer) {
        match self.ready.recv().await {
            Some(connection) => connection,
            None => std::future::pending().await,
        }
    }

    fn local_addr(&self) -> io::Result<Peer> {
        Ok(Peer { tls: true })
    }
}

impl Connected<IncomingStream<'_, Incoming>> for Peer {
    fn connect_info(stream: IncomingStream<'_, Incoming>) -> Self {
        *stream.remote_addr()
    }
}

/// Eigene Aufgabe pro Verbindung, damit eine langsame die anderen nicht aufhält.
async fn accept(listener: TcpListener, tls: Arc<ServerConfig>, ready: mpsc::Sender<(Box<dyn Stream>, Peer)>) {
    let tls = TlsAcceptor::from(tls);
    loop {
        let stream = match listener.accept().await {
            Ok((stream, _)) => stream,
            Err(e) => {
                eprintln!("Verbindung: {e}");
                tokio::time::sleep(Duration::from_secs(1)).await;
                continue;
            }
        };
        let (tls, ready) = (tls.clone(), ready.clone());
        tokio::spawn(async move {
            if let Ok(Ok(connection)) = tokio::time::timeout(HANDSHAKE_TIME, handshake(stream, tls)).await {
                let _ = ready.send(connection).await;
            }
        });
    }
}

async fn handshake(stream: TcpStream, tls: TlsAcceptor) -> io::Result<(Box<dyn Stream>, Peer)> {
    let _ = stream.set_nodelay(true);
    let mut first = [0];
    stream.peek(&mut first).await?;
    // 0x16: So beginnt jeder TLS-Handshake, HTTP dagegen mit einem Buchstaben.
    Ok(if first[0] == 0x16 {
        (Box::new(tls.accept(stream).await?), Peer { tls: true })
    } else {
        (Box::new(stream), Peer { tls: false })
    })
}

pub fn spawn(shared: Arc<Shared>, port: u16, state_path: PathBuf, presets_path: PathBuf, auth_path: PathBuf) -> Result<()> {
    let (tls, fingerprint) = auth::tls(auth_path.parent().unwrap_or(Path::new(".")))?;
    let auth = Arc::new(Auth::new(auth_path, fingerprint));
    match auth.has_pin() {
        Ok(true) => {}
        Ok(false) => eprintln!("Keine PIN gesetzt: Jeder im Netz kann den EQ verstellen. Setzen mit: tinyeq pin"),
        Err(e) => eprintln!("{e:#}. Die App kommt erst nach einer neuen PIN wieder herein: tinyeq pin"),
    }
    let runtime = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .build()?;
    let addr = SocketAddr::from(([0, 0, 0, 0], port));
    let listener = runtime
        .block_on(TcpListener::bind(addr))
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
                .with_state(App { shared, meters: meter_rx, auth });
            let (ready_tx, ready) = mpsc::channel(16);
            tokio::spawn(accept(listener, tls, ready_tx));
            let app = app.into_make_service_with_connect_info::<Peer>();
            if let Err(e) = axum::serve(Incoming { ready }, app).await {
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

async fn upgrade(
    ws: WebSocketUpgrade,
    ConnectInfo(peer): ConnectInfo<Peer>,
    headers: HeaderMap,
    State(app): State<App>,
) -> Response {
    // Ist die PIN-Datei unlesbar, bleibt die Tür zu.
    if !peer.tls && app.auth.has_pin().unwrap_or(true) {
        return StatusCode::UPGRADE_REQUIRED.into_response();
    }
    let key = headers
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok()?.strip_prefix("Bearer ").map(str::to_owned));
    ws.max_message_size(MAX_MESSAGE).on_upgrade(move |socket| client(socket, app, key))
}

/// Ohne PIN darf jeder, sonst nur ein gekoppeltes Gerät.
fn allowed(auth: &Auth, key: Option<&str>) -> bool {
    match auth.has_pin() {
        Ok(false) => true,
        Ok(true) => key.is_some_and(|k| auth.knows(k)),
        Err(e) => {
            eprintln!("{e:#}");
            false
        }
    }
}

#[derive(Deserialize)]
#[serde(tag = "cmd", rename_all = "snake_case")]
enum PairRequest {
    Pair { public: String, proof: String, name: String },
}

/// Fragt nach der PIN, bis sie stimmt; liefert den neuen Geräteschlüssel.
async fn pair(sink: &mut SplitSink<WebSocket, Message>, stream: &mut SplitStream<WebSocket>, auth: &Auth) -> Option<String> {
    let mut error = None;
    loop {
        let pairing = match auth.start_pairing() {
            Ok(pairing) => pairing,
            Err(e) => {
                let _ = send(sink, &Event::Error { error: format!("{e:#}") }).await;
                return None;
            }
        };
        let event = Event::PinRequired { salt: pairing.salt.clone(), public: pairing.public.clone(), error: error.take() };
        send(sink, &event).await.ok()?;
        let text = loop {
            match stream.next().await? {
                Ok(Message::Text(text)) => break text,
                Ok(Message::Close(_)) | Err(_) => return None,
                Ok(_) => {}
            }
        };
        // Alles andere als `pair` gilt hier als ungültig.
        let Ok(PairRequest::Pair { public, proof, name }) = serde_json::from_str(&text) else {
            error = Some("Erst mit der PIN koppeln".to_string());
            continue;
        };
        match auth.finish_pairing(pairing, &public, &proof, &name) {
            Ok(paired) => {
                eprintln!("Gekoppelt: {name:?}");
                send(sink, &Event::Paired { key: paired.key.clone(), proof: paired.proof }).await.ok()?;
                return Some(paired.key);
            }
            Err(e) => error = Some(format!("{e:#}")),
        }
    }
}

async fn client(socket: WebSocket, app: App, mut key: Option<String>) {
    let id = NEXT_CLIENT.fetch_add(1, Ordering::Relaxed);
    let (mut sink, mut stream) = socket.split();
    // Vor der Prüfung abonnieren, damit keine Änderung der PIN dazwischen verloren geht.
    let mut pin_changed = app.shared.pin_changed.subscribe();
    if !allowed(&app.auth, key.as_deref()) {
        key = pair(&mut sink, &mut stream, &app.auth).await;
        if key.is_none() {
            return;
        }
    }
    let mut changes = app.shared.changes.subscribe();
    let mut presets = app.shared.presets.subscribe();
    let mut meters = app.meters.clone();
    let mut update = app.shared.update.subscribe();
    let mut inputs = app.shared.inputs.subscribe();
    let mut measure = app.shared.measure.subscribe();

    let initial = changes.borrow_and_update().state;
    let events = {
        let presets = presets.borrow_and_update();
        [
            daemon_event(&update.borrow_and_update(), &app.auth),
            presets_event(&presets),
            Event::Inputs { inputs: inputs.borrow_and_update().clone() },
            state_event(initial, &presets),
        ]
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
                Some(daemon_event(&update.borrow_and_update(), &app.auth))
            },
            changed = inputs.changed() => {
                if changed.is_err() {
                    break;
                }
                Some(Event::Inputs { inputs: inputs.borrow_and_update().clone() })
            },
            changed = measure.changed() => {
                if changed.is_err() {
                    break;
                }
                Some(Event::Measurement { status: measure.borrow_and_update().clone() })
            },
            changed = pin_changed.changed() => {
                // Neue PIN: dieses Gerät muss sich neu koppeln.
                if changed.is_err() || !allowed(&app.auth, key.as_deref()) {
                    break;
                }
                None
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

fn daemon_event(status: &UpdateStatus, auth: &Auth) -> Event {
    Event::Daemon { version: update::VERSION.into(), pin: auth.has_pin().unwrap_or(true), update: status.clone() }
}

fn presets_event(presets: &Presets) -> Event {
    Event::Presets { presets: presets.keys().cloned().collect() }
}

async fn send(sink: &mut SplitSink<WebSocket, Message>, event: &Event) -> Result<(), axum::Error> {
    let text = serde_json::to_string(event).expect("Event ist serialisierbar");
    sink.send(Message::Text(text.into())).await
}
