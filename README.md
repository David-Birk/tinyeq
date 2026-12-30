# TinyEQ

[![Release](https://img.shields.io/github/v/release/David-Birk/tinyeq)](https://github.com/David-Birk/tinyeq/releases/latest)
[![Lizenz: MIT](https://img.shields.io/badge/Lizenz-MIT-blue)](LICENSE)

Parametrischer Equalizer für jeden Linux-PC mit PipeWire, live gesteuert vom Android-Handy: ob
Desktop, Laptop oder Mini-PC an der Anlage. Er wirkt auf alles, was der Rechner abspielt.

[Installieren](#installieren) · [Dokumentation](#dokumentation) · [Mitmachen](CONTRIBUTING.md) · [Fehler melden](https://github.com/David-Birk/tinyeq/issues)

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

**1. Rechner** (x86_64, PipeWire, glibc ab 2.39: zum Beispiel Arch oder Debian 13):

```bash
curl -fsSL https://api.expermint.com/tinyeq/install.sh | sh
```

Das Skript aktualisiert auch ältere Versionen; Einstellungen und Presets bleiben erhalten.

**2. TinyEQ als Ausgabegerät wählen**, in den Klangeinstellungen oder mit `wpctl status` und `wpctl set-default <ID>`.

**3. App** (ab Android 8): APK aus dem [neuesten Release](https://github.com/David-Birk/tinyeq/releases/latest) installieren.

Neue Versionen meldet die App und aktualisiert sich und den verbundenen Rechner. Ohne App: `tinyeq update`.

Ältere Distribution, andere Architektur, feste Soundkarte, Firewall: siehe [Einrichtung](docs/einrichtung.md).

## Dokumentation

| | |
|---|---|
| [Einrichtung](docs/einrichtung.md) | Selbst bauen, Dienst, Soundkarte wählen, Hilfe bei Problemen |
| [App](android/README.md) | Bedienung und Bauen der Android-App |
| [Kommandozeile](docs/cli.md) | Alle Befehle, Anti-Clip und Auto-Lauter im Detail |
| [Protokoll](docs/protokoll.md) | WebSocket und Unix-Socket, für eigene Programme |
| [Entwicklung](docs/entwicklung.md) | Aufbau des Codes, neue Versionen veröffentlichen |
| [Mitmachen](CONTRIBUTING.md) | Fehler melden und Code beitragen |

## Lizenz

[MIT](LICENSE)
