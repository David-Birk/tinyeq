#!/bin/sh
# Erste Installation des TinyEQ-Daemons (x86_64, glibc ab 2.39). Danach aktualisiert die App.
#   curl -fsSL @URL@/install.sh | sh
#   Mit festem Ausgabegerät: … | sh -s -- --target alsa_output.…
set -eu
url=@URL@
[ "$(uname -m)" = x86_64 ] || { echo "Nur x86_64 wird unterstützt"; exit 1; }
unit=$HOME/.config/systemd/user/tinyeq.service

# Vorhandene Installation ersetzen: die, die der Dienst startet, sonst die im PATH. Neu: ~/.local/bin.
exe=
[ ! -e "$unit" ] || exe=$(sed -n 's/^ExecStart=\([^ ]*\).*/\1/p' "$unit" | head -1 | sed "s|%h|$HOME|")
[ -x "$exe" ] || exe=$(command -v tinyeq || true)
[ -n "$exe" ] || { [ -x "$HOME/.cargo/bin/tinyeq" ] && exe=$HOME/.cargo/bin/tinyeq; } || exe=$HOME/.local/bin/tinyeq
mkdir -p "$(dirname "$exe")" "$(dirname "$unit")"
[ -w "$(dirname "$exe")" ] || { echo "Keine Schreibrechte in $(dirname "$exe")"; exit 1; }

manifest=$(curl -fsSL "$url/manifest.json")
line=$(printf '%s\n' "$manifest" | grep '"x86_64"')
file=$(printf '%s' "$line" | sed 's/.*"file": "\([^"]*\)".*/\1/')
sum=$(printf '%s' "$line" | sed 's/.*"sha256": "\([^"]*\)".*/\1/')
trap 'rm -f "$exe.new"' EXIT
curl -fsSL "$url/$file" -o "$exe.new"
echo "$sum  $exe.new" | sha256sum -c - >/dev/null
chmod 755 "$exe.new"
"$exe.new" --version || {
    echo "Läuft hier nicht: PipeWire fehlt oder das System ist zu alt (glibc ab 2.39 nötig)."
    echo "Selbst bauen: https://github.com/David-Birk/tinyeq/blob/main/docs/einrichtung.md"
    exit 1
}
[ ! -e "$exe" ] || cp "$exe" "$exe.bak"
mv "$exe.new" "$exe"

if [ ! -e "$unit" ]; then
    cat > "$unit" <<UNIT
[Unit]
Description=TinyEQ Parametric-EQ
After=pipewire.service wireplumber.service
Wants=pipewire.service

[Service]
ExecStart=$exe daemon $*
Restart=always
RestartSec=2

[Install]
WantedBy=default.target
UNIT
fi
systemctl --user daemon-reload
systemctl --user enable tinyeq
systemctl --user restart tinyeq
echo "TinyEQ läuft auf Port 7070."
# stdin ist bei „curl | sh“ dieses Skript, deshalb direkt vom Terminal lesen.
if [ ! -e "${XDG_CONFIG_HOME:-$HOME/.config}/tinyeq/auth.json" ]; then
    echo "Die PIN schützt vor fremden Zugriffen, die App fragt einmal danach."
    if ! (: </dev/tty) 2>/dev/null || ! "$exe" pin </dev/tty; then
        echo "Noch keine PIN: Jeder im Netz kann den EQ verstellen. Nachholen mit: $exe pin"
    fi
fi
if [ -e /etc/avahi/services/tinyeq.service ]; then
    echo "In der App erscheint dieser Rechner von selbst."
else
    echo "Damit die App diesen Rechner von selbst findet (avahi muss installiert sein und laufen):"
    echo "  curl -fsSL $url/tinyeq.service | sudo tee /etc/avahi/services/tinyeq.service"
    echo "Sonst in der App von Hand eintragen: $(uname -n) oder die IP."
fi
