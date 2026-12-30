//! Einmessen: spielt einen logarithmischen Sweep am EQ vorbei auf einen Kanal, nimmt das
//! Messmikrofon am Interface auf und rechnet daraus den Frequenzgang (Farina-Verfahren).
//! Kalibrierung des Mikrofons und Vorschlag für die Bänder macht die App.

use std::f64::consts::PI;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use anyhow::{bail, Result};

use crate::audio;
use crate::dsp::{CHANNELS, SAMPLE_RATE};
use crate::protocol::{MeasurePhase, MeasureStatus, UpdatePhase};
use crate::shared::Shared;
use crate::state::Channel;

const FROM: f64 = 20.0;
const TO: f64 = 20_000.0;
/// 5,5 s Sweep; die FFT ist doppelt so lang, damit Nachhall nicht vorn wieder auftaucht.
const SWEEP: usize = 1 << 18;
const FFT: usize = SWEEP * 2;
/// So laut darf höchstens gemessen werden, in dBFS (Spitze).
pub const MAX_LEVEL: f32 = -10.0;
const MIN_LEVEL: f32 = -60.0;
/// Musik ausklingen lassen, bevor der Sweep beginnt.
const SETTLE: Duration = Duration::from_millis(1000);
const TAIL: Duration = Duration::from_millis(1500);
/// So lange rauscht es ohne neue Nachricht der App weiter.
const TONE_TIMEOUT: Duration = Duration::from_secs(6);
/// Länge der Rauschschleife, 2,7 s.
const NOISE: usize = 1 << 17;
/// Was nach dem Direktschall in die Messung eingeht; lang genug für Raummoden.
const WINDOW_SECS: f64 = 0.5;
/// Stützstellen der Antwort, logarithmisch von 20 Hz bis 20 kHz.
pub const POINTS: usize = 240;
/// Glättung: ± 1/12 Oktave, also 1/6 Oktave breit.
const SMOOTH_OCTAVES: f64 = 1.0 / 12.0;
/// Abstand der Impulsantwort zum Grundrauschen, ab dem die Messung zählt.
const MIN_SNR_DB: f64 = 35.0;

/// Was der Audio-Thread statt der Musik spielt: der Sweep oder das Rauschen zum Einpegeln.
pub struct Playing {
    samples: Vec<f32>,
    pos: usize,
    looped: bool,
    gain: [f32; CHANNELS],
    /// Dorthin läuft `gain` in höchstens 20 ms, damit nichts knackt.
    target: [f32; CHANNELS],
}

impl Playing {
    fn sweep(samples: Vec<f32>, channel: Channel) -> Playing {
        let mut playing = Playing { samples, pos: 0, looped: false, gain: [0.0; CHANNELS], target: [0.0; CHANNELS] };
        playing.set(channel, 1.0);
        // Der Sweep blendet selbst ein.
        playing.gain = playing.target;
        playing
    }

    /// Bleibt still bis zum ersten `set`.
    fn noise() -> Playing {
        Playing { samples: pink_noise(), pos: 0, looped: true, gain: [0.0; CHANNELS], target: [0.0; CHANNELS] }
    }

    fn set(&mut self, channel: Channel, gain: f32) {
        self.target = [0.0; CHANNELS];
        self.target[channel.index()] = gain;
    }

    /// Überschreibt einen Puffer mit Stereo-Frames; nach dem Ende des Sweeps bleibt es still.
    pub fn fill(&mut self, out: &mut [u8]) {
        for frame in out.chunks_exact_mut(4 * CHANNELS) {
            let pos = if self.looped { self.pos % self.samples.len() } else { self.pos };
            let sample = self.samples.get(pos).copied().unwrap_or(0.0);
            self.pos += 1;
            for ((bytes, gain), target) in frame.chunks_exact_mut(4).zip(&mut self.gain).zip(self.target) {
                *gain += (target - *gain).clamp(-0.001, 0.001);
                bytes.copy_from_slice(&(sample * *gain).to_le_bytes());
            }
        }
    }
}

/// Rauschen zum Einpegeln. Die App erneuert `until` laufend; reißt die Verbindung ab, wird es still.
pub struct Tone {
    channel: Channel,
    level: f32,
    until: Instant,
}

/// Startet eine Messung im Hintergrund; der Verlauf kommt über `shared.measure`.
pub fn start(shared: &Arc<Shared>, input: &str, channel: Channel, level: f32) -> Result<(), String> {
    check(shared, input, level)?;
    let input = input.to_owned();
    launch(shared, channel, move |shared| {
        let db = run(shared, &input, channel, level)?;
        Ok(MeasureStatus { db, ..MeasureStatus::new(MeasurePhase::Done, channel) })
    })
}

/// Startet das Rauschen zum Einpegeln oder ändert ein laufendes. Der Mikrofonpegel kommt über
/// `shared.measure`; ohne neuen Aufruf endet es nach `TONE_TIMEOUT`.
pub fn tone(shared: &Arc<Shared>, input: &str, channel: Channel, level: f32) -> Result<(), String> {
    check(shared, input, level)?;
    let mut tone = shared.tone.lock().unwrap();
    let next = Tone { channel, level, until: Instant::now() + TONE_TIMEOUT };
    if tone.is_none() {
        let input = input.to_owned();
        launch(shared, channel, move |shared| {
            let result = play_tone(shared, &input);
            *shared.tone.lock().unwrap() = None;
            // Anhalten ist hier kein Fehler.
            if !shared.measure_stop.load(Ordering::Relaxed) {
                result?;
            }
            Ok(MeasureStatus::new(MeasurePhase::Idle, channel))
        })?;
    }
    *tone = Some(next);
    Ok(())
}

fn check(shared: &Shared, input: &str, level: f32) -> Result<(), String> {
    if !level.is_finite() || !(MIN_LEVEL..=MAX_LEVEL).contains(&level) {
        return Err(format!("Pegel nur von {MIN_LEVEL} bis {MAX_LEVEL} dBFS"));
    }
    if !shared.inputs.borrow().iter().any(|i| i.name == input) {
        return Err("Das Interface ist nicht mehr angeschlossen".into());
    }
    if !matches!(shared.update.borrow().phase, UpdatePhase::Idle | UpdatePhase::Failed) {
        return Err("Erst das Update abwarten".into());
    }
    Ok(())
}

/// Führt `work` im Hintergrund aus, solange ist die Musik stumm. Es läuft immer nur eines.
fn launch(
    shared: &Arc<Shared>,
    channel: Channel,
    work: impl FnOnce(&Shared) -> Result<MeasureStatus> + Send + 'static,
) -> Result<(), String> {
    let started = shared.measure.send_if_modified(|status| {
        let idle = status.phase != MeasurePhase::Running;
        if idle {
            *status = MeasureStatus::new(MeasurePhase::Running, channel);
        }
        idle
    });
    if !started {
        return Err("Es läuft schon eine Messung".into());
    }
    shared.measure_stop.store(false, Ordering::Relaxed);
    let shared = shared.clone();
    thread::spawn(move || {
        shared.muted.store(true, Ordering::Relaxed);
        let result = work(&shared);
        *shared.sweep.lock().unwrap() = None;
        shared.muted.store(false, Ordering::Relaxed);
        shared.measure.send_replace(result.unwrap_or_else(|e| MeasureStatus {
            error: Some(format!("{e:#}")),
            ..MeasureStatus::new(MeasurePhase::Failed, channel)
        }));
    });
    Ok(())
}

/// Nimmt `input` in `recorded` auf, solange `work` läuft.
fn recording<T>(input: &str, recorded: &Arc<Mutex<Vec<f32>>>, work: impl FnOnce() -> Result<T>) -> Result<T> {
    let quit = Arc::new(AtomicBool::new(false));
    let recorder = {
        let (recorded, quit, input) = (recorded.clone(), quit.clone(), input.to_owned());
        thread::spawn(move || audio::record(&input, recorded, quit))
    };
    let result = work();
    quit.store(true, Ordering::Relaxed);
    let ended = recorder.join().unwrap_or_else(|_| bail!("Aufnahme abgestürzt"));
    let value = result?;
    ended?;
    Ok(value)
}

/// Lässt aus, was gerade spielt.
fn fade_out(shared: &Shared) {
    if let Some(playing) = shared.sweep.lock().unwrap().as_mut() {
        playing.target = [0.0; CHANNELS];
    }
    thread::sleep(Duration::from_millis(200));
}

fn play_tone(shared: &Shared, input: &str) -> Result<()> {
    let recorded = Arc::new(Mutex::new(Vec::new()));
    let peak = || {
        let samples = std::mem::take(&mut *recorded.lock().unwrap());
        (!samples.is_empty()).then(|| peak_db(&samples))
    };
    recording(input, &recorded, || {
        // Erst das Knacken beim Öffnen und die Musik abwarten, dann hören, wie laut der Raum selbst ist.
        wait(shared, SETTLE)?;
        peak();
        wait(shared, SETTLE)?;
        let Some(noise) = peak() else { bail!("Das Interface liefert keinen Ton") };
        *shared.sweep.lock().unwrap() = Some(Playing::noise());
        let result = follow_tone(shared, noise, peak);
        fade_out(shared);
        result
    })
}

/// Meldet zehnmal pro Sekunde den Mikrofonpegel, bis die App anhält oder verschwindet.
fn follow_tone(shared: &Shared, noise: f32, peak: impl Fn() -> Option<f32>) -> Result<()> {
    // Spitze der letzten halben Sekunde, damit die Anzeige ruhig steht.
    let mut recent = [None; 5];
    for i in 0.. {
        let (channel, level) = match &*shared.tone.lock().unwrap() {
            Some(tone) if tone.until > Instant::now() => (tone.channel, tone.level),
            _ => break,
        };
        if let Some(playing) = shared.sweep.lock().unwrap().as_mut() {
            playing.set(channel, 10f32.powf(level / 20.0));
        }
        if wait(shared, Duration::from_millis(100)).is_err() {
            break;
        }
        recent[i % recent.len()] = peak();
        let mic = recent.iter().flatten().copied().reduce(f32::max);
        if mic.is_none() && i >= recent.len() {
            bail!("Das Interface liefert keinen Ton mehr");
        }
        shared.measure.send_replace(MeasureStatus {
            mic,
            noise: Some(noise),
            ..MeasureStatus::new(MeasurePhase::Running, channel)
        });
    }
    Ok(())
}

fn peak_db(samples: &[f32]) -> f32 {
    20.0 * samples.iter().fold(1e-6f32, |max, s| max.max(s.abs())).log10()
}

/// Rosa Rauschen von 20 Hz bis 20 kHz mit Spitze 1; das Ende geht nahtlos in den Anfang über.
fn pink_noise() -> Vec<f32> {
    let bin = SAMPLE_RATE / NOISE as f64;
    let mut random = 1u32;
    let mut data: Vec<(f64, f64)> = (0..NOISE)
        .map(|k| {
            random = random.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            let freq = k as f64 * bin;
            let amplitude = if (FROM..=TO).contains(&freq) { freq.sqrt().recip() } else { 0.0 };
            let (sin, cos) = (2.0 * PI * random as f64 / u32::MAX as f64).sin_cos();
            (amplitude * cos, amplitude * sin)
        })
        .collect();
    fft(&mut data);
    let peak = data.iter().map(|c| c.0.abs()).fold(0.0, f64::max);
    data.iter().map(|c| (c.0 / peak) as f32).collect()
}

fn run(shared: &Shared, input: &str, channel: Channel, level: f32) -> Result<Vec<f32>> {
    let sweep = sweep(level);
    let recorded = Arc::new(Mutex::new(Vec::with_capacity(12 * SAMPLE_RATE as usize * CHANNELS)));
    let from = recording(input, &recorded, || play(shared, &sweep, channel, &recorded))?;

    let samples = recorded.lock().unwrap();
    let samples = &samples[from * CHANNELS..];
    if samples.iter().any(|s| s.abs() > 0.98) {
        bail!("Das Mikrofon übersteuert. Gain am Interface herunterdrehen.");
    }
    // Das Mikrofon hängt an einem der beiden Eingänge; es zählt der, der den Sweep besser hört.
    let (snr, db) = (0..CHANNELS)
        .map(|ch| {
            let mono: Vec<f32> = samples.iter().skip(ch).step_by(CHANNELS).copied().collect();
            response(&sweep, &mono)
        })
        .max_by(|a, b| a.0.total_cmp(&b.0))
        .expect("mindestens ein Kanal");
    if snr < MIN_SNR_DB {
        bail!("Der Sweep kommt am Mikrofon kaum an. Phantomspeisung (48 V), Gain und Lautstärke prüfen.");
    }
    Ok(db)
}

/// Spielt den Sweep und liefert, ab welchem aufgenommenen Frame er lief.
fn play(shared: &Shared, sweep: &[f32], channel: Channel, recorded: &Mutex<Vec<f32>>) -> Result<usize> {
    let frames = || recorded.lock().unwrap().len() / CHANNELS;
    wait(shared, SETTLE)?;
    if frames() == 0 {
        bail!("Das Interface liefert keinen Ton");
    }
    let from = frames();
    *shared.sweep.lock().unwrap() = Some(Playing::sweep(sweep.to_vec(), channel));
    let started = Instant::now();
    let length = Duration::from_secs_f64(sweep.len() as f64 / SAMPLE_RATE);
    if let Err(e) = wait(shared, length + TAIL) {
        fade_out(shared);
        return Err(e);
    }
    let played = shared.sweep.lock().unwrap().as_ref().map_or(0, |p| p.pos);
    if played < sweep.len() || frames() - from < sweep.len() {
        bail!("Aussetzer bei der Wiedergabe nach {:.0} s, bitte wiederholen", started.elapsed().as_secs_f64());
    }
    Ok(from)
}

fn wait(shared: &Shared, time: Duration) -> Result<()> {
    let end = Instant::now() + time;
    while Instant::now() < end {
        if shared.measure_stop.load(Ordering::Relaxed) {
            bail!("Abgebrochen");
        }
        thread::sleep(Duration::from_millis(50));
    }
    Ok(())
}

fn sweep(level: f32) -> Vec<f32> {
    let n = SWEEP as f64;
    let span = (TO / FROM).ln();
    let amplitude = 10f64.powf(level as f64 / 20.0);
    // Weich ein- und ausblenden, damit weder Bass noch Hochton knackt.
    let (fade_in, fade_out) = (0.1 * SAMPLE_RATE, 0.02 * SAMPLE_RATE);
    (0..SWEEP)
        .map(|i| {
            let t = i as f64;
            let phase = 2.0 * PI * FROM * n / SAMPLE_RATE / span * ((t / n * span).exp() - 1.0);
            let edge = (t / fade_in).min((n - 1.0 - t) / fade_out).clamp(0.0, 1.0);
            (phase.sin() * amplitude * (0.5 - 0.5 * (PI * edge).cos())) as f32
        })
        .collect()
}

/// Rauschabstand der Impulsantwort und Frequenzgang in dB an `POINTS` Stützstellen.
fn response(sweep: &[f32], recorded: &[f32]) -> (f64, Vec<f32>) {
    let load = |samples: &[f32]| {
        let mut data = vec![(0.0, 0.0); FFT];
        for (d, &s) in data.iter_mut().zip(samples) {
            d.0 = s as f64;
        }
        fft(&mut data);
        data
    };
    let (x, y) = (load(sweep), load(recorded));
    let floor = x.iter().map(|c| c.0 * c.0 + c.1 * c.1).fold(0.0, f64::max) * 1e-6;
    // Impulsantwort = Y/X; für die Rückrichtung reicht konjugieren, denn sie ist reell.
    let mut impulse: Vec<(f64, f64)> = x
        .iter()
        .zip(&y)
        .map(|(x, y)| {
            let power = x.0 * x.0 + x.1 * x.1 + floor;
            ((y.0 * x.0 + y.1 * x.1) / power / FFT as f64, -(y.1 * x.0 - y.0 * x.1) / power / FFT as f64)
        })
        .collect();
    fft(&mut impulse);

    // Der Direktschall kommt nach der Latenz, Verzerrungen landen am Ende des Puffers.
    let search = SAMPLE_RATE as usize;
    let peak = (0..search).max_by(|&a, &b| impulse[a].0.abs().total_cmp(&impulse[b].0.abs())).unwrap_or(0);
    let quiet = &impulse[peak + 2 * search..peak + 3 * search];
    let noise = (quiet.iter().map(|c| c.0 * c.0).sum::<f64>() / quiet.len() as f64).sqrt();
    let snr = 20.0 * (impulse[peak].0.abs().max(1e-30) / noise.max(1e-15)).log10();

    let before = (0.005 * SAMPLE_RATE) as usize;
    let length = (WINDOW_SECS * SAMPLE_RATE) as usize;
    let mut windowed = vec![(0.0, 0.0); FFT / 8];
    for (i, w) in windowed.iter_mut().take(before + length).enumerate() {
        let t = (i as f64 - before as f64) / if i < before { before as f64 } else { length as f64 };
        let source = (peak + i + FFT - before) % FFT;
        w.0 = impulse[source].0 * (0.5 + 0.5 * (PI * t).cos());
    }
    fft(&mut windowed);
    let bin = SAMPLE_RATE / windowed.len() as f64;
    let db = (0..POINTS)
        .map(|i| {
            let center = FROM * (TO / FROM).powf(i as f64 / (POINTS - 1) as f64);
            let width = 2f64.powf(SMOOTH_OCTAVES);
            let (lo, hi) = ((center / width / bin).floor() as usize, (center * width / bin).ceil() as usize);
            let power = windowed[lo..=hi].iter().map(|c| c.0 * c.0 + c.1 * c.1).sum::<f64>() / (hi - lo + 1) as f64;
            (10.0 * power.max(1e-20).log10()) as f32
        })
        .collect();
    (snr, db)
}

/// Radix-2, in place; die Länge muss eine Zweierpotenz sein.
fn fft(data: &mut [(f64, f64)]) {
    let n = data.len();
    let shift = usize::BITS - n.trailing_zeros();
    for i in 0..n {
        let j = i.reverse_bits() >> shift;
        if i < j {
            data.swap(i, j);
        }
    }
    let twiddles: Vec<(f64, f64)> = (0..n / 2)
        .map(|k| {
            let (sin, cos) = (-2.0 * PI * k as f64 / n as f64).sin_cos();
            (cos, sin)
        })
        .collect();
    let mut half = 1;
    while half < n {
        for block in data.chunks_exact_mut(2 * half) {
            let (a, b) = block.split_at_mut(half);
            for (k, (a, b)) in a.iter_mut().zip(b).enumerate() {
                let w = twiddles[k * (n / 2 / half)];
                let t = (b.0 * w.0 - b.1 * w.1, b.0 * w.1 + b.1 * w.0);
                *b = (a.0 - t.0, a.1 - t.1);
                *a = (a.0 + t.0, a.1 + t.1);
            }
        }
        half *= 2;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dsp::Eq;
    use crate::state::{BandType, EqState};

    /// Lautsprecher und Raum, gespielt vom eigenen EQ, samt Latenz und Rauschen.
    fn room(sweep: &[f32], state: &EqState, noise: f32) -> Vec<f32> {
        let mut stereo: Vec<f32> = sweep.iter().chain(&[0.0; 48_000]).flat_map(|&s| [s, s]).collect();
        Eq::new(state, SAMPLE_RATE).process(&mut stereo);
        let mut random = 1u32;
        let samples = stereo.iter().step_by(2).map(|s| {
            random = random.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            s * 0.3 + (random as f32 / u32::MAX as f32 - 0.5) * noise
        });
        std::iter::repeat_n(0.0, 3000).chain(samples).collect()
    }

    #[test]
    fn recovers_a_known_response_despite_noise_and_latency() {
        let mut state = EqState::default();
        for (i, (freq, gain, q)) in [(50.0, 9.0, 3.0), (400.0, -6.0, 1.0), (5000.0, 4.0, 1.0)].into_iter().enumerate() {
            let band = &mut state.channels[0][i];
            (band.kind, band.freq, band.gain, band.q) = (BandType::Peak, freq, gain, q);
        }
        let sweep = sweep(-30.0);
        let (snr, db) = response(&sweep, &room(&sweep, &state, 0.001));
        assert!(snr > MIN_SNR_DB, "{snr}");
        for (i, db) in db.iter().enumerate() {
            let freq = FROM * (TO / FROM).powf(i as f64 / (POINTS - 1) as f64);
            let expected = crate::dsp::bands_response_db(&state.channels[0], freq, SAMPLE_RATE) + 20.0 * 0.3f64.log10();
            if (25.0..18_000.0).contains(&freq) {
                assert!((*db as f64 - expected).abs() < 1.0, "{freq:.0} Hz: {db} statt {expected}");
            }
        }
    }

    #[test]
    fn rejects_a_recording_without_the_sweep() {
        let sweep = sweep(-30.0);
        let (snr, _) = response(&sweep, &room(&[0.0; SWEEP], &EqState::default(), 0.01));
        assert!(snr < MIN_SNR_DB, "{snr}");
        assert!(sweep.iter().all(|s| s.abs() <= 0.0317));
    }

    #[test]
    fn noise_is_loud_as_asked_and_moves_between_channels_without_clicks() {
        let mut playing = Playing::noise();
        let play = |playing: &mut Playing| {
            let mut out = vec![0u8; 2 * NOISE * 4 * CHANNELS];
            playing.fill(&mut out);
            let samples: Vec<f32> = out.chunks_exact(4).map(|b| f32::from_le_bytes([b[0], b[1], b[2], b[3]])).collect();
            [0, 1].map(|ch| samples.iter().skip(ch).step_by(CHANNELS).copied().collect::<Vec<_>>())
        };
        assert!(play(&mut playing).iter().flatten().all(|&s| s == 0.0), "ohne Pegel bleibt es still");
        playing.set(Channel::Left, 0.1);
        let [left, right] = play(&mut playing);
        assert!((peak_db(&left) + 20.0).abs() < 0.1, "{}", peak_db(&left));
        assert!(right.iter().all(|&s| s == 0.0));
        playing.set(Channel::Right, 0.1);
        let [left, right] = play(&mut playing);
        assert!(left[2000..].iter().all(|&s| s == 0.0));
        // Der Wechsel verteilt sich auf mindestens 100 Samples.
        assert!(left[0].abs() > 0.0 || left[..100].iter().any(|&s| s != 0.0));
        assert!((peak_db(&right) + 20.0).abs() < 0.1);
    }
}
