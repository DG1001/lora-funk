# Devlog

## 2026-12-29: Von zwei alten Boards zum Sprechfunk

**Ziel:** Sprache auf Handy A wird Text, geht über LoRa zu Handy B und wird dort vorgelesen, alles offline.

### Boards

- Zwei Heltec WiFi LoRa 32 mit ESP32-D0WDQ6, 4 MB Flash und Meshtastic 1.1.50 von 2020 (EU433). esptool erkennt einen 26-MHz-Quarz, was laut Heltec für V1 spricht. Die alte Firmware war für V2 gebaut und lief.
- Auslesen mit 921600 Baud brach ab, 460800 klappte mit Wiederholungen. Geflasht wurde mit 230400.
- **Entscheidung:** Bei Meshtastic bleiben statt eigener Firmware. Text per Bluetooth und LoRa kann es schon, es fehlt nur die Sprachseite.
- Meshtastic liefert für Heltec V1/V2 keine fertigen Dateien mehr, also 2.7.26 selbst gebaut (`heltec-v2_0`).
- **Problem:** `CreateProcess: No such file or directory` beim Kompilieren. Vermutlich war die Befehlszeile wegen langer Pfade zu lang für Windows. Mit kurzem Pfad lief der Build durch.
- **Problem:** Neustart-Schleife nach dem Flashen, weil die Firmware 8 MB Flash erwartet. Gelöst mit korrigierter Größenangabe, siehe `tools/patch_flash_size.py`.

### App 0.1

- Eigener kleiner Protobuf-Code statt Bibliothek, weil nur wenige Felder nötig sind.
- Die Firmware nimmt Texte höchstens alle 2 s an, deshalb 2,5 s Abstand.
- Während der Aufnahme wird nicht vorgelesen, sonst hört das Mikrofon mit.
- Spracherkennung mit dem kleinen deutschen Vosk-Modell. Erster Test in beide Richtungen erfolgreich, die Erkennung war aber schwach.
- **Stolperstein:** Läuft die Meshtastic-App im Hintergrund, belegt sie das Board und die Suche bleibt leer.

### App 0.2

- Androids Erkennung auf dem Gerät, Vosk als Reserve. Im Alltagstest deutlich besser.
- **Problem:** Nach der Abfrage der installierten Sprachen meldet der Dienst noch Fehler 11 hinterher, die App wäre auf Vosk zurückgefallen. Jetzt zählt nur die erste Antwort, und die Abfrage hat eine eigene Instanz.
- Texteingabe und Schalter für das Vorlesen.

### App 0.3

- **Pausen:** Bisher endete die Erkennung bei Sprechpausen und wurde neu gestartet, dabei konnten Wörter verloren gehen. Jetzt nimmt die App selbst durchgehend auf und reicht den Ton weiter (`EXTRA_AUDIO_SOURCE` mit `EXTRA_SEGMENTED_SESSION`, ab Android 13). Kann ein Handy das nicht, gilt wieder das alte Verfahren.
- **Erst prüfen:** Erkannter Text kommt auf Wunsch zuerst ins Eingabefeld.
- Das Vosk-Modell wird beim Build geladen statt eingecheckt.
- Gebaut und mit Unit-Tests geprüft, der Test auf den Handys steht noch aus (siehe „Offen“).

### Offen

- Sprechen mit Pausen auf echten Handys testen (0.3)
- „Erst prüfen“ auf echten Handys testen (0.3)
- APK als GitHub-Release anbieten, sobald beide Tests bestanden sind
- Reichweite draußen messen, `LongFast` mit schnelleren Einstellungen vergleichen
- Eigener verschlüsselter Kanal für „An alle“
