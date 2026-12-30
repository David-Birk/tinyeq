//! TinyEQ: Live-Parametric-EQ als PipeWire-Node, steuerbar per CLI.
#![cfg_attr(not(target_os = "linux"), allow(dead_code))]

mod dsp;
mod protocol;
mod state;

#[cfg(target_os = "linux")]
mod audio;
#[cfg(target_os = "linux")]
mod auth;
#[cfg(target_os = "linux")]
mod control;
#[cfg(target_os = "linux")]
mod measure;
#[cfg(target_os = "linux")]
mod net;
#[cfg(target_os = "linux")]
mod shared;
#[cfg(target_os = "linux")]
mod update;

use clap::{Parser, Subcommand, ValueEnum};

use protocol::{Request, Response};
use state::{BandType, Channel};

#[derive(Parser)]
#[command(name = "tinyeq", version, about = "Live-Parametric-EQ für PipeWire")]
struct Cli {
    #[command(subcommand)]
    command: Command,
}

#[derive(Subcommand)]
enum Command {
    /// Startet den Daemon (PipeWire-Sink „TinyEQ“)
    Daemon {
        /// Ausgabegerät als node.name, z. B. alsa_output.usb-…; ohne Angabe der Default-Sink
        #[arg(long)]
        target: Option<String>,
        /// TCP-Port für die App (WebSocket unter /ws)
        #[arg(long, default_value_t = 7070)]
        port: u16,
    },
    /// Zeigt Bänder, Preamp, Bypass und Pegel
    Status,
    /// Ändert ein Band (0–9); nicht angegebene Werte bleiben
    Band {
        id: usize,
        /// Nur diesen Kanal ändern (left/l, right/r); ohne Angabe beide
        #[arg(long, short, value_enum)]
        channel: Option<Channel>,
        #[arg(long = "type", value_enum)]
        kind: Option<BandType>,
        /// Frequenz in Hz
        #[arg(long)]
        freq: Option<f32>,
        /// Gain in dB
        #[arg(long, allow_negative_numbers = true)]
        gain: Option<f32>,
        #[arg(long)]
        q: Option<f32>,
        #[arg(long, conflicts_with = "off")]
        on: bool,
        #[arg(long)]
        off: bool,
    },
    /// Setzt den Preamp in dB
    Preamp {
        #[arg(allow_negative_numbers = true)]
        gain: f32,
    },
    /// Bypass an/aus; ohne Angabe umschalten
    Bypass {
        #[arg(value_enum)]
        mode: Option<Switch>,
    },
    /// Anti-Clip an/aus (senkt den Preamp bei Clipping); ohne Angabe umschalten
    AntiClip {
        #[arg(value_enum)]
        mode: Option<Switch>,
    },
    /// Preamp bei viel Luft langsam bis 0 dB anheben, an/aus; ohne Angabe umschalten
    AutoRaise {
        #[arg(value_enum)]
        mode: Option<Switch>,
    },
    /// Setzt den Preamp auf den Auto-Gain-Vorschlag
    AutoGain,
    /// Kopiert alle Bänder eines Kanals auf den anderen
    Copy {
        /// Quelle (left/l oder right/r)
        #[arg(value_enum)]
        from: Channel,
    },
    /// Setzt alles auf die Standardwerte zurück
    Reset,
    /// Presets anzeigen, speichern, laden, löschen
    #[command(subcommand)]
    Preset(PresetCommand),
    /// Aktualisiert den laufenden Daemon auf die neueste Version (Ton setzt kurz aus)
    Update,
    /// Setzt die PIN für die App (liest 6 bis 12 Ziffern von der Eingabe); alle Geräte koppeln sich neu
    Pin,
    /// Schickt eine JSON-Anfrage direkt, z. B. '{"cmd":"get_state"}'
    Raw { json: String },
}

#[derive(Subcommand)]
enum PresetCommand {
    /// Zeigt alle Presets; * markiert das, das gerade eingestellt ist
    List,
    /// Speichert Bänder und Preamp unter dem Namen (überschreibt)
    Save { name: String },
    /// Lädt ein Preset
    Load { name: String },
    /// Löscht ein Preset
    Delete { name: String },
}

#[derive(Clone, Copy, ValueEnum)]
enum Switch {
    On,
    Off,
}

fn main() -> anyhow::Result<()> {
    run(Cli::parse().command)
}

#[cfg(not(target_os = "linux"))]
fn run(_: Command) -> anyhow::Result<()> {
    anyhow::bail!("TinyEQ läuft nur unter Linux mit PipeWire")
}

#[cfg(target_os = "linux")]
fn run(command: Command) -> anyhow::Result<()> {
    if matches!(command, Command::Pin) {
        return set_pin();
    }
    let list_presets = matches!(command, Command::Preset(PresetCommand::List));
    let request = match command {
        Command::Daemon { target, port } => return update::supervise(|| daemon(target, port)),
        Command::Pin => unreachable!("oben behandelt"),
        Command::Status => Request::GetState,
        Command::Band { id, channel, kind, freq, gain, q, on, off } => Request::SetBand {
            id,
            channel,
            kind,
            freq,
            gain,
            q,
            enabled: if on { Some(true) } else if off { Some(false) } else { None },
        },
        Command::Preamp { gain } => Request::SetPreamp { gain },
        Command::Bypass { mode } => Request::Bypass { on: mode.map(|m| matches!(m, Switch::On)) },
        Command::AntiClip { mode } => Request::AntiClip { on: mode.map(|m| matches!(m, Switch::On)) },
        Command::AutoRaise { mode } => Request::AutoRaise { on: mode.map(|m| matches!(m, Switch::On)) },
        Command::AutoGain => Request::AutoGain,
        Command::Copy { from } => Request::CopyChannel { from },
        Command::Reset => Request::Reset,
        Command::Update => Request::Update,
        Command::Preset(preset) => match preset {
            PresetCommand::List => Request::GetState,
            PresetCommand::Save { name } => Request::SavePreset { name },
            PresetCommand::Load { name } => Request::LoadPreset { name },
            PresetCommand::Delete { name } => Request::DeletePreset { name },
        },
        Command::Raw { json } => serde_json::from_str(&json)?,
    };
    let response = control::send(&request)?;
    if !response.ok {
        anyhow::bail!("{}", response.error.unwrap_or_default());
    }
    if request == Request::Update {
        println!("Update gestartet. Verlauf: journalctl --user -u tinyeq -f");
    } else if list_presets {
        print_presets(&response);
    } else {
        print_status(&response);
    }
    Ok(())
}

#[cfg(target_os = "linux")]
fn set_pin() -> anyhow::Result<()> {
    use std::io::Write;

    print!("Neue PIN (6 bis 12 Ziffern): ");
    std::io::stdout().flush()?;
    let mut pin = String::new();
    std::io::stdin().read_line(&mut pin)?;
    auth::set_pin(&state::auth_path(), pin.trim())?;
    // Läuft kein Daemon, liest er die PIN beim nächsten Start.
    let _ = control::send(&Request::PinChanged);
    println!("PIN gesetzt. Jedes Gerät fragt beim nächsten Verbinden einmal danach.");
    Ok(())
}

#[cfg(target_os = "linux")]
fn daemon(target: Option<String>, port: u16) -> anyhow::Result<()> {
    use std::sync::Arc;

    let path = state::state_path();
    let presets_path = state::presets_path();
    let shared = Arc::new(shared::Shared::new(
        state::EqState::load(&path),
        state::load_presets(&presets_path),
    ));
    control::spawn_server(shared.clone())?;
    net::spawn(shared.clone(), port, path, presets_path, state::auth_path())?;
    eprintln!(
        "TinyEQ läuft: CLI über {}, App über Port {port}",
        control::socket_path().display()
    );
    audio::run(shared, target.as_deref())
}

fn print_status(response: &Response) {
    let Some(state) = &response.state else { return };
    println!(
        "Preamp {:+.1} dB   Bypass {}   Anti-Clip {}   Auto-Lauter {}",
        state.preamp,
        if state.bypass { "an" } else { "aus" },
        if state.anti_clip { "an" } else { "aus" },
        if state.auto_raise { "an" } else { "aus" }
    );
    if response.presets.is_some() {
        println!("Preset {}", response.preset.as_deref().unwrap_or("–"));
    }
    if let Some(suggested) = response.suggested_preamp {
        println!("Auto-Gain-Vorschlag {suggested:+.1} dB");
    }
    if let Some(m) = &response.meters {
        println!("Pegel L {:.1} / R {:.1} dBFS   Clips {}", m.peak_db[0], m.peak_db[1], m.clips);
    }
    if state.linked() {
        print_bands("Links + Rechts", state.bands(Channel::Left));
    } else {
        for ch in Channel::ALL {
            print_bands(ch.label(), state.bands(ch));
        }
    }
}

fn print_bands(title: &str, bands: &state::Bands) {
    println!();
    println!("{title}");
    println!(" #  Typ          Frequenz      Gain      Q  an");
    for (i, b) in bands.iter().enumerate() {
        println!(
            "{i:>2}  {:<11} {:>8.0} Hz  {:>+6.1} dB  {:>5.2}  {}",
            b.kind.label(),
            b.freq,
            b.gain,
            b.q,
            if b.enabled { "✓" } else { "–" }
        );
    }
}

fn print_presets(response: &Response) {
    let presets = response.presets.as_deref().unwrap_or_default();
    if presets.is_empty() {
        println!("Keine Presets. Speichern mit: tinyeq preset save <Name>");
    }
    for name in presets {
        let mark = if response.preset.as_deref() == Some(name.as_str()) { '*' } else { ' ' };
        println!("{mark} {name}");
    }
}
