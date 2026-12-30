# TinyEQ

Parametrischer Live-Equalizer für Linux (PipeWire), gesteuert vom Android-Handy. Ein kleiner
Rust-Daemon hängt als eigenes Ausgabegerät vor der Soundkarte, die App zeigt die Kurve mit
ziehbaren Bändern. Jede Änderung ist sofort zu hören.

![Die App: Kurve, Presets und Rechnerauswahl](docs/app.png)

- **14 Bänder** je Kanal, links und rechts gemeinsam oder getrennt: Peak, Shelves, Low-/High-Pass, Notch
- **Presets** auf dem Rechner gespeichert, als Datei exportier- und importierbar
- **Anti-Clip** senkt den Preamp vor dem Übersteuern, **Auto-Lauter** hebt ihn bei viel Luft wieder an
- **Mehrere Rechner** in einer App, im WLAN automatisch gefunden
- **Updates** für App und Rechner auf Knopfdruck, signiert und mit Rückkehr zur alten Version
- Alles auch über die Kommandozeile

```
Player ─▶ Sink „TinyEQ“ ─▶ [EQ] ─▶ Stream „TinyEQ Ausgang“ ─▶ Soundkarte
                 ▲                         ▲
    WebSocket :7070/ws (App)     Unix-Socket (CLI)
```

> **Nur im eigenen Netz betreiben.** Die Steuerung auf Port 7070 hat kein Passwort: Wer im selben
> Netz ist, kann den EQ verstellen. Den Port nicht ins Internet freigeben.

## Installieren

**Rechner** (x86_64 mit PipeWire, z. B. Arch oder Debian 13), auch über eine ältere Version:

```bash
curl -fsSL https://api.expermint.com/tinyeq/install.sh | sh
```

Danach TinyEQ als Ausgabegerät wählen: ID mit `wpctl status` suchen, dann `wpctl set-default <ID>`.
Eine feste Soundkarte geht mit `… | sh -s -- --target alsa_output.…` (nur bei der ersten Installation).

**App** (ab Android 8): die APK aus den [Releases](https://github.com/David-Birk/tinyeq/releases)
installieren. Mehr dazu in [`android/`](android/README.md).

Neue Versionen meldet die App und aktualisiert sich selbst und den verbundenen Rechner.
Ohne App: `tinyeq update`. Startet die neue Version mit einem Fehler, kommt die alte samt Presets zurück.

## Daemon selbst bauen

```bash
# Abhängigkeiten (Debian/Ubuntu); pipewire-rs braucht bindgen, also clang
sudo apt install build-essential pkg-config clang libclang-dev libpipewire-0.3-dev
# Rust, falls noch nicht da
curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh

cargo test
cargo install --path .      # landet in ~/.cargo/bin/tinyeq
```

Arch: `sudo pacman -S --needed base-devel clang pipewire rustup && rustup default stable`
(die PipeWire-Header sind im Paket `pipewire` enthalten).
Fedora: `sudo dnf install clang clang-devel pipewire-devel`.

## Einrichten

Falls die M0-Config noch aktiv ist, zuerst entfernen, sonst laufen zwei EQs:
`rm ~/.config/pipewire/pipewire.conf.d/tinyeq-m0.conf && systemctl --user restart pipewire`.

```bash
# 1. Name der Soundkarte herausfinden
pw-cli ls Node | grep -A2 alsa_output

# 2. Zum Ausprobieren im Vordergrund starten
tinyeq daemon --target alsa_output.usb-XXXX.analog-stereo

# 3. TinyEQ als Default-Sink setzen, dann läuft alles darüber
wpctl status                  # ID von „TinyEQ“ unter Sinks
wpctl set-default <ID>

# 4. Damit die App den Rechner findet
sudo apt install avahi-daemon        # Arch: sudo pacman -S avahi && sudo systemctl enable --now avahi-daemon
sudo cp avahi/tinyeq.service /etc/avahi/services/
# Firewall, falls aktiv
sudo ufw allow 7070/tcp
```

Dauerhaft als User-Service:

```bash
mkdir -p ~/.config/systemd/user
cp systemd/tinyeq.service ~/.config/systemd/user/
# in ExecStart --target … ergänzen
systemctl --user daemon-reload
systemctl --user enable --now tinyeq
journalctl --user -u tinyeq -f
```

## CLI

Bänder sind hier 0–13 (in der App 1–14). Standard: 32 Hz … 16 kHz, Peak, Q 1.
Jeder Kanal hat eigene 14 Bänder. Ohne `--channel` gilt eine Änderung für beide,
mit `--channel left` (`-c l`) bzw. `--channel right` (`-c r`) nur für einen.

```bash
tinyeq status
tinyeq band 1 --gain 6                       # +6 dB bei 64 Hz, beide Kanäle
tinyeq band 2 -c l --freq 128.5 --gain -4.7 --q 6   # nur links
tinyeq band 2 -c r --freq 144.6 --gain -4.3 --q 6   # nur rechts
tinyeq copy left                             # Bänder von links nach rechts kopieren
tinyeq band 5 --gain -4 --freq 1200 --q 2
tinyeq band 0 --type low-shelf --freq 80 --gain 3 --q 0.7
tinyeq band 9 --off
tinyeq auto-gain                             # Preamp gegen Clipping
tinyeq preamp -6
tinyeq anti-clip off                         # Anti-Clip aus/an (Standard: an)
tinyeq bypass                                # A/B umschalten
tinyeq reset
tinyeq preset save Abend                     # Bänder + Preamp speichern (überschreibt)
tinyeq preset list                           # * = gerade eingestellt
tinyeq preset load Abend
tinyeq preset delete Abend
```

Ein Preset enthält die Bänder beider Kanäle und den Preamp, aber nicht Bypass und Anti-Clip.

**Anti-Clip** prüft alle 100 ms, ob das Signal nach dem EQ über −0,5 dBFS lag, und senkt den
Preamp dann in 0,5-dB-Schritten, bis es darunter bleibt (höchstens bis −24 dB). Hat es wirklich
geclippt, geht es weiter bis unter −1 dBFS, also 1 bis 1,5 dB Headroom. Dieser wird gehalten,
bis der Preamp sich ändert.

Bleibt das Signal 30 s lang unter −3,5 dBFS, geht der Preamp um 0,5 dB hoch, höchstens bis 0 dB
und immer mit mindestens 3 dB Headroom. Pausen zählen nicht. Das gilt auch für einen von Hand
oder per Preset abgesenkten Preamp; soll er unten bleiben, das Anheben mit
`tinyeq auto-raise off` (in der App „Auto-Lauter“) ausschalten. Es wirkt nur zusammen mit Anti-Clip.

Es ist kein Limiter: Der erste Clip kommt noch durch. Im Bypass ist
Anti-Clip wirkungslos, weil der Preamp dort nicht gilt.

Typen: `peak`, `low-shelf`, `high-shelf`, `low-pass`, `high-pass`, `notch`.

## Protokoll

JSON, eine Nachricht pro Zeile (Unix-Socket) bzw. pro WebSocket-Frame.
Die App und die CLI schicken dieselben Anfragen.

| `cmd` | Felder |
|---|---|
| `get_state` | |
| `set_band` | `id`, optional `channel` (`left`/`right`, ohne: beide), `type`, `freq`, `gain`, `q`, `enabled` |
| `set_preamp` | `gain` |
| `bypass` | optional `on` (ohne: umschalten) |
| `anti_clip` | optional `on` (ohne: umschalten) |
| `auto_raise` | optional `on` (ohne: umschalten); Preamp langsam bis 0 dB anheben |
| `auto_gain` | |
| `copy_channel` | `from` (`left`/`right`): alle Bänder auf den anderen Kanal kopieren |
| `reset` | |
| `save_preset` | `name` (max. 40 Zeichen; überschreibt ein vorhandenes) |
| `load_preset` | `name` |
| `delete_preset` | `name` |
| `export_presets` | nur WebSocket; die Antwort kommt als `preset_backup` |
| `import_presets` | `presets` (Format von `presets.json`): gleichnamige ersetzen, andere bleiben |

Der Zustand enthält `channels`: zwei Listen mit je 14 Bändern (`[0]` links,
`[1]` rechts). Preamp und Bypass gelten für beide. Eine alte `state.json` oder
alte Presets mit nur `bands` werden beim Start für beide Kanäle übernommen,
fehlende Bänder (früher waren es 10) mit neutralen aufgefüllt.

Unix-Socket-Antwort: `{"ok":true,"state":{…},"suggested_preamp":-6.0,"meters":{…},"preset":"Abend","presets":["Abend"]}`
oder `{"ok":false,"error":"…"}`.

WebSocket, Server → App:

| `event` | wann |
|---|---|
| `state` (`state`, `suggested_preamp`, `preset`) | beim Verbinden, auf `get_state` und nach jeder Änderung. Eigene `set_band`/`set_preamp` bekommt der Absender nicht zurück, damit Regler beim Ziehen nicht springen. `preset` ist das Preset, das genau dem Zustand entspricht, sonst `null`. |
| `presets` (`presets`) | Namen aller Presets, beim Verbinden und wenn sich die Liste ändert (danach kommt auch ein neues `state`) |
| `preset_backup` (`presets`) | auf `export_presets`: alle Presets samt Inhalt |
| `meters` (`peak_db`, `clips`) | 20-mal pro Sekunde |
| `error` (`error`) | bei ungültigen Anfragen |

Zum Testen ohne App:

```bash
websocat ws://rechner.local:7070/ws
{"cmd":"set_band","id":3,"gain":-3.5}
```

Der Zustand wird 500 ms nach der letzten Änderung in `~/.config/tinyeq/state.json`
gespeichert und beim Start geladen, die Presets sofort in `~/.config/tinyeq/presets.json`. Unlesbare Dateien werden als
`*.json.defekt-<Zeit>` beiseitegelegt statt überschrieben; vor einem Update entsteht `*.json.bak`.

## Aufbau des Daemons

| Datei | Inhalt |
|---|---|
| `src/dsp.rs` | RBJ-Biquads, Frequenzgang, Auto-Gain, geglätteter EQ (plattformunabhängig, mit Tests) |
| `src/state.rs` | Bänder, Preamp, Bypass, Presets; Laden/Speichern |
| `src/protocol.rs` | Anfragen, Antworten, Events und ihre Anwendung auf den Zustand |
| `src/shared.rs` | Zustand zwischen Steuer- und Audio-Thread (ohne Blockieren im Audio-Thread) |
| `src/control.rs` | Unix-Socket für die CLI, gemeinsame Ausführung der Anfragen |
| `src/net.rs` | WebSocket-Server, Pegel-Push, Speichern |
| `src/audio.rs` | PipeWire: Sink-Stream → EQ → Wiedergabe-Stream |

Der Audio-Teil arbeitet fest mit F32 Stereo bei 48 kHz; PipeWire konvertiert bei
Bedarf. Zwischen Ein- und Ausgang liegt etwa ein Quantum zusätzliche Latenz.
Der Wiedergabe-Stream ist nicht passiv, das Gerät bleibt also offen, solange der
Daemon läuft. Das vermeidet Knackser beim Aufwachen der USB-Karte.

Sicherheit: Der WebSocket ist ohne Passwort im ganzen LAN erreichbar. Ein
Pairing-Token ist für später vorgesehen (siehe Plan).

## Neue Version veröffentlichen

`version` in `Cargo.toml` erhöhen (gilt für App und Daemon), dann `release/release.sh <rsync-Ziel>`: baut,
signiert und lädt hoch. Die Schlüssel liegen außerhalb des Repos. Wer TinyEQ selbst verteilen will, braucht
eigene (`release/update.pub`), eine eigene Adresse (`release/url`) und einen Webserver (`release/setup-server.sh`).

Entwickelt wird auf einem eigenen GitLab, dieses Repo ist ein automatischer Spiegel davon. Der ursprüngliche
Plan steht in [PLAN.md](PLAN.md).

## Lizenz

[MIT](LICENSE)
