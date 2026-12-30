<p align="center"><img src="docs/hero.webp" alt="TinyEQ: Equalizer für den Linux-PC, live vom Handy gesteuert"></p>

# TinyEQ

[![Release](https://img.shields.io/github/v/release/David-Birk/tinyeq?style=flat-square&color=3D7DFB)](https://github.com/David-Birk/tinyeq/releases/latest)
[![License](https://img.shields.io/badge/license-MIT-3D7DFB?style=flat-square)](LICENSE)

TinyEQ ist ein systemweiter parametrischer Equalizer für Linux, gesteuert über eine Android-App.
Du ziehst einen Punkt auf der Kurve und hörst die Änderung sofort, bei allem, was dein PC abspielt.

[English](README.md) · [Download](https://github.com/David-Birk/tinyeq/releases/latest) · [Dokumentation](#dokumentation) · [Fehler melden](https://github.com/David-Birk/tinyeq/issues)

## Installieren

**Auf dem PC** (x86_64 mit PipeWire):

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

Dabei legst du eine PIN fest. Wähle danach **TinyEQ** in den Klangeinstellungen als Ausgabegerät.

**Auf dem Handy** (ab Android 8): Installiere die APK aus dem [neuesten Release](https://github.com/David-Birk/tinyeq/releases/latest).
Öffne sie und wähle deinen PC, oder gib seinen Hostnamen ein, falls er nicht in der Liste steht. Die PIN gibst du einmal ein.

Das [Installationsskript](release/install.sh) braucht kein Root und behält beim Aktualisieren deine Einstellungen.

> [!NOTE]
> Die Verbindung ist verschlüsselt, und nur mit der PIN gekoppelte Handys können den Equalizer steuern.
> Ohne PIN kann es jeder in deinem Netz. Setzen oder ändern: `tinyeq pin`. Eine neue PIN meldet alle Handys ab.

## Was es kann

- 14 Bänder je Kanal, links und rechts gemeinsam oder getrennt
- Peak-, Shelf-, Pass- und Notch-Filter
- Schutz vor Übersteuern: Der Preamp geht herunter, bevor die Lautsprecher leiden
- Verschlüsselte Verbindung, geschützt durch eine PIN, die du je Handy einmal eingibst
- Einmessen mit USB-Interface und Messmikrofon, mit Kalibrierdateien wie in REW
- Presets, die du exportieren und importieren kannst
- Eine App für mehrere PCs, automatisch gefunden, wenn dort Avahi läuft
- Signierte Updates für App und PC; startet eine neue Version nicht, kommt die alte zurück

## Kommandozeile

Alles geht auch ohne Handy:

```sh
tinyeq band 0 --gain 6          # tiefstes Band um 6 dB anheben
tinyeq preset save abend        # aktuellen Klang speichern
tinyeq bypass                   # mit und ohne EQ vergleichen
tinyeq status                   # Bänder und Pegel anzeigen
```

## Dokumentation

[Einrichtung und Hilfe](docs/einrichtung.md) · [App](android/README.md) · [Kommandozeile](docs/cli.md) ·
[Protokoll](docs/protokoll.md) · [Entwicklung](docs/entwicklung.md)

## Mitmachen

Fehlerberichte und Pull Requests sind willkommen, siehe [CONTRIBUTING.md](CONTRIBUTING.md) (Englisch).

## Lizenz

[MIT](LICENSE)
