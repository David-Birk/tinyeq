# M0: Proof of Concept mit filter-chain

Ziel: Prüfen, ob die Kette Spotify → EQ → KT USB sauber läuft und ob Live-Änderungen
per `pw-cli` ohne Knackser durchkommen. (Ohne Smoothing knackt es beim harten Springen
leicht. Das löst erst M1.)

## Setup (auf dem Tiny)

```bash
# 1. KT-USB-Sink finden und in tinyeq-m0.conf bei target.object eintragen
pw-cli ls Node | grep -A2 alsa_output

# 2. Config installieren und PipeWire neu starten
mkdir -p ~/.config/pipewire/pipewire.conf.d
cp tinyeq-m0.conf ~/.config/pipewire/pipewire.conf.d/
systemctl --user restart pipewire pipewire-pulse wireplumber

# 3. TinyEQ als Default-Sink setzen (ID aus wpctl status, Abschnitt Sinks)
wpctl status
wpctl set-default <ID von "TinyEQ (M0)">
```

Danach Spotify neu starten (oder in `pavucontrol` auf „TinyEQ (M0)“ umhängen).

## Testen

```bash
chmod +x eq.sh
./eq.sh band 2 6          # +6 dB bei 64 Hz, sollte deutlich hörbar sein
./eq.sh band 6 -4 1200 2  # -4 dB bei 1,2 kHz, Q 2
./eq.sh preamp -6         # Headroom gegen Clipping
./eq.sh show
./eq.sh reset
```

## Checkliste
- [ ] Spotify läuft hörbar über TinyEQ auf die KT USB
- [ ] Änderungen wirken sofort, ohne Aussetzer
- [ ] Kein Xrun/Knistern bei Quantum 1024 (`pw-top` beobachten)
- [ ] Nach Neustart der Sitzung ist TinyEQ wieder Default
