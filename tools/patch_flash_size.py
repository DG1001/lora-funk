#!/usr/bin/env python3
"""Stellt eine ESP32-Firmware (*.factory.bin) von 8 MB auf 4 MB Flash um.

Die Meshtastic-Variante heltec-v2_0 ist für 8 MB gebaut und startet auf 4-MB-Boards nicht
("Detected size(4096k) smaller than the size in the binary image header(8192k)").
Geändert werden nur die Größenangabe in Bootloader und App und die zugehörigen SHA256-Summen.

Aufruf: python patch_flash_size.py eingabe.factory.bin ausgabe.factory.bin
"""
import hashlib
import struct
import sys

IMAGES = {"Bootloader": 0x1000, "App": 0x10000}
SIZE_4MB, SIZE_8MB = 0x2, 0x3


def image_end(data, start):
    """Ende des Images ohne den angehängten SHA256."""
    if data[start] != 0xE9:
        sys.exit(f"Kein ESP32-Image bei {start:#x}")
    if data[start + 23] != 1:
        sys.exit(f"Image bei {start:#x} hat keinen SHA256")
    pos = start + 24
    for _ in range(data[start + 1]):
        pos += 8 + struct.unpack_from("<I", data, pos + 4)[0]
    return start + ((pos - start) // 16 + 1) * 16


def patch(data):
    for name, start in IMAGES.items():
        end = image_end(data, start)
        if hashlib.sha256(data[start:end]).digest() != bytes(data[end:end + 32]):
            sys.exit(f"{name}: Prüfsumme der Eingabe stimmt nicht")
        if data[start + 3] >> 4 != SIZE_8MB:
            sys.exit(f"{name}: ist nicht auf 8 MB eingestellt")
        data[start + 3] = SIZE_4MB << 4 | data[start + 3] & 0x0F
        data[end:end + 32] = hashlib.sha256(data[start:end]).digest()
        print(f"{name}: 8 MB -> 4 MB")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    with open(sys.argv[1], "rb") as f:
        firmware = bytearray(f.read())
    patch(firmware)
    with open(sys.argv[2], "wb") as f:
        f.write(firmware)
