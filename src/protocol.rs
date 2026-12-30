//! Steuerprotokoll: eine JSON-Zeile pro Anfrage, eine JSON-Zeile als Antwort.
//! Derselbe Satz Nachrichten geht in M2 über WebSocket.
//!
//! ```text
//! {"cmd":"set_band","id":3,"channel":"left","type":"peak","freq":250,"gain":-3.5,"q":1.4}
//! {"ok":true,"state":{...},"suggested_preamp":0.0,"meters":{...}}
//! ```

use serde::{Deserialize, Serialize};

use crate::dsp::{self, CHANNELS};
use crate::state::{self, BandType, Channel, EqState, Presets, MAX_GAIN_DB, NUM_BANDS};

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "cmd", rename_all = "snake_case")]
pub enum Request {
    GetState,
    /// Nicht angegebene Felder bleiben, wie sie sind. Ohne `channel` gilt die
    /// Änderung für beide Kanäle.
    SetBand {
        id: usize,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        channel: Option<Channel>,
        #[serde(rename = "type", default, skip_serializing_if = "Option::is_none")]
        kind: Option<BandType>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        freq: Option<f32>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        gain: Option<f32>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        q: Option<f32>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        enabled: Option<bool>,
    },
    SetPreamp {
        gain: f32,
    },
    /// Ohne `on` wird umgeschaltet.
    Bypass {
        #[serde(default, skip_serializing_if = "Option::is_none")]
        on: Option<bool>,
    },
    /// Anti-Clip an/aus; ohne `on` wird umgeschaltet.
    AntiClip {
        #[serde(default, skip_serializing_if = "Option::is_none")]
        on: Option<bool>,
    },
    /// Automatisches Anheben an/aus; ohne `on` wird umgeschaltet.
    AutoRaise {
        #[serde(default, skip_serializing_if = "Option::is_none")]
        on: Option<bool>,
    },
    AutoGain,
    /// Kopiert alle Bänder von `from` auf den anderen Kanal.
    CopyChannel {
        from: Channel,
    },
    Reset,
    /// Speichert Bänder (beider Kanäle) und Preamp unter `name`; ein vorhandenes Preset wird überschrieben.
    SavePreset {
        name: String,
    },
    LoadPreset {
        name: String,
    },
    DeletePreset {
        name: String,
    },
    /// Alle Presets samt Inhalt anfordern; über WebSocket kommt `preset_backup`.
    ExportPresets,
    /// Gesicherte Presets zurückspielen; gleichnamige werden ersetzt, andere bleiben.
    ImportPresets {
        presets: Presets,
    },
    /// Daemon auf die neueste Version bringen; der Verlauf kommt als `daemon`-Event.
    Update,
    /// `tinyeq pin` hat die PIN geändert: nicht mehr gekoppelte Geräte trennen.
    PinChanged,
    /// Misst einen Kanal ein: Sweep mit `level` dBFS, aufgenommen vom Eingang `input`.
    /// Der Verlauf kommt als `measurement`-Event.
    Measure { input: String, channel: Channel, level: f32 },
    /// Rauschen zum Einpegeln; `measurement` meldet dabei den Mikrofonpegel. Wiederholen ändert Kanal
    /// und Pegel und hält es am Leben.
    TestTone { input: String, channel: Channel, level: f32 },
    /// Beendet Messung oder Rauschen.
    StopMeasure,
}

impl Request {
    /// Laufende Regler-Bewegungen bekommt der Absender nicht zurückgespiegelt,
    /// sonst springt der Regler in der App auf ältere Werte zurück.
    pub fn echo_to_origin(&self) -> bool {
        !matches!(self, Request::SetBand { .. } | Request::SetPreamp { .. })
    }
}

/// Vom Server an WebSocket-Clients.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "event", rename_all = "snake_case")]
pub enum Event {
    /// `preset`: Name des Presets, das genau dem Zustand entspricht.
    State { state: EqState, suggested_preamp: f32, preset: Option<String> },
    /// Namen aller Presets, beim Verbinden und nach jeder Änderung der Liste.
    Presets { presets: Vec<String> },
    /// Antwort auf `export_presets`, im Format von `presets.json`.
    PresetBackup { presets: Presets },
    Meters { peak_db: [f32; CHANNELS], clips: u64 },
    Error { error: String },
    /// Angeschlossene Interfaces mit Eingang, beim Verbinden und bei jeder Änderung.
    Inputs { inputs: Vec<Input> },
    Measurement {
        #[serde(flatten)]
        status: MeasureStatus,
    },
    /// Statt aller anderen Events, bis das Gerät gekoppelt ist. `public`: SRP-Wert B des Daemons;
    /// `error`: warum der letzte Versuch scheiterte.
    PinRequired {
        salt: String,
        public: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        error: Option<String>,
    },
    /// `key`: Geräteschlüssel für den Header `Authorization: Bearer …`.
    Paired { key: String, proof: String },
    /// Version des Daemons und Stand eines Updates, beim Verbinden und bei jeder Änderung.
    Daemon {
        version: String,
        /// Ist eine PIN gesetzt?
        pin: bool,
        #[serde(flatten)]
        update: UpdateStatus,
    },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum UpdatePhase {
    Idle,
    Running,
    Restarting,
    Failed,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct UpdateStatus {
    #[serde(rename = "update")]
    pub phase: UpdatePhase,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

/// Ein Aufnahmegerät; `name` ist der `node.name` in PipeWire.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Input {
    pub name: String,
    pub label: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum MeasurePhase {
    Idle,
    Running,
    Done,
    Failed,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MeasureStatus {
    pub phase: MeasurePhase,
    pub channel: Channel,
    /// Frequenzgang in dB an 240 Stützstellen, logarithmisch von 20 Hz bis 20 kHz.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub db: Vec<f32>,
    /// Beim Einpegeln: Spitze am Mikrofon in dBFS, und wie laut es ohne Rauschen war.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub mic: Option<f32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub noise: Option<f32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

impl MeasureStatus {
    pub fn new(phase: MeasurePhase, channel: Channel) -> MeasureStatus {
        MeasureStatus { phase, channel, db: Vec::new(), mic: None, noise: None, error: None }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Response {
    pub ok: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub state: Option<EqState>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub suggested_preamp: Option<f32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub meters: Option<Meters>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub preset: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub presets: Option<Vec<String>>,
}

/// Spitzenpegel seit der letzten Abfrage (nach dem EQ) und Zahl der Samples über 0 dBFS.
#[derive(Debug, Clone, Copy, Serialize, Deserialize)]
pub struct Meters {
    pub peak_db: [f32; CHANNELS],
    pub clips: u64,
}

impl Response {
    pub fn error(message: impl Into<String>) -> Response {
        Response {
            ok: false,
            error: Some(message.into()),
            state: None,
            suggested_preamp: None,
            meters: None,
            preset: None,
            presets: None,
        }
    }

    pub fn with_state(state: EqState, presets: &Presets, meters: Meters) -> Response {
        Response {
            ok: true,
            error: None,
            state: Some(state),
            suggested_preamp: Some(dsp::suggested_preamp(&state, dsp::SAMPLE_RATE)),
            meters: Some(meters),
            preset: state::matching_preset(&state, presets),
            presets: Some(presets.keys().cloned().collect()),
        }
    }
}

/// Was eine Anfrage geändert hat.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct Changes {
    pub state: bool,
    pub presets: bool,
}

/// Wendet eine Anfrage auf Zustand und Presets an.
pub fn apply(state: &mut EqState, presets: &mut Presets, request: &Request) -> Result<Changes, String> {
    let before = *state;
    let mut presets_changed = false;
    match request {
        // Update und PIN laufen außerhalb des Zustands, siehe `control::execute`.
        Request::GetState | Request::ExportPresets | Request::Update | Request::PinChanged => {}
        // Läuft in `measure`, der Zustand bleibt unberührt.
        Request::Measure { .. } | Request::TestTone { .. } | Request::StopMeasure => {}
        &Request::SetBand { id, channel, kind, freq, gain, q, enabled } => {
            finite("freq", freq)?;
            finite("gain", gain)?;
            finite("q", q)?;
            if id >= NUM_BANDS {
                return Err(format!("Band {id} gibt es nicht (0–{})", NUM_BANDS - 1));
            }
            let targets: &[Channel] = match &channel {
                Some(ch) => std::slice::from_ref(ch),
                None => &Channel::ALL,
            };
            for ch in targets {
                let band = &mut state.channels[ch.index()][id];
                if let Some(kind) = kind {
                    band.kind = kind;
                }
                if let Some(freq) = freq {
                    band.freq = freq;
                }
                if let Some(gain) = gain {
                    band.gain = gain;
                }
                if let Some(q) = q {
                    band.q = q;
                }
                if let Some(enabled) = enabled {
                    band.enabled = enabled;
                }
                *band = band.clamped();
            }
        }
        &Request::SetPreamp { gain } => {
            finite("gain", Some(gain))?;
            state.preamp = gain.clamp(-MAX_GAIN_DB, MAX_GAIN_DB);
        }
        &Request::Bypass { on } => state.bypass = on.unwrap_or(!state.bypass),
        &Request::AntiClip { on } => state.anti_clip = on.unwrap_or(!state.anti_clip),
        &Request::AutoRaise { on } => state.auto_raise = on.unwrap_or(!state.auto_raise),
        Request::AutoGain => state.preamp = dsp::suggested_preamp(state, dsp::SAMPLE_RATE),
        &Request::CopyChannel { from } => {
            state.channels[from.other().index()] = state.channels[from.index()];
        }
        // Wer das Anheben abgeschaltet hat, soll es durch Zurücksetzen nicht wiederbekommen.
        Request::Reset => *state = EqState { auto_raise: state.auto_raise, ..EqState::default() },
        Request::SavePreset { name } => {
            let name = state::preset_name(name)?;
            let preset = state.preset();
            presets_changed = presets.insert(name, preset) != Some(preset);
        }
        Request::LoadPreset { name } => {
            let preset = presets.get(name.trim()).ok_or_else(|| unknown_preset(name))?;
            state.apply_preset(preset);
        }
        Request::DeletePreset { name } => {
            presets.remove(name.trim()).ok_or_else(|| unknown_preset(name))?;
            presets_changed = true;
        }
        Request::ImportPresets { presets: imported } => {
            // Erst alles prüfen, damit ein Fehler nicht die Hälfte einspielt.
            let imported = imported
                .iter()
                .map(|(name, preset)| Ok((state::preset_name(name)?, preset.clamped())))
                .collect::<Result<Vec<_>, String>>()?;
            for (name, preset) in imported {
                presets_changed |= presets.insert(name, preset) != Some(preset);
            }
        }
    }
    Ok(Changes { state: *state != before, presets: presets_changed })
}

fn unknown_preset(name: &str) -> String {
    format!("Preset „{}“ gibt es nicht", name.trim())
}

fn finite(name: &str, value: Option<f32>) -> Result<(), String> {
    match value {
        Some(v) if !v.is_finite() => Err(format!("{name} muss eine endliche Zahl sein")),
        _ => Ok(()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn set_band(id: usize) -> Request {
        set_band_with(id, None, None)
    }

    fn set_band_with(id: usize, kind: Option<BandType>, gain: Option<f32>) -> Request {
        Request::SetBand { id, channel: None, kind, freq: None, gain, q: None, enabled: None }
    }

    #[test]
    fn parses_partial_set_band() {
        let request: Request = serde_json::from_str(r#"{"cmd":"set_band","id":2,"gain":-3}"#).unwrap();
        let Request::SetBand { id, gain, kind, channel, .. } = request else { panic!("{request:?}") };
        assert_eq!((id, gain, kind, channel), (2, Some(-3.0), None, None));

        let request: Request =
            serde_json::from_str(r#"{"cmd":"set_band","id":2,"channel":"right","gain":-3}"#).unwrap();
        let Request::SetBand { channel, .. } = request else { panic!("{request:?}") };
        assert_eq!(channel, Some(Channel::Right));
    }

    #[test]
    fn request_roundtrip_uses_type_field() {
        let request = set_band_with(1, Some(BandType::LowShelf), None);
        let json = serde_json::to_string(&request).unwrap();
        assert_eq!(json, r#"{"cmd":"set_band","id":1,"type":"low_shelf"}"#);
        assert_eq!(serde_json::from_str::<Request>(&json).unwrap(), request);
    }

    fn apply(state: &mut EqState, request: &Request) -> Result<Changes, String> {
        super::apply(state, &mut Presets::new(), request)
    }

    #[test]
    fn apply_clamps_and_reports_change() {
        let mut state = EqState::default();
        let request = set_band_with(0, Some(BandType::LowShelf), Some(99.0));
        assert!(apply(&mut state, &request).unwrap().state);
        for bands in &state.channels {
            assert_eq!(bands[0].gain, MAX_GAIN_DB);
            assert_eq!(bands[0].kind, BandType::LowShelf);
        }
        assert_eq!(apply(&mut state, &Request::GetState).unwrap(), Changes::default());
    }

    #[test]
    fn set_band_with_channel_changes_only_that_channel() {
        let mut state = EqState::default();
        let request = Request::SetBand {
            id: 2,
            channel: Some(Channel::Right),
            kind: None,
            freq: Some(145.0),
            gain: Some(-4.3),
            q: Some(6.0),
            enabled: None,
        };
        assert!(apply(&mut state, &request).unwrap().state);
        assert_eq!(state.channels[0][2], EqState::default().channels[0][2]);
        assert_eq!((state.channels[1][2].freq, state.channels[1][2].gain), (145.0, -4.3));

        // Ohne Kanal: beide.
        apply(&mut state, &set_band_with(4, None, Some(2.0))).unwrap();
        assert_eq!(state.channels[0][4].gain, 2.0);
        assert_eq!(state.channels[1][4].gain, 2.0);
    }

    #[test]
    fn copy_channel_links_both_sides() {
        let mut state = EqState::default();
        state.channels[0][1].gain = -5.0;
        assert!(!state.linked());
        assert!(apply(&mut state, &Request::CopyChannel { from: Channel::Left }).unwrap().state);
        assert!(state.linked());
        assert_eq!(state.channels[1][1].gain, -5.0);
    }

    #[test]
    fn bypass_toggles_without_argument() {
        let mut state = EqState::default();
        apply(&mut state, &Request::Bypass { on: None }).unwrap();
        assert!(state.bypass);
        apply(&mut state, &Request::Bypass { on: None }).unwrap();
        assert!(!state.bypass);
    }

    #[test]
    fn presets_save_load_delete() {
        let mut state = EqState::default();
        let mut presets = Presets::new();
        let name = |name: &str| name.to_string();

        state.channels[0][1].gain = 5.0;
        state.channels[1][1].gain = -2.0;
        state.bypass = true;
        let saved = super::apply(&mut state, &mut presets, &Request::SavePreset { name: name(" Bass ") });
        assert_eq!(saved.unwrap(), Changes { state: false, presets: true });
        assert_eq!(presets.keys().collect::<Vec<_>>(), ["Bass"]);
        // Dasselbe nochmal speichern ändert nichts.
        let again = super::apply(&mut state, &mut presets, &Request::SavePreset { name: name("Bass") });
        assert_eq!(again.unwrap(), Changes::default());

        super::apply(&mut state, &mut presets, &Request::Reset).unwrap();
        let loaded = super::apply(&mut state, &mut presets, &Request::LoadPreset { name: name("Bass") });
        assert_eq!(loaded.unwrap(), Changes { state: true, presets: false });
        assert_eq!(state.channels[0][1].gain, 5.0);
        assert_eq!(state.channels[1][1].gain, -2.0, "Preset speichert beide Kanäle getrennt");
        assert!(!state.bypass, "Bypass gehört nicht zum Preset");

        let deleted = super::apply(&mut state, &mut presets, &Request::DeletePreset { name: name("Bass") });
        assert_eq!(deleted.unwrap(), Changes { state: false, presets: true });
        assert!(super::apply(&mut state, &mut presets, &Request::LoadPreset { name: name("Bass") }).is_err());
        assert!(super::apply(&mut state, &mut presets, &Request::SavePreset { name: name(" ") }).is_err());
    }

    #[test]
    fn preset_requests_parse() {
        let request: Request = serde_json::from_str(r#"{"cmd":"load_preset","name":"Abend"}"#).unwrap();
        assert_eq!(request, Request::LoadPreset { name: "Abend".into() });
    }

    #[test]
    fn events_are_tagged() {
        let json = serde_json::to_string(&Event::Meters { peak_db: [-6.0, -7.5], clips: 2 }).unwrap();
        assert_eq!(json, r#"{"event":"meters","peak_db":[-6.0,-7.5],"clips":2}"#);
    }

    #[test]
    fn daemon_event_is_flat() {
        let update = UpdateStatus { phase: UpdatePhase::Failed, error: Some("x".into()) };
        let json = serde_json::to_string(&Event::Daemon { version: "0.3.0".into(), pin: true, update }).unwrap();
        assert_eq!(json, r#"{"event":"daemon","version":"0.3.0","pin":true,"update":"failed","error":"x"}"#);
    }

    #[test]
    fn rejects_bad_input() {
        let mut state = EqState::default();
        assert!(apply(&mut state, &set_band(NUM_BANDS)).is_err());
        assert!(apply(&mut state, &set_band_with(0, None, Some(f32::NAN))).is_err());
        assert_eq!(state, EqState::default());
    }

    #[test]
    fn import_replaces_same_names_and_keeps_others() {
        let mut state = EqState::default();
        let old = state.preset();
        let mut presets = Presets::from([("Abend".into(), old), ("Bleibt".into(), old)]);
        let json = r#"{"cmd":"import_presets","presets":{"Abend":{"bands":[{"type":"peak","freq":50,"gain":99,"q":1,"enabled":true}],"preamp":-3}}}"#;
        let request: Request = serde_json::from_str(json).unwrap();
        assert!(super::apply(&mut state, &mut presets, &request).unwrap().presets);
        assert_eq!(presets["Abend"].preamp, -3.0);
        assert_eq!(presets["Abend"].channels[1][0].gain, MAX_GAIN_DB);
        assert_eq!(presets["Bleibt"], old);

        let bad = Request::ImportPresets { presets: Presets::from([("A".into(), old), (" ".into(), old)]) };
        assert!(super::apply(&mut state, &mut presets, &bad).is_err());
        assert!(!presets.contains_key("A"));
    }
}
