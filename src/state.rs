//! EQ-Zustand, wie er gespeichert und über das Protokoll ausgetauscht wird.

use std::path::{Path, PathBuf};
use std::{env, fs, io};

use serde::{Deserialize, Serialize};

pub const NUM_BANDS: usize = 10;
pub const MAX_GAIN_DB: f32 = 24.0;

const DEFAULT_FREQS: [f32; NUM_BANDS] =
    [32.0, 64.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0];

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, clap::ValueEnum)]
#[serde(rename_all = "snake_case")]
pub enum BandType {
    Peak,
    LowShelf,
    HighShelf,
    LowPass,
    HighPass,
    Notch,
}

impl BandType {
    pub fn label(self) -> &'static str {
        match self {
            BandType::Peak => "peak",
            BandType::LowShelf => "low-shelf",
            BandType::HighShelf => "high-shelf",
            BandType::LowPass => "low-pass",
            BandType::HighPass => "high-pass",
            BandType::Notch => "notch",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct Band {
    #[serde(rename = "type")]
    pub kind: BandType,
    pub freq: f32,
    pub gain: f32,
    pub q: f32,
    pub enabled: bool,
}

impl Band {
    pub fn clamped(self) -> Band {
        Band {
            freq: self.freq.clamp(10.0, 20_000.0),
            gain: self.gain.clamp(-MAX_GAIN_DB, MAX_GAIN_DB),
            q: self.q.clamp(0.1, 20.0),
            ..self
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct EqState {
    pub bands: [Band; NUM_BANDS],
    pub preamp: f32,
    pub bypass: bool,
}

impl Default for EqState {
    fn default() -> Self {
        EqState {
            bands: DEFAULT_FREQS.map(|freq| Band {
                kind: BandType::Peak,
                freq,
                gain: 0.0,
                q: 1.0,
                enabled: true,
            }),
            preamp: 0.0,
            bypass: false,
        }
    }
}

impl EqState {
    /// Lädt den gespeicherten Zustand, bei Fehlern die Standardwerte.
    pub fn load(path: &Path) -> EqState {
        let loaded = fs::read_to_string(path)
            .map_err(|e| e.to_string())
            .and_then(|s| serde_json::from_str::<EqState>(&s).map_err(|e| e.to_string()));
        match loaded {
            Ok(mut state) => {
                for band in &mut state.bands {
                    *band = band.clamped();
                }
                state.preamp = state.preamp.clamp(-MAX_GAIN_DB, MAX_GAIN_DB);
                state
            }
            Err(e) => {
                if path.exists() {
                    eprintln!("{} nicht lesbar ({e}), starte mit Standardwerten", path.display());
                }
                EqState::default()
            }
        }
    }

    pub fn save(&self, path: &Path) -> io::Result<()> {
        if let Some(dir) = path.parent() {
            fs::create_dir_all(dir)?;
        }
        // Erst in eine Temp-Datei schreiben, damit ein Absturz nie eine halbe Datei hinterlässt.
        let tmp = path.with_extension("json.tmp");
        fs::write(&tmp, serde_json::to_string_pretty(self)?)?;
        fs::rename(tmp, path)
    }
}

/// `~/.config/tinyeq/state.json` (bzw. unter `$XDG_CONFIG_HOME`).
pub fn state_path() -> PathBuf {
    let base = env::var_os("XDG_CONFIG_HOME")
        .map(PathBuf::from)
        .or_else(|| env::var_os("HOME").map(|home| PathBuf::from(home).join(".config")))
        .unwrap_or_else(|| PathBuf::from("."));
    base.join("tinyeq").join("state.json")
}
