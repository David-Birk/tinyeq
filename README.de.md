<div align="center">

<img src="docs/logo.svg" width="112" alt="TinyEQ logo">

# TinyEQ

**Ein parametrischer Equalizer für Linux, live gesteuert vom Handy**

[![Release](https://img.shields.io/github/v/release/David-Birk/tinyeq?color=3D7DFB)](https://github.com/David-Birk/tinyeq/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-3D7DFB)](LICENSE)
![Linux](https://img.shields.io/badge/Linux-PipeWire-FCC624?logo=linux&logoColor=black)
![Android](https://img.shields.io/badge/Android-8%2B-3DDC84?logo=android&logoColor=white)

[Installation](#installation) • [Benutzung](#benutzung) • [Dokumentation](#dokumentation) • [Mitmachen](#mitmachen)

[English](README.md) • **Deutsch**

<img src="docs/app.png" alt="TinyEQ-App: Frequenzkurve, Presets und Rechnerauswahl">

</div>

TinyEQ gibt jedem Linux-PC mit PipeWire einen systemweiten Equalizer, egal ob Desktop, Laptop oder Mini-PC an der
Anlage. Du ziehst die Bänder auf dem Android-Handy und hörst die Änderung sofort.

## Funktionen

- **14 Bänder je Kanal**: Peak, Low-/High-Shelf, Low-/High-Pass und Notch, links und rechts gemeinsam oder getrennt
- **Live steuern**: Punkte auf der Kurve ziehen, Breite mit zwei Fingern ändern, per Bypass direkt vergleichen
- **Schutz für Lautsprecher**: Anti-Clip senkt den Preamp vor dem Übersteuern, Auto-Lauter hebt ihn bei viel Luft langsam wieder an
- **Verschlüsselt und mit PIN geschützt**: jedes Handy einmal koppeln, danach verbindet es sich von selbst
- **Einmessen**: mit USB-Interface und Messmikrofon, auch mit Kalibrierdateien aus REW
- **Presets**: auf dem Rechner gespeichert, als Datei exportier- und importierbar
- **Mehrere Rechner**: im Netzwerk automatisch gefunden, Wechsel in der App
- **Updates per Knopfdruck**: signiert, für App und Rechner; startet eine neue Version nicht, kommt die vorige zurück
- **Kommandozeile**: alles geht auch ohne Handy

## Installation

### 1. Rechner

Für x86_64 mit PipeWire. Wähle deine Distribution:

<details open><summary><b>Arch, Manjaro, EndeavourOS</b></summary>

```sh
sudo pacman -S --needed pipewire wireplumber avahi
curl -fsSL https://api.expermint.com/tinyeq/install.sh | sh
```
</details>
<details><summary><b>Ubuntu ab 24.04, Linux Mint 22, Debian 13</b></summary>

```sh
sudo apt install pipewire wireplumber avahi-daemon curl
curl -fsSL https://api.expermint.com/tinyeq/install.sh | sh
```
</details>
<details><summary><b>Fedora</b></summary>

```sh
sudo dnf install pipewire wireplumber avahi
curl -fsSL https://api.expermint.com/tinyeq/install.sh | sh
```
</details>
<details><summary><b>openSUSE Tumbleweed</b></summary>

```sh
sudo zypper install pipewire wireplumber avahi
curl -fsSL https://api.expermint.com/tinyeq/install.sh | sh
```
</details>
<details><summary><b>Debian 12 und andere</b></summary>

Das fertige Programm braucht glibc ab 2.39. Auf Debian 12 kannst du TinyEQ [selbst bauen](docs/einrichtung.md).
Ubuntu 22.04 geht nicht, sein PipeWire ist zu alt.
</details>

Das [Skript](release/install.sh) installiert das Programm für deinen Benutzer und richtet einen systemd-Dienst ein, ohne Root.
Es fragt nach einer PIN, aktualisiert auch ältere Versionen und behält deine Einstellungen.

Wähle danach **TinyEQ** in den Klangeinstellungen als Ausgabegerät.

### 2. Android-App

Lade die APK aus dem [neuesten Release](https://github.com/David-Birk/tinyeq/releases/latest) und öffne sie auf dem Handy (ab Android 8).

Selbst bauen oder eine bestimmte Soundkarte wählen: siehe [Einrichtung](docs/einrichtung.md).

> [!NOTE]
> Die Verbindung ist verschlüsselt, und nur mit der PIN gekoppelte Handys können den Equalizer steuern.
> Ohne PIN kann es jeder in deinem Netz. Setzen oder ändern: `tinyeq pin`. Eine neue PIN meldet alle Handys ab.

## Benutzung

Öffne die App, wähle deinen Rechner und gib einmal die PIN ein. Fehlt er in der Liste, füge ihn mit Hostname oder IP-Adresse hinzu.
Lieber alles auf einen Blick? Schalte im Menü „⋯“ das **Legacy-Design** ein.

Auf der Kommandozeile:

```bash
tinyeq status                                          # Bänder, Preamp und Pegel
tinyeq band 1 --gain 6                                 # +6 dB auf Band 1
tinyeq band 0 --type low-shelf --freq 80 --gain 3      # Typ und Frequenz ändern
tinyeq band 2 --channel left --gain -4                 # nur linker Kanal
tinyeq preset save Abend                               # alles als Preset speichern
tinyeq bypass                                          # A/B-Vergleich umschalten
tinyeq update                                          # neueste Version installieren
```

## Dokumentation

| Anleitung | Inhalt |
| --- | --- |
| [Einrichtung](docs/einrichtung.md) | Selbst bauen, Dienst, Soundkarte, Hilfe bei Problemen |
| [Android-App](android/README.md) | Bedienung und Bauen der App |
| [Kommandozeile](docs/cli.md) | Alle Befehle, Anti-Clip und Auto-Lauter im Detail |
| [Protokoll](docs/protokoll.md) | WebSocket und Unix-Socket, für eigene Programme |
| [Entwicklung](docs/entwicklung.md) | Aufbau des Codes und Releases |

## Mitmachen

Fehlerberichte, Ideen und Pull Requests sind willkommen. Lies bitte zuerst die [Hinweise zum Mitmachen](CONTRIBUTING.md) (Englisch).

- [Fehler melden oder Funktion vorschlagen](https://github.com/David-Birk/tinyeq/issues)
- [Sicherheitslücke privat melden](https://github.com/David-Birk/tinyeq/security/advisories/new)

## Lizenz

TinyEQ steht unter der [MIT-Lizenz](LICENSE).
