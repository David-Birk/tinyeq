[← Zurück zur Übersicht](../README.de.md)

# Entwicklung

| Ordner | Inhalt |
|---|---|
| `src/` | Daemon und Kommandozeile (Rust) |
| [`android/`](../android/README.md) | App (Kotlin, Jetpack Compose) |
| `avahi/`, `systemd/` | Netzwerk-Ankündigung und Dienst |
| `release/` | Bauen, Signieren, Installieren |
| [`m0/`](../m0/README.md) | Der erste Versuch nur mit PipeWire-Konfiguration |

## Aufbau des Daemons

| Datei | Inhalt |
|---|---|
| `src/dsp.rs` | RBJ-Biquads, Frequenzgang, Auto-Gain, geglätteter EQ (plattformunabhängig, mit Tests) |
| `src/state.rs` | Bänder, Preamp, Bypass, Presets; Laden/Speichern |
| `src/protocol.rs` | Anfragen, Antworten, Events und ihre Anwendung auf den Zustand |
| `src/shared.rs` | Zustand zwischen Steuer- und Audio-Thread (ohne Blockieren im Audio-Thread) |
| `src/control.rs` | Unix-Socket für die CLI, gemeinsame Ausführung der Anfragen |
| `src/auth.rs` | PIN, Koppeln (SRP), Geräteschlüssel, TLS-Zertifikat |
| `src/measure.rs` | Einmessen: Rauschen zum Einpegeln, Sweep, Aufnahme, Frequenzgang; der Vorschlag entsteht in der App (`AutoEq.kt`) |
| `src/net.rs` | WebSocket-Server, Pegel-Push, Speichern |
| `src/update.rs` | Signierte Selbst-Updates mit Rückkehr zur alten Version |
| `src/audio.rs` | PipeWire: Sink-Stream → EQ → Wiedergabe-Stream |

Der Audio-Teil arbeitet fest mit F32 Stereo bei 48 kHz; PipeWire konvertiert bei
Bedarf. Zwischen Ein- und Ausgang liegt etwa ein Quantum zusätzliche Latenz.
Der Wiedergabe-Stream ist nicht passiv, das Gerät bleibt also offen, solange der
Daemon läuft. Das vermeidet Knackser beim Aufwachen der USB-Karte.

Sicherheit: Der WebSocket ist verschlüsselt und per PIN geschützt, siehe [Protokoll](protokoll.md#verschlüsselung-und-pin).
Ohne gesetzte PIN kann jeder im LAN den EQ steuern.

## Neue Version veröffentlichen

`version` in `Cargo.toml` erhöhen (gilt für App und Daemon), dann `release/release.sh <rsync-Ziel>`: baut,
signiert und lädt hoch. Die Schlüssel liegen außerhalb des Repos. Wer TinyEQ selbst verteilen will, braucht
eigene (`release/update.pub`), eine eigene Adresse (`release/url`) und einen Webserver (`release/setup-server.sh`).

Entwickelt wird auf einem eigenen GitLab. Dessen `main` wird nach jedem Push automatisch nach GitHub gespiegelt.
