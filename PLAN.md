# TinyEQ – Live-Parametric-EQ für den Tiny mit Android-Steuerung

Ein kleiner Daemon auf dem Tiny hängt als eigener PipeWire-Filter zwischen Spotify
und der KT-USB-Karte. Eine Android-App zeigt eine EQ-Kurve mit ziehbaren Bändern
(Bedienkonzept angelehnt an Poweramp, eigenes Design) und schickt jede Änderung live
per WebSocket an den Tiny. Die App rechnet die Kurve lokal, damit sich die Bedienung
sofort anfühlt. Den Klang rechnet der Tiny.

```
Spotify ─▶ [TinyEQ-Node (Rust, PipeWire)] ─▶ KT USB Audio ─▶ Verstärker
                    ▲  WebSocket (LAN, mDNS)
              Android-App (Kotlin/Compose)
```

## Komponente 1: Daemon auf dem Tiny (Rust)

### DSP
- Eigener PipeWire-Filter-Node mit `pipewire-rs`, registriert als `Audio/Sink` „TinyEQ“.
  Dadurch lässt sich der Filtertyp pro Band live wechseln. Mit dem eingebauten
  `filter-chain` ginge das nur mit Neuladen.
- Biquads nach RBJ-Cookbook: Peak, Low-/High-Shelf, Low-/High-Pass, Notch, pro Band an/aus.
  Zum Start 10 Bänder, für den i5 ist das keine nennenswerte Last.
- Koeffizienten-Smoothing über 10–20 ms beim Ziehen, gegen Zipper-Geräusche und Knackser.
- Preamp mit Auto-Gain-Vorschlag (negativ um den höchsten Boost), optional True-Peak-Limiter
  als Clipping-Schutz.
- Bypass für einen schnellen A/B-Vergleich.

### Netzwerk
- WebSocket-Server (`tokio` + `axum`), Nachrichten als JSON (später eventuell MessagePack).
- mDNS-Announce als `_tinyeq._tcp` über Avahi, damit die App den Tiny ohne IP-Eingabe findet.
- Server → App: aktueller Zustand, Pegel und Clip-Anzeige mit ~30 Hz, optional FFT-Spektrum.
- App → Server: `set_band {id, type, freq, gain, q}`, `set_preamp`, `bypass`,
  `load_preset`, `save_preset`.

### Persistenz und Betrieb
- Zustand und Presets als TOML oder JSON in `~/.config/tinyeq/`, beim Start wiederherstellen.
- systemd-User-Service, gestartet mit der Sitzung, in der auch PipeWire läuft.
- Import von AutoEQ- und REW-Filterdateien für die Raumkorrektur.

## Komponente 2: Android-App (Kotlin + Jetpack Compose)

### Hauptscreen
- Große Frequenzkurve: x-Achse logarithmisch von 20 Hz bis 20 kHz, y-Achse ±15 dB.
  Bänder sind farbige Punkte, die man direkt zieht (Frequenz und Gain).
- Pinch oder ein Drehregler unter dem Band ändert Q. Long-Press öffnet ein Menü für
  Filtertyp, An/Aus und Löschen.
- Darunter Preamp-Regler, Bypass-Taste und Pegel-/Clip-LED.
- Optional ein Spektrum-Overlay hinter der Kurve.
- Preset-Streifen oben zum Wischen.

### Technik
- Eigenes Canvas-Composable für die Kurve. Die App berechnet die Gesamtkurve mit denselben
  RBJ-Formeln wie der Daemon, so gibt es Feedback ohne Netzwerk-Roundtrip.
- Updates beim Ziehen auf ~30–60 Hz drosseln, der letzte Wert wird immer gesendet.
- OkHttp-WebSocket plus Android `NsdManager` für mDNS.
- Später: Benachrichtigung oder Quick-Settings-Kachel für Bypass und Preset-Wechsel.

## Meilensteine

| | Ziel | Inhalt |
|---|---|---|
| **M0** | Proof of Concept (ein Abend) | PipeWire `filter-chain` mit fixen `bq_peaking`-Nodes, Werte per `pw-cli set-param` live ändern. Prüft, ob die Kette mit Spotify und KT USB sauber läuft. → [`m0/`](m0/README.md) |
| **M1** | Daemon-DSP | Rust-Node mit 10 Bändern, Smoothing, Preamp, gesteuert über eine CLI. → [`README.md`](README.md) |
| **M2** | Netzwerk | WebSocket-Protokoll und mDNS, zum Testen reicht `websocat`. → `src/net.rs`, `avahi/` |
| **M3** | App-MVP | Kurven-Editor, Verbindung, Bänder ziehen. → [`android/`](android/README.md) |
| **M4** | Komfort | ~~Presets~~ (Daemon, CLI, App), AutoEQ-/REW-Import, Pegelanzeige, Limiter. |
| **M5** | Feinschliff | Spektrum, Quick-Settings-Kachel, Profile pro Ausgang (KT USB oder onboard). |

## Risiken und Stolpersteine
- **Routing:** Spotify muss auf den TinyEQ-Sink gehen, per `wpctl set-default` oder per
  WirePlumber-Regel pro App.
- **Sitzungsabhängigkeit:** PipeWire läuft pro User. Daemon und Spotify müssen in derselben
  Sitzung laufen, also im Autologin-Setup.
- **Latenz:** Unkritisch, weil Musik ohne Video läuft. Die Quantum-Größe kann großzügig
  bleiben, etwa 1024.
- **Sicherheit:** Nur im LAN betreiben, mit einem einfachen Pairing-Token beim ersten Verbinden.
