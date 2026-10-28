//! EQ-Zustand, wie er gespeichert und über das Protokoll ausgetauscht wird.

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::{env, fs, io};

use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};

pub const NUM_BANDS: usize = 10;
pub const MAX_GAIN_DB: f32 = 24.0;
pub const MAX_PRESET_NAME: usize = 40;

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
        let mut state: EqState = read_json(path).unwrap_or_default();
        state.bands = clamp_bands(state.bands);
        state.preamp = state.preamp.clamp(-MAX_GAIN_DB, MAX_GAIN_DB);
        state
    }

    pub fn save(&self, path: &Path) -> io::Result<()> {
        write_json(path, self)
    }

    pub fn preset(&self) -> Preset {
        Preset { bands: self.bands, preamp: self.preamp }
    }

    /// Übernimmt Bänder und Preamp; Bypass bleibt, wie er ist.
    pub fn apply_preset(&mut self, preset: &Preset) {
        self.bands = preset.bands;
        self.preamp = preset.preamp;
    }
}

/// Gespeicherte Einstellung: Bänder und Preamp, ohne Bypass.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct Preset {
    pub bands: [Band; NUM_BANDS],
    pub preamp: f32,
}

/// Presets nach Namen, alphabetisch sortiert.
pub type Presets = BTreeMap<String, Preset>;

/// Lädt die Presets, bei Fehlern keine.
pub fn load_presets(path: &Path) -> Presets {
    let mut presets: Presets = read_json(path).unwrap_or_default();
    for preset in presets.values_mut() {
        preset.bands = clamp_bands(preset.bands);
        preset.preamp = preset.preamp.clamp(-MAX_GAIN_DB, MAX_GAIN_DB);
    }
    presets
}

pub fn save_presets(path: &Path, presets: &Presets) -> io::Result<()> {
    write_json(path, presets)
}

/// Name des ersten Presets, das genau dem aktuellen Zustand entspricht.
pub fn matching_preset(state: &EqState, presets: &Presets) -> Option<String> {
    let current = state.preset();
    presets.iter().find(|(_, p)| **p == current).map(|(name, _)| name.clone())
}

/// Bereinigter Preset-Name oder eine Fehlermeldung.
pub fn preset_name(name: &str) -> Result<String, String> {
    let name = name.trim();
    if name.is_empty() {
        return Err("Preset-Name fehlt".into());
    }
    if name.chars().count() > MAX_PRESET_NAME {
        return Err(format!("Preset-Name ist länger als {MAX_PRESET_NAME} Zeichen"));
    }
    if name.chars().any(char::is_control) {
        return Err("Preset-Name enthält Steuerzeichen".into());
    }
    Ok(name.to_string())
}

fn clamp_bands(bands: [Band; NUM_BANDS]) -> [Band; NUM_BANDS] {
    bands.map(Band::clamped)
}

/// `None`, wenn die Datei fehlt oder nicht lesbar ist; Letzteres wird gemeldet.
fn read_json<T: DeserializeOwned>(path: &Path) -> Option<T> {
    let text = match fs::read_to_string(path) {
        Ok(text) => text,
        Err(e) if e.kind() == io::ErrorKind::NotFound => return None,
        Err(e) => {
            eprintln!("{} nicht lesbar ({e}), starte mit Standardwerten", path.display());
            return None;
        }
    };
    serde_json::from_str(&text)
        .map_err(|e| eprintln!("{} nicht lesbar ({e}), starte mit Standardwerten", path.display()))
        .ok()
}

fn write_json<T: Serialize + ?Sized>(path: &Path, value: &T) -> io::Result<()> {
    if let Some(dir) = path.parent() {
        fs::create_dir_all(dir)?;
    }
    // Erst in eine Temp-Datei schreiben, damit ein Absturz nie eine halbe Datei hinterlässt.
    let tmp = path.with_extension("json.tmp");
    fs::write(&tmp, serde_json::to_string_pretty(value)?)?;
    fs::rename(tmp, path)
}

/// `~/.config/tinyeq` (bzw. unter `$XDG_CONFIG_HOME`).
fn config_dir() -> PathBuf {
    env::var_os("XDG_CONFIG_HOME")
        .map(PathBuf::from)
        .or_else(|| env::var_os("HOME").map(|home| PathBuf::from(home).join(".config")))
        .unwrap_or_else(|| PathBuf::from("."))
        .join("tinyeq")
}

pub fn state_path() -> PathBuf {
    config_dir().join("state.json")
}

pub fn presets_path() -> PathBuf {
    config_dir().join("presets.json")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn matches_preset_ignoring_bypass() {
        let mut state = EqState::default();
        state.bands[2].gain = 4.0;
        let mut presets = Presets::new();
        presets.insert("Bass".into(), state.preset());
        state.bypass = true;
        assert_eq!(matching_preset(&state, &presets).as_deref(), Some("Bass"));
        state.preamp = -1.0;
        assert_eq!(matching_preset(&state, &presets), None);
    }

    #[test]
    fn validates_preset_names() {
        assert_eq!(preset_name("  Abend ").unwrap(), "Abend");
        assert!(preset_name("   ").is_err());
        assert!(preset_name("a\nb").is_err());
        assert!(preset_name(&"x".repeat(MAX_PRESET_NAME + 1)).is_err());
    }
}
