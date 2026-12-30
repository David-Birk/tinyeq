[← Zurück zur Übersicht](../README.de.md)

# Protokoll

JSON, eine Nachricht pro Zeile (Unix-Socket) bzw. pro WebSocket-Frame.
Die App und die CLI schicken dieselben Anfragen.

| `cmd` | Felder |
|---|---|
| `get_state` | |
| `set_band` | `id`, optional `channel` (`left`/`right`, ohne: beide), `type`, `freq`, `gain`, `q`, `enabled` |
| `set_preamp` | `gain` |
| `bypass` | optional `on` (ohne: umschalten) |
| `anti_clip` | optional `on` (ohne: umschalten) |
| `auto_raise` | optional `on` (ohne: umschalten); Preamp langsam bis 0 dB anheben |
| `auto_gain` | |
| `copy_channel` | `from` (`left`/`right`): alle Bänder auf den anderen Kanal kopieren |
| `reset` | |
| `save_preset` | `name` (max. 40 Zeichen; überschreibt ein vorhandenes) |
| `load_preset` | `name` |
| `delete_preset` | `name` |
| `export_presets` | nur WebSocket; die Antwort kommt als `preset_backup` |
| `import_presets` | `presets` (Format von `presets.json`): gleichnamige ersetzen, andere bleiben |

Der Zustand enthält `channels`: zwei Listen mit je 14 Bändern (`[0]` links,
`[1]` rechts). Preamp und Bypass gelten für beide. Eine alte `state.json` oder
alte Presets mit nur `bands` werden beim Start für beide Kanäle übernommen,
fehlende Bänder (früher waren es 10) mit neutralen aufgefüllt.

Unix-Socket-Antwort: `{"ok":true,"state":{…},"suggested_preamp":-6.0,"meters":{…},"preset":"Abend","presets":["Abend"]}`
oder `{"ok":false,"error":"…"}`.

WebSocket, Server → App:

| `event` | wann |
|---|---|
| `state` (`state`, `suggested_preamp`, `preset`) | beim Verbinden, auf `get_state` und nach jeder Änderung. Eigene `set_band`/`set_preamp` bekommt der Absender nicht zurück, damit Regler beim Ziehen nicht springen. `preset` ist das Preset, das genau dem Zustand entspricht, sonst `null`. |
| `presets` (`presets`) | Namen aller Presets, beim Verbinden und wenn sich die Liste ändert (danach kommt auch ein neues `state`) |
| `preset_backup` (`presets`) | auf `export_presets`: alle Presets samt Inhalt |
| `meters` (`peak_db`, `clips`) | 20-mal pro Sekunde |
| `error` (`error`) | bei ungültigen Anfragen |

Zum Testen ohne App:

```bash
websocat ws://rechner.local:7070/ws
{"cmd":"set_band","id":3,"gain":-3.5}
```

Der Zustand wird 500 ms nach der letzten Änderung in `~/.config/tinyeq/state.json`
gespeichert und beim Start geladen, die Presets sofort in `~/.config/tinyeq/presets.json`. Unlesbare Dateien werden als
`*.json.defekt-<Zeit>` beiseitegelegt statt überschrieben; vor einem Update entsteht `*.json.bak`.
