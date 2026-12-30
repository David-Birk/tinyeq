# Mitmachen

Fehlerberichte, Ideen und Code sind willkommen.

## Fehler melden

Bitte als [Issue](https://github.com/David-Birk/tinyeq/issues) mit:

- Distribution und Ausgabe von `tinyeq --version` und `tinyeq status`
- Log: `journalctl --user -u tinyeq -n 50`
- bei der App: Android-Version, App-Version und was du getippt hast

Sicherheitslücken bitte nicht als öffentliches Issue, sondern über
[Security → Report a vulnerability](https://github.com/David-Birk/tinyeq/security/advisories/new).

## Code beitragen

1. Repo forken, Branch anlegen, ändern.
2. Tests laufen lassen:
   ```bash
   cargo test                                    # Daemon
   cd android && gradle testDebugUnitTest        # App
   ```
3. Pull Request öffnen und kurz beschreiben, was sich für Nutzer ändert.

Dieses Repo ist ein Spiegel, entwickelt wird auf einem eigenen GitLab. Pull Requests werden deshalb
nicht direkt hier gemergt, sondern dort übernommen und erscheinen danach auch hier. Du bleibst Autor des Commits.

## Worauf es ankommt

- **Lautsprecher schützen:** Nichts darf plötzlich lauter werden oder knacken, auch nicht bei Neustart,
  Update oder unlesbaren Dateien.
- **Der Audio-Thread blockiert nie:** keine Locks, die warten, keine Speicheranforderung, keine Ein-/Ausgabe.
- **Alte Einstellungen bleiben lesbar.** Ändert sich das Format, gehört ein Test mit einer alten Datei dazu.
- **App und Daemon rechnen gleich:** Filterformeln stehen in `src/dsp.rs` und `Biquad.kt`.
- Oberfläche, Kommentare und Doku sind auf Deutsch.

Einstieg in den Code: [docs/entwicklung.md](docs/entwicklung.md). Beiträge stehen unter der [MIT-Lizenz](LICENSE).
