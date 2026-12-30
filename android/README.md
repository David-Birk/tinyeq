# TinyEQ für Android

Steuert den TinyEQ-Daemon auf dem Tiny live über das WLAN.

- **Kurve:** Bandpunkte mit einem Finger ziehen (Frequenz und Gain). Mit zwei Fingern
  spreizen oder stauchen ändert die Breite (Q) des ausgewählten Bands.
- **Bandleiste 1–10:** Band auswählen. Darunter Filtertyp, An/Aus und Feinregler für
  Frequenz, Gain und Q.
- **Preset-Leiste oben:** Tippen lädt ein Preset, lange drücken überschreibt es mit den
  aktuellen Werten oder löscht es. „+ Speichern“ legt ein neues an. Hervorgehoben ist das
  Preset, das genau eingestellt ist; nach jeder Änderung an Bändern oder Preamp nicht mehr.
- **Preamp, Auto-Gain, Bypass** für den A/B-Vergleich, Pegelanzeige mit Clip-LED.
- **Anti-Clip** (neben der Clip-LED): senkt den Preamp bei Clipping automatisch in 0,5-dB-Schritten.
- **Verbindung:** findet den Tiny per mDNS (`_tinyeq._tcp`). Alternativ IP über
  den Verbindungs-Chip oben eingeben. Die letzte Adresse wird gespeichert.

Die Kurve rechnet die App selbst mit denselben Formeln wie der Daemon. Deshalb
reagiert sie ohne Verzögerung; zum Tiny gehen höchstens 40 Updates pro Sekunde.

## Bauen

1. Ordner `android/` in Android Studio öffnen (Gradle-Sync lädt alles nach).
2. Handy mit USB-Debugging anschließen, ▶ Run.

Tests der Filter-Mathematik: `./gradlew test` (oder in Android Studio `BiquadTest`).

Wenn `gradlew` fehlt: in Android Studio einmal syncen oder mit installiertem Gradle
`gradle wrapper` im Ordner `android/` ausführen.
