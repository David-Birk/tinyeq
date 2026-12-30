[← Zurück zur Übersicht](../README.de.md)

# Kommandozeile

Bänder sind hier 0–13 (in der App 1–14). Standard: 32 Hz … 16 kHz, Peak, Q 1.
Jeder Kanal hat eigene 14 Bänder. Ohne `--channel` gilt eine Änderung für beide,
mit `--channel left` (`-c l`) bzw. `--channel right` (`-c r`) nur für einen.

```bash
tinyeq status
tinyeq band 1 --gain 6                       # +6 dB bei 64 Hz, beide Kanäle
tinyeq band 2 -c l --freq 128.5 --gain -4.7 --q 6   # nur links
tinyeq band 2 -c r --freq 144.6 --gain -4.3 --q 6   # nur rechts
tinyeq copy left                             # Bänder von links nach rechts kopieren
tinyeq band 5 --gain -4 --freq 1200 --q 2
tinyeq band 0 --type low-shelf --freq 80 --gain 3 --q 0.7
tinyeq band 9 --off
tinyeq auto-gain                             # Preamp gegen Clipping
tinyeq preamp -6
tinyeq anti-clip off                         # Anti-Clip aus/an (Standard: an)
tinyeq bypass                                # A/B umschalten
tinyeq reset
tinyeq preset save Abend                     # Bänder + Preamp speichern (überschreibt)
tinyeq preset list                           # * = gerade eingestellt
tinyeq preset load Abend
tinyeq preset delete Abend
```

Ein Preset enthält die Bänder beider Kanäle und den Preamp, aber nicht Bypass und Anti-Clip.

**Anti-Clip** prüft alle 100 ms, ob das Signal nach dem EQ über −0,5 dBFS lag, und senkt den
Preamp dann in 0,5-dB-Schritten, bis es darunter bleibt (höchstens bis −24 dB). Hat es wirklich
geclippt, geht es weiter bis unter −1 dBFS, also 1 bis 1,5 dB Headroom. Dieser wird gehalten,
bis der Preamp sich ändert.

Bleibt das Signal 30 s lang unter −3,5 dBFS, geht der Preamp um 0,5 dB hoch, höchstens bis 0 dB
und immer mit mindestens 3 dB Headroom. Pausen zählen nicht. Das gilt auch für einen von Hand
oder per Preset abgesenkten Preamp; soll er unten bleiben, das Anheben mit
`tinyeq auto-raise off` (in der App „Auto-Lauter“) ausschalten. Es wirkt nur zusammen mit Anti-Clip.

Es ist kein Limiter: Der erste Clip kommt noch durch. Im Bypass ist
Anti-Clip wirkungslos, weil der Preamp dort nicht gilt.

Typen: `peak`, `low-shelf`, `high-shelf`, `low-pass`, `high-pass`, `notch`.
