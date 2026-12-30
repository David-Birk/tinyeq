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
| `measure` | `input` (Name aus `inputs`), `channel`, `level` (−60 bis −10 dBFS): einen Kanal einmessen, dauert etwa 8 s |
| `test_tone` | wie `measure`: Rauschen zum Einpegeln. Wiederholen ändert Kanal und Pegel; nach 6 s ohne Wiederholung endet es |
| `stop_measure` | laufende Messung oder Rauschen beenden |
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
| `inputs` (`inputs`: `name`, `label`) | angeschlossene Interfaces mit Eingang, beim Verbinden und bei jeder Änderung |
| `measurement` (`phase`, `channel`, `db`, `mic`, `noise`, `error`) | Verlauf einer Messung oder des Rauschens. `mic`, `noise`: nur beim Rauschen, Spitze am Mikrofon mit und ohne Rauschen in dBFS. `db`: 240 Werte, logarithmisch von 20 Hz bis 20 kHz, ohne Mikrofon-Kalibrierung |
| `error` (`error`) | bei ungültigen Anfragen |

Zum Testen ohne App: `tinyeq raw '{"cmd":"set_band","id":3,"gain":-3.5}'`

## Verschlüsselung und PIN

Der WebSocket liegt unter `wss://<rechner>:7070/ws`. Das Zertifikat ist selbst signiert und entsteht beim ersten
Start; es zählt nur sein Fingerabdruck (SHA-256 über das DER). Ohne gesetzte PIN nimmt derselbe Port auch
Klartext an, damit Apps bis 0.3.0 weiter funktionieren. Mit PIN antwortet er darauf mit `426`.

Ein gekoppeltes Gerät schickt beim Verbinden `Authorization: Bearer <key>`. Sonst kommt statt aller Events:

1. Server: `{"event":"pin_required","salt":…,"public":…}`, nach einem Fehlversuch zusätzlich `error`
2. App: `{"cmd":"pair","public":…,"proof":…,"name":"Pixel 9"}`
3. Server: `{"event":"paired","key":…,"proof":…}`, danach die normalen Events, oder wieder `pin_required`

Alle Werte sind Hex. Gerechnet wird SRP-6a mit der 2048-Bit-Gruppe aus RFC 5054, SHA-256, Benutzer `tinyeq`
und der PIN als Passwort; `u = H(A | B)` ohne Auffüllen. `proof` ist HMAC-SHA256 mit dem gemeinsamen Geheimnis über
`app` bzw. `daemon` und den Fingerabdruck des Zertifikats. Die App muss den `proof` des Servers prüfen, bevor sie
`key` speichert. Nach fünf falschen PINs in Folge ist nur noch ein Versuch pro Minute möglich.
Testwerte: `android/app/src/test/resources/pairing.txt`.

In `~/.config/tinyeq/auth.json` stehen nur der SRP-Verifier und Hashes der Geräteschlüssel.

Der Zustand wird 500 ms nach der letzten Änderung in `~/.config/tinyeq/state.json`
gespeichert und beim Start geladen, die Presets sofort in `~/.config/tinyeq/presets.json`. Unlesbare Dateien werden als
`*.json.defekt-<Zeit>` beiseitegelegt statt überschrieben; vor einem Update entsteht `*.json.bak`.
