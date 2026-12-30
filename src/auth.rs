//! PIN, gekoppelte Geräte und TLS-Schlüssel.
//!
//! Beim Koppeln beweisen sich App und Daemon per SRP-6a (RFC 5054, 2048 Bit, SHA-256) gegenseitig,
//! dass sie die PIN kennen, ohne sie zu übertragen. Der Beweis schließt den Fingerabdruck des
//! TLS-Zertifikats ein: Wer sich dazwischensetzt, fällt auf und kann die PIN auch nicht offline
//! durchprobieren. Danach meldet sich das Gerät mit einem eigenen Zufallsschlüssel an.

use std::fs;
use std::io::{self, Write};
use std::os::unix::fs::OpenOptionsExt;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use anyhow::{bail, Context, Result};
use ring::rand::{SecureRandom, SystemRandom};
use ring::{digest, hmac};
use serde::{Deserialize, Serialize};
use sha2::Sha256;
use srp::client::SrpClient;
use srp::groups::G_2048;
use srp::server::SrpServer;
use tokio_rustls::rustls::{self, pki_types};

const USER: &[u8] = b"tinyeq";
/// Ab so vielen falschen PINs in Folge gibt es nur noch einen Versuch pro `LOCK_TIME`.
const FREE_ATTEMPTS: u32 = 5;
const LOCK_TIME: Duration = Duration::from_secs(60);

#[derive(Clone, Serialize, Deserialize)]
struct AuthFile {
    salt: String,
    /// SRP-Verifier; die PIN selbst wird nirgends gespeichert.
    verifier: String,
    devices: Vec<Device>,
}

#[derive(Clone, Serialize, Deserialize)]
struct Device {
    name: String,
    /// SHA-256 des Geräteschlüssels.
    key: String,
}

#[derive(Default)]
struct Attempts {
    failed: u32,
    locked_until: Option<Instant>,
}

pub struct Auth {
    path: PathBuf,
    fingerprint: Vec<u8>,
    attempts: Mutex<Attempts>,
}

/// Ein laufender Kopplungsversuch; gilt für genau eine PIN-Eingabe.
pub struct Pairing {
    secret: [u8; 64],
    file: AuthFile,
    pub salt: String,
    pub public: String,
}

pub struct Paired {
    pub key: String,
    pub proof: String,
}

impl Auth {
    pub fn new(path: PathBuf, fingerprint: Vec<u8>) -> Auth {
        Auth { path, fingerprint, attempts: Mutex::default() }
    }

    /// Ist eine PIN gesetzt? Eine unlesbare Datei ist ein Fehler, kein „nein“.
    pub fn has_pin(&self) -> Result<bool> {
        Ok(load(&self.path)?.is_some())
    }

    pub fn knows(&self, key: &str) -> bool {
        let hash = sha256(key.as_bytes());
        match load(&self.path) {
            Ok(Some(file)) => file.devices.iter().any(|d| d.key == hash),
            _ => false,
        }
    }

    pub fn start_pairing(&self) -> Result<Pairing> {
        let file = load(&self.path)?.context("Keine PIN gesetzt")?;
        let secret = random::<64>();
        let public = SrpServer::<Sha256>::new(&G_2048).compute_public_ephemeral(&secret, &unhex(&file.verifier)?);
        Ok(Pairing { secret, salt: file.salt.clone(), public: hex(&public), file })
    }

    /// Prüft den Beweis der App und trägt das Gerät ein.
    pub fn finish_pairing(&self, pairing: Pairing, public: &str, proof: &str, name: &str) -> Result<Paired> {
        // Über die ganze Prüfung gehalten, damit parallele Verbindungen die Sperre nicht umgehen.
        let mut attempts = self.attempts.lock().unwrap();
        if let Some(wait) = attempts.locked_until.and_then(|t| t.checked_duration_since(Instant::now())) {
            bail!("Zu viele Versuche. Bitte {} s warten.", wait.as_secs() + 1);
        }
        let secret = shared_secret(&pairing, public);
        let valid = secret.as_ref().is_ok_and(|s| {
            let (key, message) = evidence(s, "app", &self.fingerprint);
            unhex(proof).is_ok_and(|p| hmac::verify(&key, &message, &p).is_ok())
        });
        if !valid {
            attempts.failed += 1;
            if attempts.failed >= FREE_ATTEMPTS {
                attempts.locked_until = Some(Instant::now() + LOCK_TIME);
            }
            bail!("PIN falsch");
        }
        // Die PIN kann sich seit Beginn geändert haben.
        let mut file = load(&self.path)?.context("Keine PIN gesetzt")?;
        if file.verifier != pairing.file.verifier {
            bail!("Die PIN wurde gerade geändert");
        }
        *attempts = Attempts::default();
        let key = hex(&random::<32>());
        file.devices.push(Device { name: name.chars().take(40).collect(), key: sha256(key.as_bytes()) });
        write_private(&self.path, &serde_json::to_vec_pretty(&file)?)?;
        Ok(Paired { key, proof: hex(&prove(&secret?, "daemon", &self.fingerprint)) })
    }
}

/// Setzt die PIN neu und meldet damit alle Geräte ab.
pub fn set_pin(path: &Path, pin: &str) -> Result<()> {
    if !(6..=12).contains(&pin.len()) || !pin.bytes().all(|b| b.is_ascii_digit()) {
        bail!("Die PIN muss aus 6 bis 12 Ziffern bestehen");
    }
    let salt = random::<16>();
    let verifier = SrpClient::<Sha256>::new(&G_2048).compute_verifier(USER, pin.as_bytes(), &salt);
    let file = AuthFile { salt: hex(&salt), verifier: hex(&verifier), devices: Vec::new() };
    write_private(path, &serde_json::to_vec_pretty(&file)?)
}

/// TLS-Konfiguration und SHA-256 des Zertifikats; beides entsteht beim ersten Start.
pub fn tls(dir: &Path) -> Result<(Arc<rustls::ServerConfig>, Vec<u8>)> {
    let (cert_path, key_path) = (dir.join("tls-cert.der"), dir.join("tls-key.der"));
    if !cert_path.exists() || !key_path.exists() {
        let new = rcgen::generate_simple_self_signed(vec!["tinyeq".into()])?;
        write_private(&key_path, &new.signing_key.serialize_der())?;
        write_private(&cert_path, new.cert.der())?;
    }
    let cert = fs::read(&cert_path)?;
    let key = pki_types::PrivatePkcs8KeyDer::from(fs::read(&key_path)?);
    let fingerprint = digest::digest(&digest::SHA256, &cert).as_ref().to_vec();
    #[allow(deprecated)] // Hinweis auf fehlende Post-Quanten-Verfahren; ring ist schon für Updates dabei
    let provider = rustls::crypto::ring::default_provider();
    let config = rustls::ServerConfig::builder_with_provider(Arc::new(provider))
        .with_safe_default_protocol_versions()?
        .with_no_client_auth()
        .with_single_cert(vec![cert.into()], key.into())
        .with_context(|| format!("TLS-Schlüssel in {} ist unbrauchbar", dir.display()))?;
    Ok((Arc::new(config), fingerprint))
}

fn shared_secret(pairing: &Pairing, public: &str) -> Result<Vec<u8>> {
    SrpServer::<Sha256>::new(&G_2048)
        .process_reply(&pairing.secret, &unhex(&pairing.file.verifier)?, &unhex(public)?)
        .map(|v| v.key().to_vec())
        .map_err(|e| anyhow::anyhow!("{e}"))
}

fn prove(secret: &[u8], role: &str, fingerprint: &[u8]) -> Vec<u8> {
    let (key, message) = evidence(secret, role, fingerprint);
    hmac::sign(&key, &message).as_ref().to_vec()
}

fn evidence(secret: &[u8], role: &str, fingerprint: &[u8]) -> (hmac::Key, Vec<u8>) {
    (hmac::Key::new(hmac::HMAC_SHA256, secret), [role.as_bytes(), fingerprint].concat())
}

fn load(path: &Path) -> Result<Option<AuthFile>> {
    match fs::read(path) {
        Ok(bytes) => Ok(Some(serde_json::from_slice(&bytes).with_context(|| format!("{} ist unlesbar", path.display()))?)),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(None),
        Err(e) => Err(e).with_context(|| format!("{} ist unlesbar", path.display())),
    }
}

/// Nur für den eigenen Benutzer lesbar, und nie eine halbe Datei.
fn write_private(path: &Path, bytes: &[u8]) -> Result<()> {
    if let Some(dir) = path.parent() {
        fs::create_dir_all(dir)?;
    }
    let tmp = path.with_extension("tmp");
    let _ = fs::remove_file(&tmp);
    let mut file = fs::OpenOptions::new().write(true).create_new(true).mode(0o600).open(&tmp)?;
    file.write_all(bytes)?;
    file.sync_all()?;
    Ok(fs::rename(tmp, path)?)
}

fn random<const N: usize>() -> [u8; N] {
    let mut bytes = [0; N];
    SystemRandom::new().fill(&mut bytes).expect("Zufallsquelle des Systems");
    bytes
}

fn sha256(bytes: &[u8]) -> String {
    hex(digest::digest(&digest::SHA256, bytes).as_ref())
}

pub fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn unhex(text: &str) -> Result<Vec<u8>> {
    if !text.is_ascii() || text.len() % 2 != 0 {
        bail!("Ungültige Hex-Zahl");
    }
    (0..text.len()).step_by(2).map(|i| Ok(u8::from_str_radix(&text[i..i + 2], 16)?)).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn auth(name: &str) -> Auth {
        let dir = std::env::temp_dir().join(format!("tinyeq-auth-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        Auth::new(dir.join("auth.json"), vec![9; 32])
    }

    /// Was die App rechnet: öffentlicher Wert, Beweis und das gemeinsame Geheimnis.
    fn app(pairing: &Pairing, pin: &str, secret: &[u8], fingerprint: &[u8]) -> (String, String, Vec<u8>) {
        let client = SrpClient::<Sha256>::new(&G_2048);
        let public = client.compute_public_ephemeral(secret);
        let (salt, theirs) = (unhex(&pairing.salt).unwrap(), unhex(&pairing.public).unwrap());
        let key = client.process_reply(secret, USER, pin.as_bytes(), &salt, &theirs).unwrap().key().to_vec();
        (hex(&public), hex(&prove(&key, "app", fingerprint)), key)
    }

    fn try_pin(auth: &Auth, pin: &str, fingerprint: &[u8]) -> Result<(Paired, Vec<u8>)> {
        let pairing = auth.start_pairing()?;
        let (public, proof, key) = app(&pairing, pin, &random::<64>(), fingerprint);
        Ok((auth.finish_pairing(pairing, &public, &proof, "Handy")?, key))
    }

    #[test]
    fn right_pin_pairs_and_new_pin_revokes() {
        let auth = auth("ok");
        assert!(!auth.has_pin().unwrap());
        set_pin(&auth.path, "123456").unwrap();
        let (paired, key) = try_pin(&auth, "123456", &[9; 32]).unwrap();
        assert_eq!(paired.proof, hex(&prove(&key, "daemon", &[9; 32])));
        assert!(auth.knows(&paired.key));
        assert!(!auth.knows(&"0".repeat(64)));
        assert!(!fs::read_to_string(&auth.path).unwrap().contains(&paired.key));
        set_pin(&auth.path, "654321").unwrap();
        assert!(!auth.knows(&paired.key));
    }

    #[test]
    fn rejects_man_in_the_middle_and_locks_after_wrong_pins() {
        let auth = auth("falsch");
        set_pin(&auth.path, "123456").unwrap();
        // Richtige PIN, aber die App hat ein anderes Zertifikat gesehen.
        assert!(try_pin(&auth, "123456", &[1; 32]).is_err());
        for _ in 1..FREE_ATTEMPTS {
            assert!(try_pin(&auth, "000000", &[9; 32]).is_err());
        }
        // Gesperrt: jetzt hilft auch die richtige nicht.
        let error = try_pin(&auth, "123456", &[9; 32]).err().unwrap().to_string();
        assert!(error.contains("Zu viele Versuche"), "{error}");
    }

    #[test]
    fn rejects_zero_public_value_weak_pins_and_broken_files() {
        let auth = auth("kaputt");
        for bad in ["", "12345", "abcdef", "1234567890123"] {
            assert!(set_pin(&auth.path, bad).is_err());
        }
        set_pin(&auth.path, "123456").unwrap();
        let pairing = auth.start_pairing().unwrap();
        assert!(auth.finish_pairing(pairing, "00", "00", "x").is_err());
        fs::write(&auth.path, "{").unwrap();
        assert!(auth.has_pin().is_err());
    }

    /// Dieselben Werte prüft `PairingTest.kt`: App und Daemon müssen gleich rechnen.
    #[test]
    fn matches_the_app() {
        let salt = [1u8; 16];
        let verifier = SrpClient::<Sha256>::new(&G_2048).compute_verifier(USER, b"123456", &salt);
        let public = SrpServer::<Sha256>::new(&G_2048).compute_public_ephemeral(&[2; 64], &verifier);
        let file = AuthFile { salt: hex(&salt), verifier: hex(&verifier), devices: vec![] };
        let pairing = Pairing { secret: [2; 64], salt: hex(&salt), public: hex(&public), file };
        let (ours, proof, key) = app(&pairing, "123456", &[3; 64], &[9; 32]);
        assert_eq!(shared_secret(&pairing, &ours).unwrap(), key);
        let expected = include_str!("../android/app/src/test/resources/pairing.txt");
        let actual = format!("{}\n{ours}\n{proof}\n{}\n", pairing.public, hex(&prove(&key, "daemon", &[9; 32])));
        assert_eq!(actual, expected);
    }
}
