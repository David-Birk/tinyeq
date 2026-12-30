<p align="center"><img src="docs/hero.webp" alt="TinyEQ: Equalizer für den Linux-PC, live vom Handy gesteuert"></p>

# TinyEQ

[![Release](https://img.shields.io/github/v/release/David-Birk/tinyeq?style=flat-square&color=3D7DFB)](https://github.com/David-Birk/tinyeq/releases/latest)
[![License](https://img.shields.io/badge/license-MIT-3D7DFB?style=flat-square)](LICENSE)

TinyEQ ist ein systemweiter parametrischer Equalizer für Linux, gesteuert über eine Android-App.
Du ziehst einen Punkt auf der Kurve und hörst die Änderung sofort, bei allem, was dein PC abspielt.

[English](README.md) · [Download](https://github.com/David-Birk/tinyeq/releases/latest) · [Dokumentation](#dokumentation) · [Fehler melden](https://github.com/David-Birk/tinyeq/issues)

## Installieren

**Auf dem PC** (x86_64 mit PipeWire, zum Beispiel Arch Linux oder Debian 13):

```sh
curl -fsSL https://api.expermint.com/tinyeq/install.sh | sh
```

Wähle danach **TinyEQ** in den Klangeinstellungen als Ausgabegerät.

**Auf dem Handy** (ab Android 8): Installiere die APK aus dem [neuesten Release](https://github.com/David-Birk/tinyeq/releases/latest).
Öffne sie und wähle deinen PC, oder gib seinen Hostnamen ein, falls er nicht in der Liste steht.

Das [Installationsskript](release/install.sh) braucht kein Root und behält beim Aktualisieren deine Einstellungen.
Es setzt glibc 2.39 voraus; auf älteren Systemen kannst du TinyEQ [selbst bauen](docs/einrichtung.md).

> [!WARNING]
> Der Steuerport (7070) hat kein Passwort. Nutze TinyEQ nur in einem Netz, dem du vertraust, und gib den Port nie ins Internet frei.

## Was es kann

- 14 Bänder je Kanal, links und rechts gemeinsam oder getrennt
- Peak-, Shelf-, Pass- und Notch-Filter
- Schutz vor Übersteuern: Der Preamp geht herunter, bevor die Lautsprecher leiden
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
