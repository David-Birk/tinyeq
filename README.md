<p align="center"><img src="docs/hero.webp" alt="TinyEQ: equalize your Linux PC live from your phone"></p>

# TinyEQ

[![Release](https://img.shields.io/github/v/release/David-Birk/tinyeq?style=flat-square&color=3D7DFB)](https://github.com/David-Birk/tinyeq/releases/latest)
[![License](https://img.shields.io/badge/license-MIT-3D7DFB?style=flat-square)](LICENSE)

TinyEQ is a system-wide parametric equalizer for Linux, controlled from an Android app.
Drag a point on the curve and you hear the change right away, in everything your PC plays.

[Deutsch](README.de.md) · [Download](https://github.com/David-Birk/tinyeq/releases/latest) · [Documentation](#documentation) · [Report a bug](https://github.com/David-Birk/tinyeq/issues)

## Install

**On your PC** (x86_64 with PipeWire):

<details open><summary><b>Arch, Manjaro, EndeavourOS</b></summary>

```sh
sudo pacman -S --needed pipewire wireplumber avahi
curl -fsSL https://api.expermint.com/tinyeq/install.sh | sh
```
</details>
<details><summary><b>Ubuntu 24.04+, Linux Mint 22, Debian 13</b></summary>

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
<details><summary><b>Debian 12 and other distributions</b></summary>

The prebuilt program needs glibc 2.39 or later. On Debian 12, [build from source](docs/einrichtung.md).
Ubuntu 22.04 is not supported because its PipeWire is too old.
</details>

The installer asks you to set a PIN. Then choose **TinyEQ** as the output device in your sound settings.

**On your phone** (Android 8 or later): install the APK from the [latest release](https://github.com/David-Birk/tinyeq/releases/latest).
Open it and pick your PC, or enter its host name if it is not listed. Enter the PIN once. The app is currently in German.

The [install script](release/install.sh) needs no root and keeps your settings when you upgrade.

> [!NOTE]
> Connections are encrypted, and only phones paired with your PIN can control the equalizer.
> Without a PIN, anyone on your network can. Set or change it with `tinyeq pin`. Changing it signs out all phones.

## What you get

- 14 bands per channel, with left and right linked or separate
- Peak, shelf, pass and notch filters
- Clipping protection that turns the preamp down before your speakers suffer
- Encrypted connection, protected by a PIN you enter once per phone
- Room measurement with a USB interface and measurement mic, with calibration files as in REW
- Presets you can export and import
- One app for several PCs, found automatically if they run Avahi
- Signed updates for app and PC, with rollback if a new version fails to start

## Command line

You can do it all without the phone, too:

```sh
tinyeq band 0 --gain 6          # boost the lowest band by 6 dB
tinyeq preset save evening      # save the current sound
tinyeq bypass                   # compare with and without EQ
tinyeq status                   # show bands and levels
```

## Documentation

The guides are in German: [Setup and troubleshooting](docs/einrichtung.md) · [App](android/README.md) ·
[Command line](docs/cli.md) · [Protocol](docs/protokoll.md) · [Development](docs/entwicklung.md)

## Contributing

Bug reports and pull requests are welcome, see [CONTRIBUTING.md](CONTRIBUTING.md).

## License

[MIT](LICENSE)
