# TinyEQ

Live-Parametric-EQ für die Anlage am Tiny, gesteuert vom Android-Handy.
Gesamtplan: [PLAN.md](PLAN.md).

```
Spotify ─▶ Sink „TinyEQ“ ─▶ [EQ] ─▶ Stream „TinyEQ Ausgang“ ─▶ KT USB ─▶ Verstärker
                  ▲                         ▲
     WebSocket :7070/ws (App)     Unix-Socket (CLI)
```

| Teil | Ordner | Stand |
|---|---|---|
| Daemon (Rust) | `src/` | M1 + M2: 10 Bänder je Kanal (L/R getrennt), Smoothing, Preamp, Bypass, Pegel, CLI, WebSocket; M4: Presets |
| Android-App (Kotlin/Compose) | [`android/`](android/README.md) | M3: Kurven-Editor, Bänder ziehen, L + R / Links / Rechts, Verbindung per mDNS; M4: Preset-Leiste |
| mDNS-Ankündigung | `avahi/` | Avahi-Service-Datei |

## Daemon bauen (auf dem Tiny)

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
# 1. Name des KT-USB-Sinks herausfinden
pw-cli ls Node | grep -A2 alsa_output

# 2. Zum Ausprobieren im Vordergrund starten
tinyeq daemon --target alsa_output.usb-XXXX.analog-stereo

# 3. TinyEQ als Default-Sink setzen, dann spielt Spotify darüber
wpctl status                  # ID von „TinyEQ“ unter Sinks
wpctl set-default <ID>

# 4. Damit die App den Tiny findet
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

Bänder sind hier 0–9 (in der App 1–10). Standard: 32 Hz … 16 kHz, Peak, Q 1.
Jeder Kanal hat eigene 10 Bänder. Ohne `--channel` gilt eine Änderung für beide,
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

**Anti-Clip** prüft alle 100 ms, ob das Signal nach dem EQ über 0 dBFS lag, und senkt den
Preamp dann um 0,5 dB, bis nichts mehr clippt (höchstens bis −24 dB). Er geht nicht von
selbst wieder hoch. Es ist kein Limiter: Der erste Clip kommt noch durch. Im Bypass ist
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
| `auto_gain` | |
| `copy_channel` | `from` (`left`/`right`): alle Bänder auf den anderen Kanal kopieren |
| `reset` | |
| `save_preset` | `name` (max. 40 Zeichen; überschreibt ein vorhandenes) |
| `load_preset` | `name` |
| `delete_preset` | `name` |

Der Zustand enthält `channels`: zwei Listen mit je 10 Bändern (`[0]` links,
`[1]` rechts). Preamp und Bypass gelten für beide. Eine alte `state.json` oder
alte Presets mit nur `bands` werden beim Start für beide Kanäle übernommen.

Unix-Socket-Antwort: `{"ok":true,"state":{…},"suggested_preamp":-6.0,"meters":{…},"preset":"Abend","presets":["Abend"]}`
oder `{"ok":false,"error":"…"}`.

WebSocket, Server → App:

| `event` | wann |
|---|---|
| `state` (`state`, `suggested_preamp`, `preset`) | beim Verbinden, auf `get_state` und nach jeder Änderung. Eigene `set_band`/`set_preamp` bekommt der Absender nicht zurück, damit Regler beim Ziehen nicht springen. `preset` ist das Preset, das genau dem Zustand entspricht, sonst `null`. |
| `presets` (`presets`) | Namen aller Presets, beim Verbinden und wenn sich die Liste ändert (danach kommt auch ein neues `state`) |
| `meters` (`peak_db`, `clips`) | 20-mal pro Sekunde |
| `error` (`error`) | bei ungültigen Anfragen |

Zum Testen ohne App:

```bash
websocat ws://tiny.local:7070/ws
{"cmd":"set_band","id":3,"gain":-3.5}
```

Der Zustand wird 500 ms nach der letzten Änderung in `~/.config/tinyeq/state.json`
gespeichert und beim Start geladen, die Presets sofort in `~/.config/tinyeq/presets.json`.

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
