//! Steuerprotokoll: eine JSON-Zeile pro Anfrage, eine JSON-Zeile als Antwort.
//! Derselbe Satz Nachrichten geht in M2 über WebSocket.
//!
//! ```text
//! {"cmd":"set_band","id":3,"type":"peak","freq":250,"gain":-3.5,"q":1.4}
//! {"ok":true,"state":{...},"suggested_preamp":0.0,"meters":{...}}
//! ```

use serde::{Deserialize, Serialize};

use crate::dsp::{self, CHANNELS};
use crate::state::{BandType, EqState, MAX_GAIN_DB, NUM_BANDS};

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "cmd", rename_all = "snake_case")]
pub enum Request {
    GetState,
    /// Nicht angegebene Felder bleiben, wie sie sind.
    SetBand {
        id: usize,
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
    AutoGain,
    Reset,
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
    State { state: EqState, suggested_preamp: f32 },
    Meters { peak_db: [f32; CHANNELS], clips: u64 },
    Error { error: String },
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
        }
    }

    pub fn with_state(state: EqState, suggested_preamp: f32, meters: Meters) -> Response {
        Response {
            ok: true,
            error: None,
            state: Some(state),
            suggested_preamp: Some(suggested_preamp),
            meters: Some(meters),
        }
    }
}

/// Wendet eine Anfrage an. `Ok(true)` heißt: der Zustand hat sich geändert.
pub fn apply(state: &mut EqState, request: &Request) -> Result<bool, String> {
    let before = *state;
    match *request {
        Request::GetState => {}
        Request::SetBand { id, kind, freq, gain, q, enabled } => {
            finite("freq", freq)?;
            finite("gain", gain)?;
            finite("q", q)?;
            let band = state
                .bands
                .get_mut(id)
                .ok_or_else(|| format!("Band {id} gibt es nicht (0–{})", NUM_BANDS - 1))?;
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
        Request::SetPreamp { gain } => {
            finite("gain", Some(gain))?;
            state.preamp = gain.clamp(-MAX_GAIN_DB, MAX_GAIN_DB);
        }
        Request::Bypass { on } => state.bypass = on.unwrap_or(!state.bypass),
        Request::AutoGain => state.preamp = dsp::suggested_preamp(state, dsp::SAMPLE_RATE),
        Request::Reset => *state = EqState::default(),
    }
    Ok(*state != before)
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
        Request::SetBand { id, kind, freq: None, gain, q: None, enabled: None }
    }

    #[test]
    fn parses_partial_set_band() {
        let request: Request = serde_json::from_str(r#"{"cmd":"set_band","id":2,"gain":-3}"#).unwrap();
        let Request::SetBand { id, gain, kind, .. } = request else { panic!("{request:?}") };
        assert_eq!((id, gain, kind), (2, Some(-3.0), None));
    }

    #[test]
    fn request_roundtrip_uses_type_field() {
        let request = set_band_with(1, Some(BandType::LowShelf), None);
        let json = serde_json::to_string(&request).unwrap();
        assert_eq!(json, r#"{"cmd":"set_band","id":1,"type":"low_shelf"}"#);
        assert_eq!(serde_json::from_str::<Request>(&json).unwrap(), request);
    }

    #[test]
    fn apply_clamps_and_reports_change() {
        let mut state = EqState::default();
        let request = set_band_with(0, Some(BandType::LowShelf), Some(99.0));
        assert!(apply(&mut state, &request).unwrap());
        assert_eq!(state.bands[0].gain, MAX_GAIN_DB);
        assert_eq!(state.bands[0].kind, BandType::LowShelf);
        assert!(!apply(&mut state, &Request::GetState).unwrap());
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
    fn events_are_tagged() {
        let json = serde_json::to_string(&Event::Meters { peak_db: [-6.0, -7.5], clips: 2 }).unwrap();
        assert_eq!(json, r#"{"event":"meters","peak_db":[-6.0,-7.5],"clips":2}"#);
    }

    #[test]
    fn rejects_bad_input() {
        let mut state = EqState::default();
        assert!(apply(&mut state, &set_band(NUM_BANDS)).is_err());
        assert!(apply(&mut state, &set_band_with(0, None, Some(f32::NAN))).is_err());
        assert_eq!(state, EqState::default());
    }
}
