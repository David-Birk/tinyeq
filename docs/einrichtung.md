[← Zurück zur Übersicht](../README.de.md)

# Einrichtung

Für alle, die nicht `install.sh` nutzen oder etwas anpassen wollen.

## Daemon selbst bauen

Getestet auf diesen Distributionen und Debian 12. Ubuntu 22.04 geht nicht, sein PipeWire ist zu alt.

| Distribution | Abhängigkeiten |
|---|---|
| Arch, Manjaro, EndeavourOS | `sudo pacman -S --needed base-devel git clang pipewire` |
| Ubuntu ab 24.04, Debian ab 12 | `sudo apt install build-essential git curl pkg-config clang libclang-dev libpipewire-0.3-dev` |
| Fedora | `sudo dnf install git gcc clang clang-devel pipewire-devel pkgconf-pkg-config` |
| openSUSE Tumbleweed | `sudo zypper install git gcc clang clang-devel pipewire-devel pkgconf-pkg-config` |

```bash
# Rust, falls noch nicht da
curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh

git clone https://github.com/David-Birk/tinyeq.git && cd tinyeq
cargo install --locked --path .      # landet in ~/.cargo/bin/tinyeq
```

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
# (Paket avahi-daemon bei Debian/Ubuntu, sonst avahi)
sudo systemctl enable --now avahi-daemon
sudo cp avahi/tinyeq.service /etc/avahi/services/

# 5. Firewall, falls aktiv
sudo ufw allow 7070/tcp                                                      # Ubuntu, Mint
sudo firewall-cmd --permanent --add-port=7070/tcp && sudo firewall-cmd --reload   # Fedora, openSUSE

# 6. PIN festlegen, die App fragt einmal danach
tinyeq pin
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
| App meldet „nicht erkannt“ | Unter der Adresse antwortet ein anderer Rechner, oder `~/.config/tinyeq/tls-*.der` ist neu. Nur im zweiten Fall „Neu koppeln“ |
| PIN vergessen | Mit `tinyeq pin` eine neue setzen; alle Handys koppeln sich dann neu |
| „Port 7070 ist belegt“ | TinyEQ läuft schon, zum Beispiel noch in einem Terminal |
| Preamp steigt von selbst | Das ist Auto-Lauter: `tinyeq auto-raise off` oder in der App oben im Menü „⋯“ |
