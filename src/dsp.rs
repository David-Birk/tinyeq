//! Biquads nach dem RBJ Audio-EQ-Cookbook und der geglättete 10-Band-EQ,
//! mit eigenen Bändern für jeden Kanal.
//!
//! Glättung: Frequenz (logarithmisch), Gain und Q laufen mit einem One-Pole-Filter
//! auf ihr Ziel zu, die Koeffizienten werden alle `BLOCK` Frames neu berechnet.
//! Typwechsel und An/Aus blenden das Band über `mix` aus und wieder ein, so dass
//! nie ein Filter mit fremdem Zustand hart umgeschaltet wird.

use std::f64::consts::PI;

use crate::state::{Band, BandType, Bands, EqState, NUM_BANDS};
pub use crate::state::CHANNELS;

pub const SAMPLE_RATE: f64 = 48_000.0;

/// Koeffizienten werden alle `BLOCK` Frames neu berechnet.
const BLOCK: usize = 32;
/// Zeitkonstante der Glättung. Nach etwa 3τ = 15 ms ist das Ziel erreicht.
const SMOOTH_TAU: f64 = 0.005;

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Coeffs {
    pub b0: f64,
    pub b1: f64,
    pub b2: f64,
    pub a1: f64,
    pub a2: f64,
}

impl Coeffs {
    pub const IDENTITY: Coeffs = Coeffs { b0: 1.0, b1: 0.0, b2: 0.0, a1: 0.0, a2: 0.0 };

    pub fn design(kind: BandType, freq: f64, gain_db: f64, q: f64, fs: f64) -> Coeffs {
        let freq = freq.clamp(1.0, fs * 0.49);
        let w0 = 2.0 * PI * freq / fs;
        let (sin, cos) = w0.sin_cos();
        let alpha = sin / (2.0 * q);
        let a = 10f64.powf(gain_db / 40.0);
        let shelf = 2.0 * a.sqrt() * alpha;

        let (b0, b1, b2, a0, a1, a2) = match kind {
            BandType::Peak => (
                1.0 + alpha * a,
                -2.0 * cos,
                1.0 - alpha * a,
                1.0 + alpha / a,
                -2.0 * cos,
                1.0 - alpha / a,
            ),
            BandType::LowShelf => (
                a * ((a + 1.0) - (a - 1.0) * cos + shelf),
                2.0 * a * ((a - 1.0) - (a + 1.0) * cos),
                a * ((a + 1.0) - (a - 1.0) * cos - shelf),
                (a + 1.0) + (a - 1.0) * cos + shelf,
                -2.0 * ((a - 1.0) + (a + 1.0) * cos),
                (a + 1.0) + (a - 1.0) * cos - shelf,
            ),
            BandType::HighShelf => (
                a * ((a + 1.0) + (a - 1.0) * cos + shelf),
                -2.0 * a * ((a - 1.0) + (a + 1.0) * cos),
                a * ((a + 1.0) + (a - 1.0) * cos - shelf),
                (a + 1.0) - (a - 1.0) * cos + shelf,
                2.0 * ((a - 1.0) - (a + 1.0) * cos),
                (a + 1.0) - (a - 1.0) * cos - shelf,
            ),
            BandType::LowPass => (
                (1.0 - cos) / 2.0,
                1.0 - cos,
                (1.0 - cos) / 2.0,
                1.0 + alpha,
                -2.0 * cos,
                1.0 - alpha,
            ),
            BandType::HighPass => (
                (1.0 + cos) / 2.0,
                -(1.0 + cos),
                (1.0 + cos) / 2.0,
                1.0 + alpha,
                -2.0 * cos,
                1.0 - alpha,
            ),
            BandType::Notch => (1.0, -2.0 * cos, 1.0, 1.0 + alpha, -2.0 * cos, 1.0 - alpha),
        };

        Coeffs { b0: b0 / a0, b1: b1 / a0, b2: b2 / a0, a1: a1 / a0, a2: a2 / a0 }
    }

    /// Betragsfrequenzgang bei `freq` in dB.
    pub fn magnitude_db(&self, freq: f64, fs: f64) -> f64 {
        let w = 2.0 * PI * freq / fs;
        let (s1, c1) = w.sin_cos();
        let (s2, c2) = (2.0 * w).sin_cos();
        let num_re = self.b0 + self.b1 * c1 + self.b2 * c2;
        let num_im = -(self.b1 * s1 + self.b2 * s2);
        let den_re = 1.0 + self.a1 * c1 + self.a2 * c2;
        let den_im = -(self.a1 * s1 + self.a2 * s2);
        let power = (num_re * num_re + num_im * num_im) / (den_re * den_re + den_im * den_im);
        10.0 * power.max(1e-24).log10()
    }
}

impl Band {
    pub fn coeffs(&self, fs: f64) -> Coeffs {
        Coeffs::design(self.kind, self.freq as f64, self.gain as f64, self.q as f64, fs)
    }
}

/// Summe aller aktiven Bänder eines Kanals ohne Preamp, in dB.
pub fn bands_response_db(bands: &Bands, freq: f64, fs: f64) -> f64 {
    bands
        .iter()
        .filter(|b| b.enabled)
        .map(|b| b.coeffs(fs).magnitude_db(freq, fs))
        .sum()
}

/// Preamp, der den höchsten Boost beider Kanäle genau ausgleicht (nie positiv).
pub fn suggested_preamp(state: &EqState, fs: f64) -> f32 {
    const POINTS: usize = 256;
    let (lo, hi) = (20f64.ln(), 20_000f64.ln());
    let max = state
        .channels
        .iter()
        .flat_map(|bands| {
            let grid = (0..POINTS).map(move |i| (lo + (hi - lo) * i as f64 / (POINTS - 1) as f64).exp());
            // Die Mittenfrequenzen dazunehmen, damit schmale Peaks nicht zwischen die Rasterpunkte fallen.
            let centers = bands.iter().filter(|b| b.enabled).map(|b| b.freq as f64);
            grid.chain(centers).map(move |f| bands_response_db(bands, f, fs))
        })
        .fold(f64::NEG_INFINITY, f64::max);
    (-max).min(0.0) as f32
}

/// Transposed Direct Form II, ein Kanal.
#[derive(Debug, Default, Clone, Copy)]
struct Tdf2 {
    z1: f64,
    z2: f64,
}

impl Tdf2 {
    #[inline]
    fn tick(&mut self, c: &Coeffs, x: f64) -> f64 {
        let y = c.b0 * x + self.z1;
        self.z1 = c.b1 * x - c.a1 * y + self.z2;
        self.z2 = c.b2 * x - c.a2 * y;
        y
    }
}

fn smooth(cur: &mut f64, target: f64, k: f64) -> bool {
    if *cur == target {
        return false;
    }
    *cur += (target - *cur) * k;
    if (target - *cur).abs() < 1e-6 {
        *cur = target;
    }
    true
}

/// Geglätteter Wert mit linearer Interpolation innerhalb eines Blocks.
#[derive(Debug, Clone, Copy)]
struct Ramp {
    prev: f64,
    cur: f64,
    target: f64,
}

impl Ramp {
    fn new(value: f64) -> Ramp {
        Ramp { prev: value, cur: value, target: value }
    }

    fn step(&mut self, k: f64) {
        self.prev = self.cur;
        smooth(&mut self.cur, self.target, k);
    }

    #[inline]
    fn at(&self, t: f64) -> f64 {
        self.prev + (self.cur - self.prev) * t
    }
}

struct BandProc {
    target: Band,
    /// Der Typ, der gerade läuft. Weicht er vom Ziel ab, wird erst ausgeblendet.
    kind: BandType,
    log_freq: f64,
    gain: f64,
    log_q: f64,
    mix: Ramp,
    coeffs: Coeffs,
    /// Jedes Band gehört zu genau einem Kanal.
    state: Tdf2,
}

impl BandProc {
    fn new(band: Band, fs: f64) -> BandProc {
        let mut p = BandProc {
            target: band,
            kind: band.kind,
            log_freq: 0.0,
            gain: 0.0,
            log_q: 0.0,
            mix: Ramp::new(if band.enabled { 1.0 } else { 0.0 }),
            coeffs: Coeffs::IDENTITY,
            state: Tdf2::default(),
        };
        p.snap(fs);
        p
    }

    fn design(&self, fs: f64) -> Coeffs {
        Coeffs::design(self.kind, self.log_freq.exp(), self.gain, self.log_q.exp(), fs)
    }

    fn snap(&mut self, fs: f64) {
        self.kind = self.target.kind;
        self.log_freq = (self.target.freq as f64).ln();
        self.gain = self.target.gain as f64;
        self.log_q = (self.target.q as f64).ln();
        self.coeffs = self.design(fs);
    }

    fn at_target(&self) -> bool {
        self.kind == self.target.kind
            && self.log_freq == (self.target.freq as f64).ln()
            && self.gain == self.target.gain as f64
            && self.log_q == (self.target.q as f64).ln()
    }

    fn update(&mut self, k: f64, fs: f64) {
        let wanted = self.target.enabled && self.kind == self.target.kind;
        self.mix.target = if wanted { 1.0 } else { 0.0 };
        self.mix.step(k);

        if !self.active() {
            // Stumm: Typwechsel und Sprünge sind hier unhörbar.
            if !self.at_target() {
                self.snap(fs);
            }
            self.state = Tdf2::default();
            return;
        }

        let moved = smooth(&mut self.log_freq, (self.target.freq as f64).ln(), k)
            | smooth(&mut self.gain, self.target.gain as f64, k)
            | smooth(&mut self.log_q, (self.target.q as f64).ln(), k);
        if moved {
            self.coeffs = self.design(fs);
        }
    }

    fn active(&self) -> bool {
        self.mix.cur > 0.0 || self.mix.prev > 0.0
    }
}

pub struct Eq {
    fs: f64,
    k: f64,
    /// `bands[ch]` ist die Filterkette für Kanal `ch`.
    bands: [[BandProc; NUM_BANDS]; CHANNELS],
    preamp: Ramp,
    wet: Ramp,
    /// 1 normal, 0 stumm.
    out: Ramp,
}

impl Eq {
    pub fn new(state: &EqState, fs: f64) -> Eq {
        Eq {
            fs,
            k: 1.0 - (-(BLOCK as f64) / (SMOOTH_TAU * fs)).exp(),
            bands: std::array::from_fn(|ch| {
                std::array::from_fn(|i| BandProc::new(state.channels[ch][i], fs))
            }),
            preamp: Ramp::new(db_to_lin(state.preamp)),
            wet: Ramp::new(if state.bypass { 0.0 } else { 1.0 }),
            out: Ramp::new(1.0),
        }
    }

    /// Neues Ziel setzen; der EQ läuft geglättet dorthin.
    pub fn set_state(&mut self, state: &EqState) {
        for (procs, bands) in self.bands.iter_mut().zip(state.channels.iter()) {
            for (proc, band) in procs.iter_mut().zip(bands.iter()) {
                proc.target = *band;
            }
        }
        self.preamp.target = db_to_lin(state.preamp);
        self.wet.target = if state.bypass { 0.0 } else { 1.0 };
    }

    /// Blendet den Ausgang aus oder wieder ein, auch im Bypass.
    pub fn set_muted(&mut self, muted: bool) {
        self.out.target = if muted { 0.0 } else { 1.0 };
    }

    /// Verarbeitet interleavte Samples mit `CHANNELS` Kanälen in place.
    pub fn process(&mut self, samples: &mut [f32]) {
        for block in samples.chunks_mut(BLOCK * CHANNELS) {
            self.process_block(block);
        }
    }

    fn process_block(&mut self, block: &mut [f32]) {
        let frames = block.len() / CHANNELS;
        if frames == 0 {
            return;
        }
        for band in self.bands.iter_mut().flatten() {
            band.update(self.k, self.fs);
        }
        self.preamp.step(self.k);
        self.wet.step(self.k);
        self.out.step(self.k);

        for (i, frame) in block.chunks_exact_mut(CHANNELS).enumerate() {
            let t = (i + 1) as f64 / frames as f64;
            let gain = self.preamp.at(t);
            let wet = self.wet.at(t);
            let out = self.out.at(t);
            for (ch, sample) in frame.iter_mut().enumerate() {
                let dry = *sample as f64;
                let mut x = dry * gain;
                for band in self.bands[ch].iter_mut().filter(|b| b.active()) {
                    let mix = band.mix.at(t);
                    let y = band.state.tick(&band.coeffs, x);
                    x += mix * (y - x);
                }
                *sample = (out * (dry + wet * (x - dry))) as f32;
            }
        }
    }
}

fn db_to_lin(db: f32) -> f64 {
    10f64.powf(db as f64 / 20.0)
}

#[cfg(test)]
mod tests {
    use super::*;

    const FS: f64 = SAMPLE_RATE;

    /// Setzt Band `id` auf beiden Kanälen.
    fn state_with(id: usize, kind: BandType, freq: f32, gain: f32, q: f32) -> EqState {
        let mut state = EqState::default();
        for bands in &mut state.channels {
            bands[id] = Band { kind, freq, gain, q, enabled: true };
        }
        state
    }

    /// Schickt einen Sinus durch den EQ und misst die Verstärkung je Kanal in der zweiten Hälfte.
    fn sine_gain_db_per_channel(eq: &mut Eq, freq: f64) -> [f64; CHANNELS] {
        let amp = 0.25;
        let n = (FS * 0.5) as usize;
        let mut peak = [0.0f64; CHANNELS];
        for start in (0..n).step_by(1024) {
            let frames = 1024.min(n - start);
            let mut buf: Vec<f32> = (0..frames)
                .flat_map(|i| {
                    let s = (amp * (2.0 * PI * freq * (start + i) as f64 / FS).sin()) as f32;
                    [s; CHANNELS]
                })
                .collect();
            eq.process(&mut buf);
            if start >= n / 2 {
                for frame in buf.chunks_exact(CHANNELS) {
                    for (p, &s) in peak.iter_mut().zip(frame) {
                        *p = p.max(s.abs() as f64);
                    }
                }
            }
        }
        peak.map(|p| 20.0 * (p / amp).log10())
    }

    /// Verstärkung des lautesten Kanals.
    fn sine_gain_db(eq: &mut Eq, freq: f64) -> f64 {
        sine_gain_db_per_channel(eq, freq).into_iter().fold(f64::NEG_INFINITY, f64::max)
    }

    #[test]
    fn peak_hits_gain_at_center() {
        let c = Coeffs::design(BandType::Peak, 1000.0, 6.0, 1.0, FS);
        assert!((c.magnitude_db(1000.0, FS) - 6.0).abs() < 1e-6);
        assert!(c.magnitude_db(20.0, FS).abs() < 0.1);
    }

    #[test]
    fn zero_gain_peak_is_flat() {
        let c = Coeffs::design(BandType::Peak, 1000.0, 0.0, 1.0, FS);
        for f in [20.0, 500.0, 1000.0, 5000.0, 20000.0] {
            assert!(c.magnitude_db(f, FS).abs() < 1e-9);
        }
    }

    #[test]
    fn lowpass_is_minus_3db_at_cutoff() {
        let c = Coeffs::design(BandType::LowPass, 1000.0, 0.0, std::f64::consts::FRAC_1_SQRT_2, FS);
        assert!((c.magnitude_db(1000.0, FS) + 3.0103).abs() < 0.01);
        assert!(c.magnitude_db(20.0, FS).abs() < 0.01);
    }

    #[test]
    fn shelves_reach_their_gain() {
        let low = Coeffs::design(BandType::LowShelf, 100.0, 6.0, 0.707, FS);
        assert!((low.magnitude_db(20.0, FS) - 6.0).abs() < 0.3);
        assert!(low.magnitude_db(10_000.0, FS).abs() < 0.1);
        let high = Coeffs::design(BandType::HighShelf, 5000.0, 6.0, 0.707, FS);
        assert!((high.magnitude_db(20_000.0, FS) - 6.0).abs() < 0.3);
        assert!(high.magnitude_db(50.0, FS).abs() < 0.1);
    }

    #[test]
    fn notch_removes_center() {
        let c = Coeffs::design(BandType::Notch, 1000.0, 0.0, 5.0, FS);
        assert!(c.magnitude_db(1000.0, FS) < -60.0);
    }

    #[test]
    fn suggested_preamp_compensates_boost() {
        assert_eq!(suggested_preamp(&EqState::default(), FS), 0.0);
        let state = state_with(3, BandType::Peak, 250.0, 6.0, 1.0);
        assert!((suggested_preamp(&state, FS) + 6.0).abs() < 0.05);
    }

    #[test]
    fn flat_eq_passes_signal() {
        let mut eq = Eq::new(&EqState::default(), FS);
        assert!(sine_gain_db(&mut eq, 1000.0).abs() < 0.05);
    }

    #[test]
    fn eq_matches_designed_gain() {
        let mut eq = Eq::new(&state_with(5, BandType::Peak, 1000.0, 6.0, 1.0), FS);
        assert!((sine_gain_db(&mut eq, 1000.0) - 6.0).abs() < 0.1);
    }

    #[test]
    fn channels_are_equalized_independently() {
        let mut state = EqState::default();
        state.channels[0][2] = Band { kind: BandType::Peak, freq: 128.5, gain: -4.7, q: 6.0, enabled: true };
        state.channels[1][2] = Band { kind: BandType::Peak, freq: 144.6, gain: -4.3, q: 6.0, enabled: true };
        let mut eq = Eq::new(&state, FS);

        for freq in [128.5, 144.6, 1000.0] {
            let [l, r] = sine_gain_db_per_channel(&mut eq, freq);
            let want_l = bands_response_db(&state.channels[0], freq, FS);
            let want_r = bands_response_db(&state.channels[1], freq, FS);
            assert!((l - want_l).abs() < 0.1, "L bei {freq} Hz: {l}, erwartet {want_l}");
            assert!((r - want_r).abs() < 0.1, "R bei {freq} Hz: {r}, erwartet {want_r}");
        }
        // Und die Kanäle unterscheiden sich tatsächlich.
        assert!((bands_response_db(&state.channels[0], 128.5, FS) + 4.7).abs() < 1e-3);
        assert!(bands_response_db(&state.channels[1], 128.5, FS) > -2.0);
    }

    #[test]
    fn suggested_preamp_uses_louder_channel() {
        let mut state = EqState::default();
        state.channels[1][3] = Band { kind: BandType::Peak, freq: 250.0, gain: 6.0, q: 1.0, enabled: true };
        assert!((suggested_preamp(&state, FS) + 6.0).abs() < 0.05);
    }

    #[test]
    fn smoothed_change_reaches_target() {
        let mut eq = Eq::new(&EqState::default(), FS);
        eq.set_state(&state_with(5, BandType::Peak, 1000.0, 6.0, 1.0));
        assert!((sine_gain_db(&mut eq, 1000.0) - 6.0).abs() < 0.1);
    }

    #[test]
    fn type_change_crossfades_to_new_filter() {
        let mut eq = Eq::new(&state_with(5, BandType::Peak, 1000.0, 6.0, 1.0), FS);
        eq.set_state(&state_with(5, BandType::HighPass, 1000.0, 0.0, 0.707));
        let gain = sine_gain_db(&mut eq, 100.0);
        assert!(gain.is_finite() && gain < -30.0, "gain = {gain}");
    }

    #[test]
    fn mute_fades_out_without_a_step() {
        let mut eq = Eq::new(&EqState::default(), FS);
        eq.set_muted(true);
        let mut buf = vec![0.5f32; 9600 * CHANNELS];
        eq.process(&mut buf);
        assert!(buf.windows(3).all(|w| (w[2] - w[0]).abs() < 0.01), "kein Sprung");
        assert_eq!(buf[buf.len() - 1], 0.0);
    }

    #[test]
    fn bypass_is_bit_exact() {
        let mut state = state_with(5, BandType::Peak, 1000.0, 12.0, 1.0);
        state.bypass = true;
        let mut eq = Eq::new(&state, FS);
        let input: Vec<f32> = (0..4096).map(|i| ((i as f32) * 0.01).sin() * 0.5).collect();
        let mut buf = input.clone();
        eq.process(&mut buf);
        assert_eq!(buf, input);
    }
}
