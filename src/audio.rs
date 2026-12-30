//! PipeWire-Anbindung, aufgebaut wie PipeWires filter-chain: Ein Stream erscheint
//! als Sink „TinyEQ“ und nimmt das Audio an, der EQ rechnet, ein zweiter Stream
//! spielt das Ergebnis auf das Ausgabegerät. Beide liegen in derselben
//! `node.group` und laufen damit im selben Graph-Zyklus. Ein kleiner Ringpuffer
//! gleicht aus, in welcher Reihenfolge die beiden innerhalb des Zyklus drankommen.

use std::cell::RefCell;
use std::collections::HashMap;
use std::rc::Rc;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use anyhow::{anyhow, bail, Result};
use pipewire as pw;
use pw::properties::properties;
use pw::spa;
use pw::spa::pod::Pod;
use pw::spa::utils::Direction;
use pw::stream::{StreamFlags, StreamRc};

use crate::dsp::{Eq, CHANNELS, SAMPLE_RATE};
use crate::protocol::Input;
use crate::shared::Shared;

const SAMPLE_BYTES: usize = std::mem::size_of::<f32>();
const FRAME_BYTES: usize = SAMPLE_BYTES * CHANNELS;
/// Größter Puffer, den wir pro Zyklus verarbeiten, in Frames.
const MAX_FRAMES: usize = 8192;
/// Gilt, bis der erste Eingangspuffer die echte Quantum-Größe verrät.
const DEFAULT_QUANTUM: usize = 1024;

pub fn run(shared: Arc<Shared>, target: Option<&str>) -> Result<()> {
    pw::init();
    let mainloop = pw::main_loop::MainLoopRc::new(None)?;
    let context = pw::context::ContextRc::new(&mainloop, None)?;
    let core = context.connect_rc(None)?;

    // Bricht die Verbindung zu PipeWire ab, beenden wir uns; systemd startet neu.
    let quit = mainloop.clone();
    let _core_listener = core
        .add_listener_local()
        .error(move |id, _seq, _res, message| {
            eprintln!("PipeWire-Fehler: {message}");
            if id == pw::core::PW_ID_CORE {
                quit.quit();
            }
        })
        .register();

    // Interfaces mit Eingang melden, sobald sie an- oder abgesteckt werden.
    let registry = core.get_registry_rc()?;
    let (added, removed) = (shared.clone(), shared.clone());
    let ids = Rc::new(RefCell::new(HashMap::new()));
    let known = ids.clone();
    let _registry_listener = registry
        .add_listener_local()
        .global(move |global| {
            let Some(input) = global.props.and_then(interface) else { return };
            ids.borrow_mut().insert(global.id, input.name.clone());
            added.inputs.send_modify(|inputs| {
                inputs.retain(|i| i.name != input.name);
                inputs.push(input);
            });
        })
        .global_remove(move |id| {
            if let Some(name) = known.borrow_mut().remove(&id) {
                removed.inputs.send_modify(|inputs| inputs.retain(|i| i.name != name));
            }
        })
        .register();

    let (mut producer, mut consumer) = rtrb::RingBuffer::<f32>::new(4 * MAX_FRAMES * CHANNELS);
    let quantum = Arc::new(AtomicUsize::new(DEFAULT_QUANTUM));

    // --- Eingang: virtueller Sink ---------------------------------------------------------
    let sink = StreamRc::new(
        core.clone(),
        "tinyeq",
        properties! {
            *pw::keys::MEDIA_TYPE => "Audio",
            *pw::keys::MEDIA_CLASS => "Audio/Sink",
            *pw::keys::NODE_NAME => "tinyeq",
            *pw::keys::NODE_DESCRIPTION => "TinyEQ",
            "node.group" => "tinyeq"
        },
    )?;

    let mut eq = Eq::new(&shared.state.lock().unwrap(), SAMPLE_RATE);
    let mut scratch = vec![0f32; MAX_FRAMES * CHANNELS];
    let rt_shared = shared.clone();
    let sink_quantum = quantum.clone();
    let _sink_listener = sink
        .add_local_listener_with_user_data(())
        .process(move |stream, _| {
            if rt_shared.dirty.swap(false, Ordering::AcqRel) {
                match rt_shared.state.try_lock() {
                    Ok(state) => eq.set_state(&state),
                    Err(_) => rt_shared.dirty.store(true, Ordering::Release),
                }
            }

            let Some(mut buffer) = stream.dequeue_buffer() else { return };
            let datas = buffer.datas_mut();
            let Some(data) = datas.first_mut() else { return };
            let offset = data.chunk().offset() as usize;
            let size = data.chunk().size() as usize;
            let Some(bytes) = data.data() else { return };
            let end = (offset + size).min(bytes.len());
            let input = &bytes[offset.min(end)..end];

            let frames = (input.len() / FRAME_BYTES).min(MAX_FRAMES);
            if frames == 0 {
                return;
            }
            let samples = &mut scratch[..frames * CHANNELS];
            for (s, b) in samples.iter_mut().zip(input.chunks_exact(SAMPLE_BYTES)) {
                *s = f32::from_le_bytes([b[0], b[1], b[2], b[3]]);
            }

            eq.set_muted(rt_shared.muted.load(Ordering::Relaxed));
            eq.process(samples);
            rt_shared.report_levels(samples);
            sink_quantum.store(frames, Ordering::Relaxed);

            // Nur ganze Puffer übernehmen, damit die Kanäle nie verrutschen.
            if producer.slots() >= samples.len() {
                for &s in samples.iter() {
                    let _ = producer.push(s);
                }
            }
        })
        .register()?;

    // --- Ausgang: Wiedergabe-Stream zum Gerät ------------------------------------------------
    let mut playback_props = properties! {
        *pw::keys::MEDIA_TYPE => "Audio",
        *pw::keys::MEDIA_CATEGORY => "Playback",
        *pw::keys::MEDIA_ROLE => "Music",
        *pw::keys::NODE_NAME => "tinyeq.output",
        *pw::keys::NODE_DESCRIPTION => "TinyEQ Ausgang",
        "node.group" => "tinyeq"
    };
    if let Some(target) = target {
        playback_props.insert("target.object", target);
    }
    let playback = StreamRc::new(core.clone(), "tinyeq-output", playback_props)?;

    let mut priming = true;
    let sweep_shared = shared.clone();
    let _playback_listener = playback
        .add_local_listener_with_user_data(())
        .process(move |stream, _| {
            let Some(mut buffer) = stream.dequeue_buffer() else { return };
            let datas = buffer.datas_mut();
            let Some(data) = datas.first_mut() else { return };
            let Some(bytes) = data.data() else { return };

            let q = quantum.load(Ordering::Relaxed);
            let frames = q.min(bytes.len() / FRAME_BYTES);
            let available = consumer.slots() / CHANNELS;

            // Erst ausgeben, wenn ein Quantum Reserve im Puffer liegt; bei Unterlauf neu füllen.
            if priming && available >= 2 * q {
                priming = false;
            } else if !priming && available < frames {
                priming = true;
            }

            let out = &mut bytes[..frames * FRAME_BYTES];
            if priming {
                out.fill(0);
            } else {
                for b in out.chunks_exact_mut(SAMPLE_BYTES) {
                    b.copy_from_slice(&consumer.pop().unwrap_or(0.0).to_le_bytes());
                }
            }

            // Beim Einmessen spielt nur der Sweep, unverändert vom EQ.
            if let Ok(mut sweep) = sweep_shared.sweep.try_lock() {
                if let Some(playing) = sweep.as_mut() {
                    playing.fill(out);
                }
            }

            // Latenz begrenzen, falls sich doch einmal zu viel ansammelt.
            let excess = (consumer.slots() / CHANNELS).saturating_sub(4 * q);
            for _ in 0..excess * CHANNELS {
                let _ = consumer.pop();
            }

            let chunk = data.chunk_mut();
            *chunk.offset_mut() = 0;
            *chunk.stride_mut() = FRAME_BYTES as i32;
            *chunk.size_mut() = (frames * FRAME_BYTES) as u32;
        })
        .register()?;

    // --- Verbinden ---------------------------------------------------------------------------
    let flags = StreamFlags::AUTOCONNECT | StreamFlags::MAP_BUFFERS | StreamFlags::RT_PROCESS;

    let sink_format = audio_format()?;
    let mut sink_params = [Pod::from_bytes(&sink_format).ok_or_else(|| anyhow!("Format-Pod ungültig"))?];
    sink.connect(Direction::Input, None, flags, &mut sink_params)?;

    let playback_format = audio_format()?;
    let mut playback_params =
        [Pod::from_bytes(&playback_format).ok_or_else(|| anyhow!("Format-Pod ungültig"))?];
    playback.connect(Direction::Output, None, flags, &mut playback_params)?;

    mainloop.run();
    bail!("Verbindung zu PipeWire verloren")
}

/// Audio-Eingang eines externen Interfaces, sonst `None`.
// shortcut: erkennt USB und FireWire am Namen, keine PCI-Karten wie RME; dafür bräuchte es eine Auswahl in der App.
fn interface(props: &spa::utils::dict::DictRef) -> Option<Input> {
    let name = props.get("node.name")?;
    let external = name.starts_with("alsa_input.usb-") || name.starts_with("alsa_input.firewire-");
    (props.get("media.class") == Some("Audio/Source") && external).then(|| Input {
        name: name.to_owned(),
        label: props.get("node.description").unwrap_or(name).to_owned(),
    })
}

/// Nimmt Stereo vom Eingang `source` auf, bis `quit` gesetzt ist.
// shortcut: nur die ersten beiden Eingänge; bei mehr müsste das Format die Kanäle des Geräts übernehmen.
pub fn record(source: &str, recorded: Arc<Mutex<Vec<f32>>>, quit: Arc<AtomicBool>) -> Result<()> {
    let mainloop = pw::main_loop::MainLoopRc::new(None)?;
    let context = pw::context::ContextRc::new(&mainloop, None)?;
    let core = context.connect_rc(None)?;
    let stream = StreamRc::new(
        core,
        "tinyeq-measure",
        properties! {
            *pw::keys::MEDIA_TYPE => "Audio",
            *pw::keys::MEDIA_CATEGORY => "Capture",
            *pw::keys::NODE_NAME => "tinyeq.measure",
            *pw::keys::NODE_DESCRIPTION => "TinyEQ Einmessen",
            // Nie auf ein anderes Mikrofon ausweichen.
            "node.dont-reconnect" => "true",
            "target.object" => source
        },
    )?;
    let _listener = stream
        .add_local_listener_with_user_data(())
        .process(move |stream, _| {
            let Some(mut buffer) = stream.dequeue_buffer() else { return };
            let Some(data) = buffer.datas_mut().first_mut() else { return };
            let (offset, size) = (data.chunk().offset() as usize, data.chunk().size() as usize);
            let Some(bytes) = data.data() else { return };
            let end = (offset + size).min(bytes.len());
            let samples = bytes[offset.min(end)..end].chunks_exact(SAMPLE_BYTES);
            recorded.lock().unwrap().extend(samples.map(|b| f32::from_le_bytes([b[0], b[1], b[2], b[3]])));
        })
        .register()?;
    let format = audio_format()?;
    let mut params = [Pod::from_bytes(&format).ok_or_else(|| anyhow!("Format-Pod ungültig"))?];
    stream.connect(Direction::Input, None, StreamFlags::AUTOCONNECT | StreamFlags::MAP_BUFFERS, &mut params)?;

    let ending = mainloop.clone();
    let timer = mainloop.loop_().add_timer(move |_| {
        if quit.load(Ordering::Relaxed) {
            ending.quit();
        }
    });
    let interval = Duration::from_millis(50);
    timer.update_timer(Some(interval), Some(interval)).into_result()?;
    mainloop.run();
    Ok(())
}

/// F32 Stereo 48 kHz. PipeWire konvertiert bei Bedarf selbst.
fn audio_format() -> Result<Vec<u8>> {
    let mut info = spa::param::audio::AudioInfoRaw::new();
    info.set_format(spa::param::audio::AudioFormat::F32LE);
    info.set_rate(SAMPLE_RATE as u32);
    info.set_channels(CHANNELS as u32);
    let mut position = [0u32; spa::sys::SPA_AUDIO_MAX_CHANNELS as usize];
    position[0] = spa::sys::SPA_AUDIO_CHANNEL_FL;
    position[1] = spa::sys::SPA_AUDIO_CHANNEL_FR;
    info.set_position(position);

    let object = spa::pod::Object {
        type_: spa::utils::SpaTypes::ObjectParamFormat.as_raw(),
        id: spa::param::ParamType::EnumFormat.as_raw(),
        properties: info.into(),
    };
    let (cursor, _) = spa::pod::serialize::PodSerializer::serialize(
        std::io::Cursor::new(Vec::new()),
        &spa::pod::Value::Object(object),
    )
    .map_err(|e| anyhow!("Format-Pod: {e:?}"))?;
    Ok(cursor.into_inner())
}
