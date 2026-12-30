<div align="center">

<img src="docs/logo.svg" width="112" alt="TinyEQ logo">

# TinyEQ

**A parametric equalizer for Linux that you control live from your phone**

[![Release](https://img.shields.io/github/v/release/David-Birk/tinyeq?color=3D7DFB)](https://github.com/David-Birk/tinyeq/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-3D7DFB)](LICENSE)
![Linux](https://img.shields.io/badge/Linux-PipeWire-FCC624?logo=linux&logoColor=black)
![Android](https://img.shields.io/badge/Android-8%2B-3DDC84?logo=android&logoColor=white)

[Installation](#installation) • [Usage](#usage) • [Documentation](#documentation) • [Contributing](#contributing)

**English** • [Deutsch](README.de.md)

<img src="docs/app.png" alt="TinyEQ app: frequency curve, presets and computer selection">

</div>

TinyEQ adds a system-wide equalizer to any Linux PC running PipeWire, whether desktop, laptop or a mini PC
wired to your amplifier. Drag the bands on your Android phone and hear the change immediately.

## Features

- **14 bands per channel**: peak, low/high shelf, low/high pass and notch, for left and right together or separately
- **Live control**: drag points on the curve, pinch to change the width, compare with one tap on bypass
- **Speaker protection**: Anti-Clip lowers the preamp before the signal clips, Auto-Lauter ("auto louder") slowly raises it again when there is headroom
- **Presets**: stored on the computer, with export and import as a file
- **Multiple computers**: found automatically on your network, switch between them in the app
- **One-tap updates**: signed updates for the app and the computer; if a new version fails to start, the previous one is restored
- **Command line**: everything also works without a phone

## Installation

### 1. Computer

Requires x86_64, PipeWire and glibc 2.39 or later. Tested on Arch Linux and Debian 13.

```bash
curl -fsSL https://api.expermint.com/tinyeq/install.sh | sh
```

The [script](release/install.sh) installs the program for your user and sets up a systemd user service, no root needed.
It also upgrades older versions and keeps your settings.

Then select **TinyEQ** as the output device in your sound settings.

### 2. Android app

Download the APK from the [latest release](https://github.com/David-Birk/tinyeq/releases/latest) and open it on your phone (Android 8 or later).
The app interface is currently in German.

To build from source or choose a specific sound card, see the [setup guide](docs/einrichtung.md).

> [!IMPORTANT]
> Port 7070 has no password: anyone on your network can change the equalizer. Do not expose it to the internet.

## Usage

Open the app and pick your computer. If it is not found automatically, tap the title and enter its host name or IP address.

From the command line:

```bash
tinyeq status                                          # bands, preamp and levels
tinyeq band 1 --gain 6                                 # +6 dB on band 1
tinyeq band 0 --type low-shelf --freq 80 --gain 3      # change type and frequency
tinyeq band 2 --channel left --gain -4                 # left channel only
tinyeq preset save Evening                             # save everything as a preset
tinyeq bypass                                          # toggle for an A/B comparison
tinyeq update                                          # install the latest version
```

## How it works

```mermaid
flowchart LR
    P[Music, browser, games] --> S[TinyEQ<br>virtual output] --> K[Sound card]
    A[Android app] -- WebSocket --> S
    C[Command line] -- Unix socket --> S
```

A small Rust daemon registers a virtual output device in PipeWire, filters the audio and passes it on to your sound card.
The app calculates the curve with the same formulas, so it responds without waiting for the network.

## Documentation

The detailed documentation is in German.

| Guide | Contents |
| --- | --- |
| [Setup](docs/einrichtung.md) | Building from source, service, sound card, troubleshooting |
| [Android app](android/README.md) | Using and building the app |
| [Command line](docs/cli.md) | All commands, Anti-Clip and Auto-Lauter in detail |
| [Protocol](docs/protokoll.md) | WebSocket and Unix socket, for your own tools |
| [Development](docs/entwicklung.md) | Code structure and releases |

## Contributing

Bug reports, ideas and pull requests are welcome. Please read the [contributing guide](CONTRIBUTING.md) first.

- [Report a bug or suggest a feature](https://github.com/David-Birk/tinyeq/issues)
- [Report a security issue privately](https://github.com/David-Birk/tinyeq/security/advisories/new)

## License

TinyEQ is released under the [MIT License](LICENSE).
