//! Selbst-Update des Daemons.
//!
//! Der Auslöser (App oder CLI) sagt nur „aktualisieren“. Woher das Update kommt und mit
//! welchem Schlüssel es signiert sein muss, ist fest eingebaut, denn der WebSocket ist
//! ohne Passwort im ganzen LAN erreichbar.

use std::os::unix::fs::OpenOptionsExt;
use std::os::unix::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::Ordering;
use std::sync::{Arc, OnceLock};
use std::time::{Duration, Instant};
use std::{collections::BTreeMap, env, fs, io::Write, thread};

use anyhow::{anyhow, bail, Context, Result};
use ring::{digest, signature};
use serde::Deserialize;

use crate::protocol::{UpdatePhase, UpdateStatus};
use crate::shared::Shared;
use crate::state;

pub const VERSION: &str = env!("CARGO_PKG_VERSION");
const URL: &str = include_str!("../release/url");
const PUBLIC_KEY: &[u8] = include_bytes!("../release/update.pub");
const MAX_BINARY: u64 = 64 * 1024 * 1024;
/// Ausblenden, Ringpuffer leeren und das verzögerte Speichern (500 ms) abwarten.
const QUIET_TIME: Duration = Duration::from_millis(800);
/// Scheitert die neue Version in dieser Zeit, kommt die alte zurück.
const TRIAL: Duration = Duration::from_secs(15);
const ROLLBACK_ENV: &str = "TINYEQ_ROLLBACK";

/// Pfad des Programms, vor dem ersten Austausch gemerkt.
static EXE: OnceLock<PathBuf> = OnceLock::new();

#[derive(Deserialize)]
struct Manifest {
    version: String,
    /// Programme nach Architektur (`x86_64`).
    daemon: BTreeMap<String, Binary>,
}

#[derive(Deserialize)]
struct Binary {
    file: String,
    sha256: String,
}

/// Führt den Daemon aus. Scheitert er direkt nach einem Update, startet die vorige Version.
pub fn supervise(daemon: impl FnOnce() -> Result<()>) -> Result<()> {
    let exe = env::current_exe().context("Eigener Programmpfad unbekannt")?;
    let _ = EXE.set(exe.clone());
    let started = Instant::now();
    let result = daemon();
    // shortcut: fängt nur Fehler ab, keine Abstürze (Signal); dann .bak von Hand zurückkopieren.
    if let (Err(e), Some(backup)) = (&result, env::var_os(ROLLBACK_ENV)) {
        if started.elapsed() < TRIAL {
            eprintln!("Neue Version startet nicht ({e:#}), zurück zur vorigen");
            fs::rename(backup, &exe).context("Vorige Version lässt sich nicht zurückholen")?;
            state::restore_files(&data_files());
            return Err(restart(&exe, None));
        }
    }
    result
}

/// Startet das Update im Hintergrund, falls nicht schon eins läuft.
pub fn start(shared: Arc<Shared>) {
    let started = shared.update.send_if_modified(|status| {
        let idle = matches!(status.phase, UpdatePhase::Idle | UpdatePhase::Failed);
        if idle {
            *status = UpdateStatus { phase: UpdatePhase::Running, error: None };
        }
        idle
    });
    if !started {
        return;
    }
    thread::spawn(move || {
        // Kehrt nur bei einem Fehler zurück, sonst läuft hier schon die neue Version.
        let Err(e) = install(&shared);
        eprintln!("Update fehlgeschlagen: {e:#}");
        shared.muted.store(false, Ordering::Relaxed);
        shared.update.send_replace(UpdateStatus { phase: UpdatePhase::Failed, error: Some(format!("{e:#}")) });
    });
}

fn data_files() -> [PathBuf; 2] {
    [state::state_path(), state::presets_path()]
}

fn install(shared: &Shared) -> Result<std::convert::Infallible> {
    let base = env::var("TINYEQ_UPDATE_URL").unwrap_or_else(|_| URL.trim().to_string());
    let manifest = fetch(&format!("{base}/manifest.json"), 64 * 1024)?;
    let signature = fetch(&format!("{base}/manifest.json.sig"), 1024)?;
    let manifest = verify_manifest(PUBLIC_KEY, &manifest, &signature)?;
    if !newer(&manifest.version, VERSION) {
        bail!("Version {VERSION} ist schon aktuell");
    }
    let arch = env::consts::ARCH;
    let binary = manifest.daemon.get(arch).ok_or_else(|| anyhow!("Kein Update für {arch}"))?;
    let bytes = fetch(&format!("{base}/{}", binary.file), MAX_BINARY)?;
    if hex(digest::digest(&digest::SHA256, &bytes).as_ref()) != binary.sha256 {
        bail!("Prüfsumme des Updates stimmt nicht");
    }

    let exe = EXE.get().ok_or_else(|| anyhow!("Eigener Programmpfad unbekannt"))?;
    let (new, backup) = (sibling(exe, "new"), sibling(exe, "bak"));
    write_program(&new, &bytes)
        .with_context(|| format!("{} ist nicht beschreibbar", exe.display()))?;
    // Startet das Programm hier überhaupt (glibc, libpipewire)?
    let probe = Command::new(&new).arg("--version").output().context("Neue Version läuft hier nicht")?;
    if String::from_utf8_lossy(&probe.stdout).trim() != format!("tinyeq {}", manifest.version) {
        let _ = fs::remove_file(&new);
        bail!("Neue Version läuft hier nicht: {}", String::from_utf8_lossy(&probe.stderr).trim());
    }
    fs::copy(exe, &backup).context("Sicherung der alten Version fehlgeschlagen")?;

    eprintln!("Update {VERSION} → {}", manifest.version);
    shared.update.send_replace(UpdateStatus { phase: UpdatePhase::Restarting, error: None });
    shared.muted.store(true, Ordering::Relaxed);
    thread::sleep(QUIET_TIME);
    state::backup_files(&data_files()).context("Sicherung der Presets fehlgeschlagen")?;
    fs::rename(&new, exe).context("Austausch fehlgeschlagen")?;
    let error = restart(exe, Some(&backup));
    fs::rename(&backup, exe).context("Vorige Version lässt sich nicht zurückholen")?;
    Err(error)
}

/// Ersetzt diesen Prozess, unabhängig davon, wer ihn gestartet hat (systemd, Terminal, …).
fn restart(exe: &Path, backup: Option<&Path>) -> anyhow::Error {
    let mut command = Command::new(exe);
    command.args(env::args_os().skip(1));
    match backup {
        Some(path) => command.env(ROLLBACK_ENV, path),
        None => command.env_remove(ROLLBACK_ENV),
    };
    anyhow!(command.exec()).context("Neustart fehlgeschlagen")
}

fn fetch(url: &str, limit: u64) -> Result<Vec<u8>> {
    let agent: ureq::Agent =
        ureq::Agent::config_builder().timeout_global(Some(Duration::from_secs(120))).build().into();
    agent
        .get(url)
        .call()
        .and_then(|mut response| response.body_mut().with_config().limit(limit).read_to_vec())
        .with_context(|| format!("{url} nicht abrufbar"))
}

fn verify_manifest(key: &[u8], manifest: &[u8], signature: &[u8]) -> Result<Manifest> {
    signature::UnparsedPublicKey::new(&signature::ED25519, key)
        .verify(manifest, signature)
        .map_err(|_| anyhow!("Signatur des Updates ist ungültig"))?;
    serde_json::from_slice(manifest).context("Update-Beschreibung ist nicht lesbar")
}

fn write_program(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    // Reste eines abgebrochenen Updates; `mode` gilt nur für neue Dateien.
    let _ = fs::remove_file(path);
    let mut file = fs::OpenOptions::new().write(true).create_new(true).mode(0o755).open(path)?;
    file.write_all(bytes)?;
    file.sync_all()
}

fn sibling(exe: &Path, extension: &str) -> PathBuf {
    let mut name = exe.as_os_str().to_owned();
    name.push(".");
    name.push(extension);
    name.into()
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

/// Vergleicht `major.minor.patch`; Unlesbares gilt nie als neuer.
fn newer(candidate: &str, current: &str) -> bool {
    let parse = |v: &str| v.split('.').map(|n| n.parse::<u32>().ok()).collect::<Option<Vec<_>>>();
    matches!((parse(candidate), parse(current)), (Some(a), Some(b)) if a > b)
}

#[cfg(test)]
mod tests {
    use super::*;
    use ring::signature::{Ed25519KeyPair, KeyPair};

    #[test]
    fn compares_versions_numerically() {
        assert!(newer("0.10.0", "0.9.9"));
        assert!(!newer("0.3.0", "0.3.0"));
        assert!(!newer("0.2.9", "0.3.0"));
        assert!(!newer("kaputt", "0.3.0"));
    }

    #[test]
    fn accepts_only_manifests_signed_with_our_key() {
        let key = Ed25519KeyPair::from_seed_unchecked(&[7; 32]).unwrap();
        let public = key.public_key().as_ref();
        let json = br#"{"version":"1.2.3","daemon":{"x86_64":{"file":"a","sha256":"b"}}}"#;
        let signature = key.sign(json);
        assert_eq!(verify_manifest(public, json, signature.as_ref()).unwrap().version, "1.2.3");
        assert!(verify_manifest(public, b"{}", signature.as_ref()).is_err());
        assert!(verify_manifest(PUBLIC_KEY, json, signature.as_ref()).is_err());
    }
}
