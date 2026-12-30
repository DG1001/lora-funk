# LoRa Funk

Sprechfunk-Experiment ohne Internet und Mobilfunk, mit alten Heltec-LoRa-Boards und Android-Handys:

```mermaid
flowchart LR
    subgraph A["Sender"]
        direction TB
        S1["Handy A<br/>Sprache → Text"] -->|Bluetooth| H1["Heltec A<br/>Meshtastic"]
    end
    subgraph B["Empfänger"]
        direction TB
        H2["Heltec B<br/>Meshtastic"] -->|Bluetooth| S2["Handy B<br/>Text → Sprache"]
    end
    A -. "LoRa 433 MHz, nur Text" .-> B
```

Über Funk geht nur Text, keine Tonaufnahme. Auf den Boards läuft [Meshtastic](https://meshtastic.org), die App in diesem Repo übernimmt Spracherkennung, Versand und Vorlesen.

**Status:** Testprojekt. Funktioniert mit zwei Boards und zwei Handys in beide Richtungen. Reichweite ist noch nicht gemessen. Die Neuerungen aus 0.3 (durchgehende Aufnahme, „Erst prüfen“) sind auf Handys noch nicht erprobt, offene Punkte stehen im [DEVLOG](DEVLOG.md#offen).

> **Nicht für Notfälle gedacht.** Reichweite und Zustellung sind nicht garantiert. Im Notfall 112 wählen.

## Funktionen

- **Halten und sprechen:** Taste drücken, sprechen, loslassen. Der Text wird gesendet und drüben vorgelesen.
- **Offline-Erkennung:** Androids Erkennung auf dem Gerät, als Reserve [Vosk](https://alphacephei.com/vosk/). Die App hat keine Internet-Berechtigung.
- **Durchgehende Aufnahme** ab Android 13, damit Sprechpausen nichts verschlucken.
- **Erst prüfen:** Erkannter Text landet auf Wunsch im Eingabefeld statt sofort im Funk.
- **Texteingabe** ganz ohne Mikrofon.
- **Vorlesen aus:** Nur Text, im Hintergrund als lautlose Benachrichtigung.
- **Zustellstatus** pro Nachricht, automatisches Wiederverbinden, lange Texte werden aufgeteilt.

## Ablauf einer Nachricht

So läuft eine Nachricht an ein bestimmtes Board. Der Rückweg funktioniert genauso.

```mermaid
sequenceDiagram
    actor A as Person A
    participant HA as Handy A
    participant BA as Heltec A
    participant BB as Heltec B
    participant HB as Handy B
    actor B as Person B
    A->>HA: Taste halten und sprechen
    HA->>HA: Sprache in Text (offline)
    opt „Erst prüfen“ ist an
        A->>HA: Text korrigieren, „Senden“ tippen
    end
    HA->>BA: Text per Bluetooth
    Note over HA: Status „gesendet“
    BA->>BB: Text per LoRa
    BB-->>BA: Bestätigung per LoRa
    BA-->>HA: Bestätigung per Bluetooth
    Note over HA: Status „zugestellt“
    BB->>HB: Text per Bluetooth
    alt „Vorlesen“ ist an
        HB->>B: Text wird vorgelesen
    else „Vorlesen“ ist aus
        HB->>B: nur Text
    end
```

## Hardware

| | |
|---|---|
| Boards | 2 × Heltec WiFi LoRa 32 mit OLED, ESP32-D0WDQ6, 4 MB Flash, 433 MHz |
| Handys | Android 8 oder neuer mit Bluetooth LE, Version 0.2 getestet mit Android 13 und 17 |

Andere Boards mit aktueller Meshtastic-Firmware sollten auch gehen, getestet ist das nicht.

**Immer eine passende Antenne anschließen, bevor das Board sendet.** Region und Sendezeit-Limits müssen zum Land passen, hier `EU_433`.

## Boards vorbereiten

Für neuere Boards genügt der [Meshtastic Web Flasher](https://flasher.meshtastic.org). Für die alten Heltec V1/V2 gibt es keine fertigen Dateien mehr, der Quellcode enthält sie aber noch. Verwendet wurde Version 2.7.26.

1. Vorhandene Firmware sichern:
   ```
   esptool --port COM3 --baud 460800 read-flash 0 0x400000 backup.bin
   ```
   Die Sicherung kann Schlüssel und WLAN-Zugangsdaten enthalten, also nicht veröffentlichen.
2. Firmware mit [PlatformIO](https://platformio.org) bauen:
   ```
   git clone --depth 1 --branch v2.7.26.54e0d8d --recurse-submodules https://github.com/meshtastic/firmware.git
   cd firmware
   pio run -e heltec-v2_0
   pio run -e heltec-v2_0 -t buildfs
   ```
   Unter Windows einen kurzen Pfad verwenden, auch für `PLATFORMIO_CORE_DIR`. Sonst bricht der Compiler mit `CreateProcess: No such file or directory` ab.
3. Nur bei Boards mit 4 MB Flash (zeigt `esptool flash-id`): Größenangabe anpassen.
   ```
   python tools/patch_flash_size.py firmware-heltec-v2_0-VERSION.factory.bin firmware-4MB.factory.bin
   ```
4. Flashen. **Das löscht das Board samt Einstellungen.** `mt-esp32-ota.bin` liegt im `firmware-esp32`-Archiv des Meshtastic-Releases.
   ```
   esptool --port COM3 --baud 230400 write-flash --erase-all 0x0 firmware-4MB.factory.bin 0x260000 mt-esp32-ota.bin 0x300000 littlefs-heltec-v2_0-VERSION.bin
   ```
5. In der Meshtastic-App auf beiden Boards dieselbe Region und Funkeinstellung wählen und GPS auf „nicht vorhanden“ stellen.

## App bauen und benutzen

Voraussetzungen: JDK 17 und Android-SDK (Plattform 34), Pfad in `android/local.properties` oder `ANDROID_HOME`. Der erste Build lädt das deutsche Vosk-Modell (ca. 44 MB) und prüft seine Prüfsumme.

```
cd android
./gradlew testDebugUnitTest assembleDebug
```

Die APK liegt danach in `android/app/build/outputs/apk/debug/`.

1. Die Meshtastic-App trennen und beenden. Ein Board kann nur mit einer App verbunden sein.
2. LoRa Funk öffnen, Berechtigungen erteilen, Board wählen. Die PIN steht auf dem OLED.
3. Das andere Board als Empfänger wählen, dann Taste halten und sprechen.

Fürs Vorlesen muss eine deutsche Offline-Stimme installiert sein (Einstellungen > Text-in-Sprache).

| Status | Bedeutung |
|---|---|
| wartet | Board noch nicht verbunden oder noch in der Warteschlange |
| gesendet | ans Board übergeben, Bestätigung steht aus |
| empfangen | mindestens ein anderes Board hat die Nachricht weitergegeben |
| zugestellt | das Zielboard hat bestätigt |
| Zustellung unklar | Bluetooth brach nach dem Senden ab |

## Verschlüsselung

Um die Verschlüsselung kümmert sich Meshtastic auf den Boards. Es kommt darauf an, wer als Empfänger gewählt ist:

| Empfänger | Verschlüsselung | Wer kann mitlesen? |
|---|---|---|
| **Einzelnes Board** | mit dem Schlüsselpaar der Boards (Curve25519, AES-CCM) | nur das Zielboard, andere Boards leiten nur weiter |
| **An alle** | mit dem Schlüssel des Hauptkanals | jeder mit diesem Schlüssel; der Standardschlüssel ist öffentlich bekannt |

- Neu installiert steht der Empfänger auf „An alle“. Für private Nachrichten das andere Board auswählen.
- Direktnachrichten gehen nie ersatzweise mit dem Kanalschlüssel raus: Kennt das Board den Schlüssel des Ziels nicht, sendet es nicht. Das gilt für die Firmware 2.7.26 ohne Amateurfunk-Modus.
- Sichtbar bleiben Absender- und Zielnummer sowie Zeitpunkt und Länge einer Nachricht.
- Der Schutz gilt für die Funkstrecke von Board zu Board. Auf den Handys und den Boards liegt der Text im Klartext vor.

## Grenzen

- **Kein Echtzeitgespräch:** Erkennung, Funk und Vorlesen brauchen zusammen einige Sekunden.
- **Höchstens 200 Byte pro Paket** (Umlaute zählen doppelt), Pakete im Abstand von 2,5 s.
- **„An alle“ ist mit dem Standardschlüssel nicht privat,** siehe [Verschlüsselung](#verschlüsselung).
- Der Nachrichtenverlauf wird nicht gespeichert.
- Oberfläche und Erkennung gibt es nur auf Deutsch.

## Aufbau

| Pfad | Inhalt |
|---|---|
| `android/` | App (Kotlin, ohne AndroidX) |
| `…/MeshProtocol.kt` | Meshtastic-Nachrichten lesen und schreiben, Text aufteilen |
| `…/MeshBle.kt` | Bluetooth-Verbindung zum Board |
| `…/LinkService.kt` | Hintergrunddienst: Verbindung, Versand, Vorlesen |
| `…/Dictation.kt` | Wahl zwischen Android-Erkennung und Vosk |
| `tools/patch_flash_size.py` | Firmware auf 4 MB Flash umstellen |
| `DEVLOG.md` | Verlauf, Probleme und Entscheidungen |

## Fremde Bestandteile

Meshtastic-Firmware (GPL-3.0) sowie Vosk und das deutsche Modell (Apache-2.0) sind nicht im Repo enthalten, sondern werden getrennt geladen. Dieses Projekt gehört nicht zu Meshtastic und wird von dort nicht unterstützt.

## Lizenz

MIT, siehe [LICENSE](LICENSE). Die fremden Bestandteile behalten ihre eigenen Lizenzen.
