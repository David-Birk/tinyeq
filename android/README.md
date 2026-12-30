[← Zurück zur Übersicht](../README.de.md)

# TinyEQ für Android

![Kurve, Presets und Rechnerauswahl](../docs/app.png)

Steuert den TinyEQ-Daemon auf einem oder mehreren Rechnern live über das WLAN.

- **Kurve:** Bandpunkte mit einem Finger ziehen (Frequenz und Gain). Mit zwei Fingern
  spreizen oder stauchen ändert die Breite (Q) des ausgewählten Bands.
- **Band auswählen:** Punkt in der Kurve antippen. Darunter Filtertyp, An/Aus und Feinregler für
  Frequenz, Gain und Q.
- **Preset-Menü:** Zeigt das eingestellte Preset und lädt andere. Ein blauer Punkt heißt „seitdem
  geändert“; dann erscheint daneben „Sichern“. Im Preset-Blatt lässt sich das geänderte
  aktualisieren oder ein neues anlegen, ersetzen und löschen.
- **Presets sichern:** Sie liegen auf dem Rechner, nicht in der App. Im Preset-Blatt lassen sie sich
  zusätzlich als Datei exportieren und (auch auf einem anderen Rechner) wieder importieren.
- **Kanal-Menü:** L + R, Links oder Rechts bearbeiten; einen Kanal auf den anderen kopieren.
- **Bypass** oben für den A/B-Vergleich. Pegelanzeige in dBFS mit Clip-LED unter der Kurve.
- **Preamp** unten; im Menü „⋯“ daneben Auto-Gain und Anti-Clip.
- **Anti-Clip** senkt den Preamp kurz vor und bei Clipping automatisch in 0,5-dB-Schritten
  und hebt ihn bei viel Luft langsam wieder an, höchstens bis 0 dB.
  Das Anheben lässt sich oben im Menü „⋯“ mit **Auto-Lauter** abschalten.
- **Reset** im Menü „⋯“ oben rechts.
- **Mehrere Rechner:** Tippen auf den Titel zeigt alle bekannten und wechselt zwischen ihnen. Rechner
  im WLAN findet die App per mDNS (`_tinyeq._tcp`), auch nach einem Adresswechsel; andere lassen
  sich von Hand eintragen.

Die Kurve rechnet die App selbst mit denselben Formeln wie der Daemon. Deshalb
reagiert sie ohne Verzögerung; zum Rechner gehen höchstens 40 Updates pro Sekunde.

## Bauen

1. Ordner `android/` in Android Studio öffnen (Gradle-Sync lädt alles nach).
2. Handy mit USB-Debugging anschließen, ▶ Run.

Tests der Filter-Mathematik: `./gradlew test` (oder in Android Studio `BiquadTest`).

Wenn `gradlew` fehlt: in Android Studio einmal syncen oder mit installiertem Gradle
`gradle wrapper` im Ordner `android/` ausführen.
