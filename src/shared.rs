//! Zustand, den Steuer-Threads und Audio-Thread teilen.
//!
//! Der Audio-Thread blockiert nie: Er nimmt den Zustand nur per `try_lock`,
//! wenn `dirty` gesetzt ist, und meldet Pegel über Atomics.

use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::Mutex;

use tokio::sync::watch;

use crate::dsp::CHANNELS;
use crate::measure::{Playing, Tone};
use crate::protocol::{Input, MeasurePhase, MeasureStatus, Meters, UpdatePhase, UpdateStatus};
use crate::state::{Channel, EqState, Presets, ANTI_CLIP_STEP_DB, MAX_GAIN_DB};

#[derive(Debug, Clone, Copy)]
pub struct Change {
    pub state: EqState,
    /// Client, der die Änderung ausgelöst hat und sie schon kennt (0 = keiner).
    pub origin: u64,
}

/// −0,5 dBFS: Darüber senkt Anti-Clip den Preamp immer.
const NEAR_CLIP_LEVEL: f32 = 0.944_060_9;
/// −1 dBFS: Hat es geclippt, senkt Anti-Clip weiter, bis das Signal darunter bleibt.
const HEADROOM_LEVEL: f32 = 0.891_250_9;

/// Angehoben wird nur, wenn danach noch 3 dB Headroom bleiben: Spitzen bis −3,5 dBFS.
const RAISE_LEVEL: f32 = 0.668_343_9;
/// −50 dBFS: Leiser gilt als Pause, darin wird nicht angehoben.
const SILENCE_LEVEL: f32 = 0.003_162_3;
/// So lange (Aufrufe mit Signal, je 100 ms) muss die Luft da sein: 30 s je Schritt.
const RAISE_TICKS: u32 = 300;

/// Was sich Anti-Clip zwischen den Aufrufen merkt.
#[derive(Default)]
pub struct AntiClipMemory {
    /// Der nach einem Clip gesetzte Preamp. Solange er gilt, wird der Headroom gehalten;
    /// ändert ihn jemand, braucht es dafür einen neuen Clip.
    after_clip: Option<f32>,
    /// Aufrufe mit Signal und genug Luft seit der letzten Änderung des Preamps.
    quiet_ticks: u32,
    quiet_preamp: f32,
}

impl AntiClipMemory {
    fn may_raise(&mut self, peak: f32, preamp: f32) -> bool {
        // Auch eine Änderung von Hand oder durch ein Preset beginnt die Wartezeit neu.
        if peak > RAISE_LEVEL || preamp != self.quiet_preamp {
            self.quiet_ticks = 0;
            self.quiet_preamp = preamp;
        } else if peak > SILENCE_LEVEL {
            self.quiet_ticks += 1;
        }
        preamp < 0.0 && self.quiet_ticks >= RAISE_TICKS
    }
}

pub struct Shared {
    pub state: Mutex<EqState>,
    /// Gesetzt, wenn der Audio-Thread den Zustand neu übernehmen soll.
    pub dirty: AtomicBool,
    /// Jede Änderung, für WebSocket-Clients und das Speichern.
    pub changes: watch::Sender<Change>,
    /// Gespeicherte Presets; jede Änderung geht an WebSocket-Clients und das Speichern.
    /// Lock-Reihenfolge: erst `state`, dann `presets`.
    pub presets: watch::Sender<Presets>,
    /// Stand eines laufenden Updates.
    pub update: watch::Sender<UpdateStatus>,
    /// Meldet eine neue PIN an alle verbundenen Apps.
    pub pin_changed: watch::Sender<()>,
    /// Angeschlossene Interfaces mit Eingang.
    pub inputs: watch::Sender<Vec<Input>>,
    pub measure: watch::Sender<MeasureStatus>,
    pub measure_stop: AtomicBool,
    /// Rauschen zum Einpegeln, solange die App es haben will.
    pub tone: Mutex<Option<Tone>>,
    /// Läuft hier etwas, spielt der Ausgang nur das: Sweep oder Rauschen.
    pub sweep: Mutex<Option<Playing>>,
    /// Ausgang ausblenden, bevor ein Update neu startet.
    pub muted: AtomicBool,
    /// Betrag des Spitzenwerts als f32-Bits; bei nicht-negativen Floats ist die Bitfolge monoton.
    peak: [AtomicU32; CHANNELS],
    clips: AtomicU64,
    /// Spitzenwert beider Kanäle wie `peak`, aber nur für Anti-Clip.
    anti_clip_peak: AtomicU32,
}

impl Shared {
    pub fn new(state: EqState, presets: Presets) -> Shared {
        Shared {
            state: Mutex::new(state),
            dirty: AtomicBool::new(false),
            changes: watch::channel(Change { state, origin: 0 }).0,
            presets: watch::channel(presets).0,
            update: watch::channel(UpdateStatus { phase: UpdatePhase::Idle, error: None }).0,
            pin_changed: watch::channel(()).0,
            inputs: watch::channel(Vec::new()).0,
            measure: watch::channel(MeasureStatus::new(MeasurePhase::Idle, Channel::Left)).0,
            measure_stop: AtomicBool::new(false),
            tone: Mutex::new(None),
            sweep: Mutex::new(None),
            muted: AtomicBool::new(false),
            peak: std::array::from_fn(|_| AtomicU32::new(0)),
            clips: AtomicU64::new(0),
            anti_clip_peak: AtomicU32::new(0),
        }
    }

    /// Audio-Thread: Pegel eines verarbeiteten Puffers melden.
    pub fn report_levels(&self, samples: &[f32]) {
        let mut peak = [0f32; CHANNELS];
        let mut clips = 0;
        for frame in samples.chunks_exact(CHANNELS) {
            for (ch, &s) in frame.iter().enumerate() {
                let a = s.abs();
                if a > peak[ch] {
                    peak[ch] = a;
                }
                if a > 1.0 {
                    clips += 1;
                }
            }
        }
        for (slot, p) in self.peak.iter().zip(peak) {
            slot.fetch_max(p.to_bits(), Ordering::Relaxed);
            self.anti_clip_peak.fetch_max(p.to_bits(), Ordering::Relaxed);
        }
        if clips > 0 {
            self.clips.fetch_add(clips, Ordering::Relaxed);
        }
    }

    /// Anti-Clip, alle 100 ms: Kam das Signal seit dem letzten Aufruf über −0,5 dBFS, den Preamp
    /// einen Schritt senken. Nach einem echten Clip geht es weiter bis unter −1 dBFS.
    /// Bleibt lange genug viel Luft, geht der Preamp langsam wieder hoch, höchstens bis 0 dB.
    pub fn anti_clip(&self, memory: &mut AntiClipMemory) {
        let peak = f32::from_bits(self.anti_clip_peak.swap(0, Ordering::Relaxed));
        let mut state = self.state.lock().unwrap();
        // Im Bypass wirkt der Preamp nicht, Ändern würde nichts bringen.
        if !state.anti_clip || state.bypass {
            *memory = AntiClipMemory::default();
            return;
        }
        let headroom = peak > 1.0 || (peak > HEADROOM_LEVEL && memory.after_clip == Some(state.preamp));
        let preamp = if headroom || peak > NEAR_CLIP_LEVEL {
            (state.preamp - ANTI_CLIP_STEP_DB).max(-MAX_GAIN_DB)
        } else if state.auto_raise && memory.may_raise(peak, state.preamp) {
            (state.preamp + ANTI_CLIP_STEP_DB).min(0.0)
        } else {
            return;
        };
        let lowered = preamp < state.preamp;
        *memory = AntiClipMemory { after_clip: (headroom && lowered).then_some(preamp), ..Default::default() };
        if preamp == state.preamp {
            return;
        }
        state.preamp = preamp;
        self.dirty.store(true, Ordering::Release);
        // Noch unter dem Lock, damit die Änderungen in Reihenfolge ankommen.
        self.changes.send_replace(Change { state: *state, origin: 0 });
    }

    /// Pegel seit dem letzten Aufruf; setzt die Spitzenwerte zurück.
    pub fn take_meters(&self) -> Meters {
        Meters {
            peak_db: std::array::from_fn(|ch| {
                let peak = f32::from_bits(self.peak[ch].swap(0, Ordering::Relaxed));
                (20.0 * peak.log10()).max(-120.0)
            }),
            clips: self.clips.load(Ordering::Relaxed),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dsp::{Eq, SAMPLE_RATE};

    #[test]
    fn anti_clip_lowers_preamp_until_headroom() {
        let shared = Shared::new(EqState { preamp: 2.0, ..EqState::default() }, Presets::new());
        let mut eq = Eq::new(&shared.state.lock().unwrap(), SAMPLE_RATE);
        let mut seen = AntiClipMemory::default();
        for _ in 0..20 {
            // 100 ms Vollaussteuerung.
            let mut buf = vec![1.0f32; 4800 * CHANNELS];
            eq.process(&mut buf);
            shared.report_levels(&buf);
            shared.anti_clip(&mut seen);
            eq.set_state(&shared.state.lock().unwrap());
        }
        // Höchstens ein Schritt zu viel, weil der Preamp geglättet einschwingt.
        let preamp = shared.state.lock().unwrap().preamp;
        assert!((-2.0..=-1.0).contains(&preamp), "preamp = {preamp}");
        assert_eq!(shared.changes.borrow().state.preamp, preamp);
    }

    #[test]
    fn anti_clip_acts_near_clipping_and_holds_headroom_after_a_clip() {
        let shared = Shared::new(EqState::default(), Presets::new());
        let mut seen = AntiClipMemory::default();
        let mut feed = |level: f32| {
            shared.report_levels(&[level; CHANNELS]);
            shared.anti_clip(&mut seen);
            shared.state.lock().unwrap().preamp
        };
        assert_eq!(feed(0.92), 0.0, "unter −0,5 dBFS und nie geclippt");
        assert_eq!(feed(0.95), -0.5, "knapp vor dem Clipping");
        assert_eq!(feed(0.92), -0.5, "ohne Clip kein zusätzlicher Headroom");
        assert_eq!(feed(1.1), -1.0);
        assert_eq!(feed(0.92), -1.5, "Headroom fehlt noch");
        assert_eq!(feed(0.85), -1.5);
        shared.state.lock().unwrap().preamp = 0.0;
        assert_eq!(feed(0.92), 0.0, "von Hand geändert: Headroom erst nach neuem Clip");
    }

    #[test]
    fn anti_clip_respects_off_bypass_and_limit() {
        let default = EqState::default();
        for state in [
            EqState { anti_clip: false, ..default },
            EqState { bypass: true, ..default },
            EqState { preamp: -MAX_GAIN_DB, ..default },
        ] {
            let shared = Shared::new(state, Presets::new());
            shared.report_levels(&[1.5, 1.5]);
            shared.anti_clip(&mut AntiClipMemory::default());
            assert_eq!(*shared.state.lock().unwrap(), state);
        }
    }

    #[test]
    fn anti_clip_raises_slowly_up_to_zero_with_headroom() {
        let shared = Shared::new(EqState { preamp: -0.8, ..EqState::default() }, Presets::new());
        let mut memory = AntiClipMemory::default();
        let mut feed = |level: f32, ticks: u32| {
            for _ in 0..ticks {
                shared.report_levels(&[level; CHANNELS]);
                shared.anti_clip(&mut memory);
            }
            shared.state.lock().unwrap().preamp
        };
        assert_eq!(feed(0.0, 2 * RAISE_TICKS), -0.8, "Pause");
        assert_eq!(feed(0.7, 2 * RAISE_TICKS), -0.8, "zu wenig Luft");
        assert_eq!(feed(0.5, RAISE_TICKS - 1), -0.8, "noch zu früh");
        assert_eq!(feed(0.7, 1), -0.8, "eine laute Stelle");
        assert_eq!(feed(0.5, RAISE_TICKS - 1), -0.8, "beginnt von vorn");
        assert!((feed(0.5, 2) + 0.3).abs() < 1e-6);
        assert_eq!(feed(0.5, 5 * RAISE_TICKS), 0.0, "nie über die Mitte");
        *shared.state.lock().unwrap() = EqState { preamp: -3.0, auto_raise: false, ..EqState::default() };
        assert_eq!(feed(0.5, 5 * RAISE_TICKS), -3.0, "abgeschaltet");
        assert_eq!(feed(1.1, 1), -3.5, "Anti-Clip schützt weiter");
    }
}
