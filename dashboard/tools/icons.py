"""PNG-Icons der Web-App (2026-12-09) aus der Optik von favicon.svg, ohne Pillow (zlib + struct).

Aufruf (aus dashboard/): python -I tools/icons.py
Schreibt src/main/resources/web/icon-192.png, icon-512.png (abgerundet, „any“) und icon-maskable.png (Vollfläche,
Inhalt im sicheren Kreis von 80 %, für Android-Startbildschirme, die selbst zuschneiden).
Warum PNG: Chrome verlangt für die Installation Icons in 192 und 512 px; ein SVG allein reicht nicht überall.
"""
import struct
import zlib
from pathlib import Path

BG = (0x1b, 0x1a, 0x24)
LILA = (0x8b, 0x5c, 0xf6)
GRÜN = (0x4a, 0xde, 0x80)


def inside_round(x, y, x0, y0, w, h, r):
    """Liegt (x, y) im Rechteck mit abgerundeten Ecken?"""
    if not (x0 <= x < x0 + w and y0 <= y < y0 + h):
        return False
    cx = min(max(x, x0 + r), x0 + w - r)
    cy = min(max(y, y0 + r), y0 + h - r)
    return (x - cx) ** 2 + (y - cy) ** 2 <= r * r


def render(size, maskable):
    # Entwurf im 32er-Raster wie favicon.svg; maskable: Kacheln auf 80 % verkleinert, Hintergrund vollflächig.
    s = size / 32.0
    scale = 0.8 if maskable else 1.0
    off = size * (1 - scale) / 2
    tiles = [(6, 6, LILA), (17, 6, GRÜN), (6, 17, GRÜN), (17, 17, LILA)]
    rows = []
    for y in range(size):
        row = bytearray([0])  # Filter „keiner“
        for x in range(size):
            px = (x + 0.5)
            py = (y + 0.5)
            if maskable:
                color, alpha = BG, 255
            else:
                alpha = 255 if inside_round(px, py, 0, 0, size, size, 6 * s) else 0
                color = BG
            for tx, ty, c in tiles:
                x0 = off + tx * s * scale
                y0 = off + ty * s * scale
                if inside_round(px, py, x0, y0, 9 * s * scale, 9 * s * scale, 1.5 * s * scale):
                    color, alpha = c, 255
                    break
            row += bytes(color) + bytes([alpha])
        rows.append(bytes(row))
    raw = b"".join(rows)

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xffffffff)

    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))


out = Path("src/main/resources/web")
(out / "icon-192.png").write_bytes(render(192, False))
(out / "icon-512.png").write_bytes(render(512, False))
(out / "icon-maskable.png").write_bytes(render(512, True))
print("ok")
