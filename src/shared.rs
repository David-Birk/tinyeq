//! Zustand, den Steuer-Threads und Audio-Thread teilen.
//!
//! Der Audio-Thread blockiert nie: Er nimmt den Zustand nur per `try_lock`,
//! wenn `dirty` gesetzt ist, und meldet Pegel über Atomics.

use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::Mutex;

use tokio::sync::watch;

use crate::dsp::CHANNELS;
use crate::protocol::Meters;
use crate::state::{EqState, Presets, ANTI_CLIP_STEP_DB, MAX_GAIN_DB};

#[derive(Debug, Clone, Copy)]
pub struct Change {
    pub state: EqState,
    /// Client, der die Änderung ausgelöst hat und sie schon kennt (0 = keiner).
    pub origin: u64,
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
    /// Betrag des Spitzenwerts als f32-Bits; bei nicht-negativen Floats ist die Bitfolge monoton.
    peak: [AtomicU32; CHANNELS],
    clips: AtomicU64,
}

impl Shared {
    pub fn new(state: EqState, presets: Presets) -> Shared {
        Shared {
            state: Mutex::new(state),
            dirty: AtomicBool::new(false),
            changes: watch::channel(Change { state, origin: 0 }).0,
            presets: watch::channel(presets).0,
            peak: std::array::from_fn(|_| AtomicU32::new(0)),
            clips: AtomicU64::new(0),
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
        }
        if clips > 0 {
            self.clips.fetch_add(clips, Ordering::Relaxed);
        }
    }

    /// Anti-Clip: Hat es seit dem letzten Aufruf geclippt, den Preamp einen Schritt senken.
    /// `seen` ist der zuletzt gesehene Clip-Zähler.
    pub fn anti_clip(&self, seen: &mut u64) {
        let clips = self.clips.load(Ordering::Relaxed);
        if clips == std::mem::replace(seen, clips) {
            return;
        }
        let mut state = self.state.lock().unwrap();
        // Im Bypass wirkt der Preamp nicht, Senken würde nichts bringen.
        if !state.anti_clip || state.bypass || state.preamp <= -MAX_GAIN_DB {
            return;
        }
        state.preamp = (state.preamp - ANTI_CLIP_STEP_DB).max(-MAX_GAIN_DB);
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
    fn anti_clip_lowers_preamp_until_clean() {
        let shared = Shared::new(EqState { preamp: 2.0, ..EqState::default() }, Presets::new());
        let mut eq = Eq::new(&shared.state.lock().unwrap(), SAMPLE_RATE);
        let mut seen = 0;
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
        assert!((-0.5..=0.0).contains(&preamp), "preamp = {preamp}");
        assert_eq!(shared.changes.borrow().state.preamp, preamp);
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
            shared.anti_clip(&mut 0);
            assert_eq!(*shared.state.lock().unwrap(), state);
        }
    }
}
