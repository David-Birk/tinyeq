[← Zurück zur Übersicht](../README.de.md)

# Einrichtung

Für alle, die nicht `install.sh` nutzen oder etwas anpassen wollen.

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

## Wenn etwas nicht geht

| Problem | Lösung |
|---|---|
| Kein Ton durch den EQ | `wpctl status`: Ist „TinyEQ“ das Standardgerät (`*`)? Läuft der Dienst (`systemctl --user status tinyeq`)? |
| Ton auf dem falschen Gerät | `--target` in `~/.config/systemd/user/tinyeq.service` setzen, dann `systemctl --user daemon-reload` und `restart tinyeq` |
| App findet den Rechner nicht | Avahi und Firewall wie oben prüfen, oder Hostname bzw. IP von Hand eintragen (Tippen auf den Titel) |
| „Port 7070 ist belegt“ | TinyEQ läuft schon, zum Beispiel noch in einem Terminal |
| Preamp steigt von selbst | Das ist Auto-Lauter: `tinyeq auto-raise off` oder in der App oben im Menü „⋯“ |
