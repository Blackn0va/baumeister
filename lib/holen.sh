#!/usr/bin/env bash
# Holt die Server-APIs zum Kompilieren nach lib/ und prüft jede Datei gegen ihren SHA-256-Pin.
#
# WOZU (2026-12-13): Die JARs stehen nicht im Repo (fremde Lizenzen, lib/README.md). Ohne sie baut das Plugin nur auf
# einem Rechner, auf dem jemand sie von Hand hingelegt hat – GitHub Actions konnte es deshalb nicht prüfen, und
# Ausbau-PRs liefen am Plugin vorbei. Gemessen am 2026-12-13: alle zehn Dateien sind aus öffentlichen Quellen
# byte-gleich mit dem belegten Stand in lib/README.md zu haben (Spigot-API als zeitgestempelter Snapshot, WorldEdit
# und CoreProtect als die Plugin-Dateien von Modrinth, der Rest aus Maven Central bzw. maxhenkel.de).
#
# FALLE: Eine vorhandene Datei mit falschem Hash wird NICHT überschrieben, sondern ist ein Fehler. Wer lokal bewusst
# gegen einen anderen Stand baut, soll das merken, statt ihn still ersetzt zu bekommen.
# Wer einen Pin ändert, ändert auch die Tabelle in lib/README.md – beide beschreiben denselben belegten Stand.
#
# Aufruf: bash lib/holen.sh   (Exitcode 0 = alles da und geprüft, 1 = Download- oder Hashfehler)
set -euo pipefail

ZIEL="$(cd "$(dirname "$0")" && pwd)"
# repo.maven.apache.org statt repo1.maven.org: Am 2026-12-13 antwortete repo1 dem GitHub-Runner auf sechs Dateien in
# Folge mit 429 (Lauf 49130555082), während Maven selbst über repo.maven.apache.org im selben Lauf durchkam.
MAVEN=https://repo.maven.apache.org/maven2
SPIGOT=https://hub.spigotmc.org/nexus/content/repositories/snapshots/org/spigotmc/spigot-api/1.21.11-R0.2-SNAPSHOT

# Datei | SHA-256 | Quelle
PINS="
spigot-api-1.21.11-R0.2-SNAPSHOT.jar|0ae533c5a93a5ddb5478b992a478e594d9068fd3fdaaf640a771d754007fb3ac|$SPIGOT/spigot-api-1.21.11-R0.2-20260324.161329-13.jar
gson-2.13.2.jar|dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0|$MAVEN/com/google/code/gson/gson/2.13.2/gson-2.13.2.jar
guava-33.5.0-jre.jar|1e301f0c52ac248b0b14fdc3d12283c77252d4d6f48521d572e7d8c4c2cc4ac7|$MAVEN/com/google/guava/guava/33.5.0-jre/guava-33.5.0-jre.jar
bungeecord-chat-1.21-R0.4.jar|3bade7edb09149aff360836012b5e8b469416bed8edd4f63bda2cdcce3d450ca|$MAVEN/net/md-5/bungeecord-chat/1.21-R0.4/bungeecord-chat-1.21-R0.4.jar
joml-1.10.8.jar|bf19510145178df82cd3bd37edd514c13f411531ec5545299fd3abcbc98fe7c2|$MAVEN/org/joml/joml/1.10.8/joml-1.10.8.jar
snakeyaml-2.2.jar|1467931448a0817696ae2805b7b8b20bfb082652bf9c4efaed528930dc49389b|$MAVEN/org/yaml/snakeyaml/2.2/snakeyaml-2.2.jar
commons-lang3-3.19.0.jar|32733ab4bc90b45b63eb72677d886961003fd4ed113e07b1028f9877cb2ac735|$MAVEN/org/apache/commons/commons-lang3/3.19.0/commons-lang3-3.19.0.jar
worldedit-bukkit-7.4.1.jar|8e676deb70f33e12881a02ab5b295bcd706a2a689dcd79fc1f0b405cb2755dfd|https://cdn.modrinth.com/data/1u6JkXh5/versions/JUWRHdru/worldedit-bukkit-7.4.1.jar
CoreProtect-CE-24.1.jar|a2acef7c06ef201355cef07d591a6055dfed358ad768faaaaaf4e276865ecc97|https://cdn.modrinth.com/data/Lu3KuzdV/versions/3sehX6Sg/CoreProtect-CE-24.1.jar
voicechat-api-2.6.0.jar|4e7f7a9c8e318a7ce6aea12bac030975d14db7a298fdd1511d61d66c6e634c43|https://maven.maxhenkel.de/repository/public/de/maxhenkel/voicechat/voicechat-api/2.6.0/voicechat-api-2.6.0.jar
"

hash_of() { sha256sum "$1" | cut -d' ' -f1; }

fehler=0
while IFS='|' read -r datei soll quelle; do
    [ -z "$datei" ] && continue
    pfad="$ZIEL/$datei"
    if [ -f "$pfad" ]; then
        ist="$(hash_of "$pfad")"
        if [ "$ist" = "$soll" ]; then
            echo "da     $datei"
        else
            echo "FALSCH $datei: vorhanden mit $ist, erwartet $soll – nicht überschrieben" >&2
            fehler=1
        fi
        continue
    fi
    tmp="$pfad.teil"
    # Nur https, Umleitungen nur zu https. --retry wartet bei 429/503 so lange, wie Retry-After verlangt (ohne
    # --retry-delay, das diese Angabe überstimmen würde).
    if ! curl -fsSL --proto '=https' --proto-redir '=https' --max-redirs 3 --retry 5 --retry-max-time 120 -o "$tmp" "$quelle"; then
        echo "FEHLT  $datei: Download von $quelle fehlgeschlagen" >&2
        rm -f "$tmp"
        fehler=1
        continue
    fi
    ist="$(hash_of "$tmp")"
    if [ "$ist" != "$soll" ]; then
        echo "FALSCH $datei: geladen mit $ist, erwartet $soll – verworfen" >&2
        rm -f "$tmp"
        fehler=1
        continue
    fi
    mv "$tmp" "$pfad"
    echo "geholt $datei"
done <<< "$PINS"

exit "$fehler"
