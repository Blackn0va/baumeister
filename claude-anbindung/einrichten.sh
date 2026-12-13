#!/bin/bash
# Richtet die Claude-Anbindung des Server-Dashboards ein oder aktualisiert sie – als root, NACH dem Dashboard.
#
# WOZU (2026-12-06): Das Dashboard soll die Claude API nutzen (Monatsguthaben 100 €), ohne selbst den Schlüssel oder
# das SDK zu halten. Dieser Dienst lauscht nur auf 127.0.0.1:18090, prüft jede Anfrage gegen das Monatsbudget und
# kennt als Einziger den API-Schlüssel.
#
# Aufruf (im Ordner mit baumeister-claude.jar, lib/ und deploy/):
#   sudo bash einrichten.sh
# Den API-Schlüssel hinterlegst du danach selbst: im Dashboard unter „KI → API-Schlüssel“ (geht über den Helfer)
# oder auf dem Server: read -rs K; printf '%s' "$K" > /etc/baumeister-claude/api.key; systemctl restart baumeister-claude
# Exitcodes: 0 fertig · 1 Fehler.
set -euo pipefail
umask 077

HERE=$(cd "$(dirname "$0")" && pwd)
fail() { echo "einrichten.sh | FEHLER | $*" >&2; exit 1; }
step() { echo "==> $*"; }

[ "$(id -u)" -eq 0 ] || fail "nur als root"
for f in baumeister-claude.jar deploy/baumeister-claude.service deploy/claude.properties.beispiel; do
    [ -f "$HERE/$f" ] || fail "$f fehlt"
done
[ -d "$HERE/lib" ] || fail "lib/ fehlt (Abhängigkeiten aus target/lib)"
[ -f /etc/baumeister-dashboard/claude.token ] || fail "Dashboard zuerst einrichten (claude.token fehlt)"

step "Benutzer baumeister-claude"
id baumeister-claude >/dev/null 2>&1 || useradd --system --home-dir /nonexistent --no-create-home \
    --shell /usr/sbin/nologin baumeister-claude

step "Programm"
install -d -m 0755 /opt/baumeister-claude /opt/baumeister-claude/lib
install -m 0644 "$HERE/baumeister-claude.jar" /opt/baumeister-claude/baumeister-claude.jar
# lib/ ersetzen statt ergänzen: alte SDK-Fassungen sollen nicht im Klassenpfad liegen bleiben.
find /opt/baumeister-claude/lib -maxdepth 1 -name '*.jar' -delete
install -m 0644 "$HERE"/lib/*.jar /opt/baumeister-claude/lib/
install -m 0644 "$HERE/deploy/baumeister-claude.service" /etc/systemd/system/baumeister-claude.service

step "Konfiguration"
install -d -m 0755 /etc/baumeister-claude
[ -f /etc/baumeister-claude/claude.properties ] || install -m 0644 "$HERE/deploy/claude.properties.beispiel" \
    /etc/baumeister-claude/claude.properties
[ -f /etc/baumeister-claude/api.key ] || install -m 0600 /dev/null /etc/baumeister-claude/api.key
# GitHub-Zeichen für den Ausbau (2026-12-13): leer anlegen – LoadCredential braucht die Datei, leer = Ausbau aus.
[ -f /etc/baumeister-claude/github.token ] || install -m 0600 /dev/null /etc/baumeister-claude/github.token
# Zeichen fürs Baumeister-Plugin (nur Baupläne, 2026-12-08): 48 Zufallszeichen. Seit 2026-12-09 läuft Minecraft als
# Benutzer minecraft – deshalb 0640 root:minecraft (vorher 0600 root, als der Server noch root war).
if [ ! -s /etc/baumeister-claude/plugin.token ]; then
    head -c 512 /dev/urandom | LC_ALL=C tr -dc 'A-Za-z0-9' | head -c 48 > /etc/baumeister-claude/plugin.token
fi
if getent group minecraft >/dev/null; then
    chgrp minecraft /etc/baumeister-claude/plugin.token && chmod 0640 /etc/baumeister-claude/plugin.token
else
    chmod 0600 /etc/baumeister-claude/plugin.token
fi

step "Dienst starten"
systemctl daemon-reload
systemctl enable baumeister-claude.service
systemctl restart baumeister-claude.service
echo "Fertig. Schlüssel: im Dashboard unter KI hinterlegen."
