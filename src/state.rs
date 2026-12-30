//! EQ-Zustand, wie er gespeichert und über das Protokoll ausgetauscht wird.
//!
//! Jeder Kanal (links, rechts) hat seine eigenen `NUM_BANDS` Bänder.
//! Preamp und Bypass gelten für beide Kanäle.

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};
use std::{env, fs, io};

use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};

pub const NUM_BANDS: usize = 14;
pub const CHANNELS: usize = 2;
pub const MAX_GAIN_DB: f32 = 24.0;
/// So weit senkt Anti-Clip den Preamp pro Schritt.
pub const ANTI_CLIP_STEP_DB: f32 = 0.5;
pub const MAX_PRESET_NAME: usize = 40;

/// Die letzten vier kamen später dazu; hinten, damit die Nummern der ersten zehn gleich bleiben.
const DEFAULT_FREQS: [f32; NUM_BANDS] = [
    32.0, 64.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0, 90.0, 350.0, 1400.0, 5600.0,
];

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

/// Ein Ausgangskanal. Im JSON `"left"` / `"right"`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, clap::ValueEnum)]
#[serde(rename_all = "snake_case")]
pub enum Channel {
    #[value(alias = "l")]
    Left,
    #[value(alias = "r")]
    Right,
}

impl Channel {
    pub const ALL: [Channel; CHANNELS] = [Channel::Left, Channel::Right];

    pub fn index(self) -> usize {
        match self {
            Channel::Left => 0,
            Channel::Right => 1,
        }
    }

    pub fn other(self) -> Channel {
        match self {
            Channel::Left => Channel::Right,
            Channel::Right => Channel::Left,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Channel::Left => "Links",
            Channel::Right => "Rechts",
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

pub type Bands = [Band; NUM_BANDS];
/// `[0]` links, `[1]` rechts.
pub type ChannelBands = [Bands; CHANNELS];

fn default_bands() -> Bands {
    DEFAULT_FREQS.map(|freq| Band { kind: BandType::Peak, freq, gain: 0.0, q: 1.0, enabled: true })
}

/// Liest `channels` oder, im alten Format, `bands` für beide Kanäle. Dateien mit weniger
/// Bändern (früher 10) werden mit neutralen aufgefüllt, der Klang bleibt also gleich.
fn channels_or_legacy(channels: Option<[Vec<Band>; CHANNELS]>, bands: Option<Vec<Band>>) -> ChannelBands {
    let Some(channels) = channels.or_else(|| bands.map(|b| [b.clone(), b])) else {
        return [default_bands(); CHANNELS];
    };
    channels.map(|saved| {
        let mut bands = default_bands();
        for (band, saved) in bands.iter_mut().zip(saved) {
            *band = saved;
        }
        bands
    })
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(from = "StateRepr")]
pub struct EqState {
    pub channels: ChannelBands,
    pub preamp: f32,
    pub bypass: bool,
    /// Preamp bei (drohendem) Clipping automatisch senken.
    pub anti_clip: bool,
    /// Preamp bei viel Luft langsam bis 0 dB anheben; wirkt nur zusammen mit Anti-Clip.
    pub auto_raise: bool,
}

/// Lesen auch des alten Formats mit nur einem Bandsatz (`bands`) für beide Kanäle.
#[derive(Deserialize)]
struct StateRepr {
    #[serde(default)]
    channels: Option<[Vec<Band>; CHANNELS]>,
    #[serde(default)]
    bands: Option<Vec<Band>>,
    #[serde(default)]
    preamp: f32,
    #[serde(default)]
    bypass: bool,
    #[serde(default)]
    anti_clip: Option<bool>,
    #[serde(default)]
    auto_raise: Option<bool>,
}

impl From<StateRepr> for EqState {
    fn from(r: StateRepr) -> EqState {
        EqState {
            channels: channels_or_legacy(r.channels, r.bands),
            preamp: r.preamp,
            bypass: r.bypass,
            // Fehlt in älteren Dateien; der Schutz ist dann an.
            anti_clip: r.anti_clip.unwrap_or(true),
            auto_raise: r.auto_raise.unwrap_or(true),
        }
    }
}

impl Default for EqState {
    fn default() -> Self {
        EqState { channels: [default_bands(); CHANNELS], preamp: 0.0, bypass: false, anti_clip: true, auto_raise: true }
    }
}

impl EqState {
    pub fn bands(&self, channel: Channel) -> &Bands {
        &self.channels[channel.index()]
    }

    /// Haben beide Kanäle dieselben Bänder?
    pub fn linked(&self) -> bool {
        self.channels.iter().all(|c| *c == self.channels[0])
    }

    /// Lädt den gespeicherten Zustand, bei Fehlern die Standardwerte.
    pub fn load(path: &Path) -> EqState {
        let mut state: EqState = read_json(path).unwrap_or_default();
        state.channels = clamp_channels(state.channels);
        state.preamp = state.preamp.clamp(-MAX_GAIN_DB, MAX_GAIN_DB);
        state
    }

    pub fn save(&self, path: &Path) -> io::Result<()> {
        write_json(path, self)
    }

    pub fn preset(&self) -> Preset {
        Preset { channels: self.channels, preamp: self.preamp }
    }

    /// Übernimmt Bänder und Preamp; Bypass bleibt, wie er ist.
    pub fn apply_preset(&mut self, preset: &Preset) {
        self.channels = preset.channels;
        self.preamp = preset.preamp;
    }
}

/// Gespeicherte Einstellung: Bänder beider Kanäle und Preamp, ohne Bypass.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(from = "PresetRepr")]
pub struct Preset {
    pub channels: ChannelBands,
    pub preamp: f32,
}

impl Preset {
    pub fn clamped(self) -> Preset {
        Preset { channels: clamp_channels(self.channels), preamp: self.preamp.clamp(-MAX_GAIN_DB, MAX_GAIN_DB) }
    }
}

/// Alte Presets haben nur `bands`; die gelten dann für beide Kanäle.
#[derive(Deserialize)]
struct PresetRepr {
    #[serde(default)]
    channels: Option<[Vec<Band>; CHANNELS]>,
    #[serde(default)]
    bands: Option<Vec<Band>>,
    #[serde(default)]
    preamp: f32,
}

impl From<PresetRepr> for Preset {
    fn from(r: PresetRepr) -> Preset {
        Preset { channels: channels_or_legacy(r.channels, r.bands), preamp: r.preamp }
    }
}

/// Presets nach Namen, alphabetisch sortiert.
pub type Presets = BTreeMap<String, Preset>;

/// Lädt die Presets, bei Fehlern keine.
pub fn load_presets(path: &Path) -> Presets {
    let mut presets: Presets = read_json(path).unwrap_or_default();
    for preset in presets.values_mut() {
        *preset = preset.clamped();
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

fn clamp_channels(channels: ChannelBands) -> ChannelBands {
    channels.map(|bands| bands.map(Band::clamped))
}

/// `None`, wenn die Datei fehlt oder nicht lesbar ist. Eine unlesbare Datei wird beiseitegelegt,
/// damit das nächste Speichern sie nicht überschreibt.
fn read_json<T: DeserializeOwned>(path: &Path) -> Option<T> {
    let result = match fs::read_to_string(path) {
        Ok(text) => serde_json::from_str(&text).map_err(io::Error::from),
        Err(e) if e.kind() == io::ErrorKind::NotFound => return None,
        Err(e) => Err(e),
    };
    result
        .map_err(|e| {
            let now = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_secs();
            let aside = path.with_extension(format!("json.defekt-{now}"));
            eprintln!("{} nicht lesbar ({e}), starte mit Standardwerten", path.display());
            match fs::rename(path, &aside) {
                Ok(()) => eprintln!("Alte Datei liegt in {}", aside.display()),
                Err(e) => eprintln!("Alte Datei lässt sich nicht beiseitelegen: {e}"),
            }
        })
        .ok()
}

fn backup_path(path: &Path) -> PathBuf {
    path.with_extension("json.bak")
}

/// Kopiert Zustand und Presets vor einem Update nach `*.json.bak`.
pub fn backup_files(paths: &[PathBuf]) -> io::Result<()> {
    for path in paths {
        match fs::copy(path, backup_path(path)) {
            Err(e) if e.kind() == io::ErrorKind::NotFound => {
                // Keine Sicherung eines früheren Updates stehen lassen.
                let _ = fs::remove_file(backup_path(path));
            }
            result => {
                result?;
            }
        }
    }
    Ok(())
}

/// Holt die Dateien zurück, wenn die alte Version nach einem misslungenen Update wieder startet.
pub fn restore_files(paths: &[PathBuf]) {
    for path in paths {
        match fs::copy(backup_path(path), path) {
            Err(e) if e.kind() != io::ErrorKind::NotFound => {
                eprintln!("{} lässt sich nicht zurückholen: {e}", path.display());
            }
            _ => {}
        }
    }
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

pub fn auth_path() -> PathBuf {
    config_dir().join("auth.json")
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
        state.channels[0][2].gain = 4.0;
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

    #[test]
    fn roundtrip_keeps_channels_separate() {
        let mut state = EqState::default();
        state.channels[1][2].gain = -4.5;
        let json = serde_json::to_string(&state).unwrap();
        let back: EqState = serde_json::from_str(&json).unwrap();
        assert_eq!(back, state);
        assert!(!back.linked());
    }

    /// Wandelt neues JSON (`channels`) ins alte Format mit `bands` = linker Kanal.
    fn to_legacy(mut value: serde_json::Value) -> serde_json::Value {
        let obj = value.as_object_mut().unwrap();
        let channels = obj.remove("channels").unwrap();
        obj.insert("bands".into(), channels[0].clone());
        obj.remove("anti_clip");
        value
    }

    #[test]
    fn loads_old_single_band_state_for_both_channels() {
        let mut state = EqState::default();
        state.channels[0][3].gain = -3.0;
        state.preamp = -2.0;
        let old = to_legacy(serde_json::to_value(state).unwrap());

        let loaded: EqState = serde_json::from_value(old).unwrap();
        assert_eq!(loaded.channels[0][3].gain, -3.0);
        assert_eq!(loaded.channels[1][3].gain, -3.0);
        assert_eq!(loaded.preamp, -2.0);
        assert!(loaded.anti_clip);
        assert!(loaded.linked());
    }

    #[test]
    fn fills_files_with_ten_bands_without_changing_the_sound() {
        let mut state = EqState { preamp: -6.0, ..EqState::default() };
        state.channels[1][9].gain = 4.0;
        let mut value = serde_json::to_value(state).unwrap();
        for bands in value["channels"].as_array_mut().unwrap() {
            bands.as_array_mut().unwrap().truncate(10);
        }
        let loaded: EqState = serde_json::from_value(value).unwrap();
        assert_eq!(loaded, state);
    }

    #[test]
    fn keeps_unreadable_files_and_restores_backups() {
        let dir = env::temp_dir().join(format!("tinyeq-test-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        let path = dir.join("presets.json");
        let mut presets = Presets::new();
        presets.insert("Bass".into(), EqState::default().preset());
        save_presets(&path, &presets).unwrap();
        backup_files(&[path.clone()]).unwrap();

        fs::write(&path, "kaputt").unwrap();
        assert!(load_presets(&path).is_empty());
        assert!(!path.exists());
        let aside = fs::read_dir(&dir).unwrap().flatten().find(|e| e.file_name().to_string_lossy().contains("defekt"));
        assert_eq!(fs::read_to_string(aside.unwrap().path()).unwrap(), "kaputt");

        restore_files(&[path.clone()]);
        assert_eq!(load_presets(&path), presets);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn loads_old_presets_for_both_channels() {
        let mut state = EqState::default();
        state.channels[0][5].gain = 1.1;
        let mut presets = serde_json::Map::new();
        presets.insert("Alt".into(), to_legacy(serde_json::to_value(state.preset()).unwrap()));

        let loaded: Presets = serde_json::from_value(serde_json::Value::Object(presets)).unwrap();
        let preset = loaded["Alt"];
        assert_eq!(preset.channels[0][5].gain, 1.1);
        assert_eq!(preset.channels[1][5].gain, 1.1);
    }
}
