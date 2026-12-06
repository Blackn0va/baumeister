#!/bin/bash
# Richtet das Server-Dashboard auf einem Linux-Server ein oder aktualisiert es – als root.
#
# WOZU (2026-12-06):
# Ein Dashboard im Browser, um den Server (Dienste, Journal, Updates, Neustart) und den Minecraft-Server (Start/Stopp
# mit Ansage, Spieler, Konsole, Sicherungen) zu verwalten, ohne SSH. Dieses Skript legt Benutzer, Zertifikat, Units
# und Zugang an und bricht ab, statt Vorhandenes zu überschreiben: Geheimnisse und Zugang bleiben bei einem zweiten
# Lauf erhalten, nur JAR, Helfer und Units werden ersetzt.
#
# Aufruf (im Ordner mit baumeister-dashboard.jar und deploy/):
#   sudo bash einrichten.sh --minecraft /srv/minecraft             # RCON in server.properties mit einrichten
#   sudo bash einrichten.sh --minecraft /srv/minecraft --probelauf # nur zeigen, was passieren würde
#   sudo bash einrichten.sh                                        # ohne RCON (Konsole und Ansagen aus)
#
# Ergebnis: https://<server>:8443/ im Heimnetz. Das erste Passwort steht in /root/baumeister-dashboard-erstpasswort
# (0600) – nach der ersten Anmeldung unter „Konto“ ändern und die Datei löschen.
# Exitcodes: 0 fertig · 1 Fehler (bis zum genannten Schritt ausgeführt).
#
# FALLE: Das Skript fasst die Firewall NICHT an. Port 8443 nur im Heimnetz freigeben, nie im Router.
# FALLE: RCON wirkt erst nach einem Neustart des Minecraft-Servers. Das Skript startet ihn nicht selbst neu.
set -euo pipefail
umask 077

HERE=$(cd "$(dirname "$0")" && pwd)
JAVA=/opt/temurin-25-jre/bin/java
MC=""
DRY=0
while [ $# -gt 0 ]; do
    case "$1" in
        --java) JAVA=${2:-}; shift 2 ;;
        --minecraft) MC=${2:-}; shift 2 ;;
        --probelauf) DRY=1; shift ;;
        -h|--hilfe) sed -n '2,22p' "$0"; exit 0 ;;
        *) echo "einrichten.sh | FEHLER | unbekannter Schalter: $1" >&2; exit 1 ;;
    esac
done

step() { echo "==> $*"; }
fail() { echo "einrichten.sh | FEHLER | $*" >&2; exit 1; }
run() {
    if [ "$DRY" = 1 ]; then
        echo "    (probelauf) $*"
    else
        "$@"
    fi
}
# Zufallsgeheimnis aus /dev/urandom, nur [A-Za-z0-9] (passt in server.properties ohne Escapes).
# FALLE (gemessen 2026-12-06 auf dev01): „tr -dc … < /dev/urandom | head -c 32“ endet mit SIGPIPE für tr, und unter
# pipefail bricht das Skript dann OHNE Meldung ab. Deshalb erst 512 feste Bytes lesen (≈ 124 passende Zeichen) und
# in der Shell kürzen; zu wenig Zeichen ist ein Fehler statt eines kurzen Geheimnisses.
zufall() {
    local s
    s=$(head -c 512 /dev/urandom | LC_ALL=C tr -dc 'A-Za-z0-9')
    [ "${#s}" -ge "$1" ] || fail "zu wenig Zufallszeichen"
    printf '%s' "${s:0:$1}"
}

[ "$(id -u)" -eq 0 ] || fail "nur als root"
for f in baumeister-dashboard.jar deploy/baumeister-dashboard.service deploy/baumeister-dashboard-helfer \
         deploy/baumeister-dashboard-helfer.socket deploy/baumeister-dashboard-helfer@.service \
         deploy/dashboard.properties.beispiel; do
    [ -f "$HERE/$f" ] || fail "$f fehlt neben einrichten.sh"
done
[ -x "$JAVA" ] || fail "Java fehlt: $JAVA (mit --java <pfad> angeben und die Unit anpassen)"
command -v keytool >/dev/null || [ -x "$(dirname "$JAVA")/keytool" ] || fail "keytool fehlt"
KEYTOOL=$(command -v keytool || echo "$(dirname "$JAVA")/keytool")
[ -x "$(dirname "$JAVA")/keytool" ] && KEYTOOL="$(dirname "$JAVA")/keytool"

step "Benutzer baumeister-dashboard"
if ! id baumeister-dashboard >/dev/null 2>&1; then
    run useradd --system --home-dir /nonexistent --no-create-home --shell /usr/sbin/nologin baumeister-dashboard
fi

step "Programm, Helfer und Units"
run install -d -m 0755 /opt/baumeister-dashboard /usr/local/libexec
run install -m 0644 "$HERE/baumeister-dashboard.jar" /opt/baumeister-dashboard/baumeister-dashboard.jar
run install -m 0755 "$HERE/deploy/baumeister-dashboard-helfer" /usr/local/libexec/baumeister-dashboard-helfer
for u in baumeister-dashboard.service baumeister-dashboard-helfer.socket baumeister-dashboard-helfer@.service; do
    run install -m 0644 "$HERE/deploy/$u" "/etc/systemd/system/$u"
done

step "Konfiguration und Geheimnisse in /etc/baumeister-dashboard"
# 0755/0644: Der Dienst liest dashboard.properties selbst (keine Geheimnisse darin). Die Geheimnisse bleiben 0600
# root und kommen nur per LoadCredential zum Dienst. FALLE (2026-12-06): Mit 0700 startete der Dienst nie
# (Exit 78, AccessDeniedException).
run install -d -m 0755 /etc/baumeister-dashboard
if [ ! -f /etc/baumeister-dashboard/dashboard.properties ]; then
    run install -m 0644 "$HERE/deploy/dashboard.properties.beispiel" /etc/baumeister-dashboard/dashboard.properties
    if [ -z "$MC" ]; then
        # Ohne Minecraft-Ordner kein RCON: Schlüssel leer lassen, sonst scheitert der Start am fehlenden Geheimnis.
        run sed -i 's/^rcon\.passwort=.*/rcon.passwort=/' /etc/baumeister-dashboard/dashboard.properties
    else
        run sed -i "s#^minecraft\.ordner=.*#minecraft.ordner=$MC#" /etc/baumeister-dashboard/dashboard.properties
    fi
fi
if [ ! -f /etc/baumeister-dashboard/dashboard.p12 ]; then
    # Selbst signiert, 10 Jahre, auf alle Adressen des Rechners ausgestellt. Der Browser warnt beim ersten Besuch;
    # einmal bestätigen (oder das Zertifikat importieren). Fingerabdruck steht am Ende der Ausgabe.
    SAN="dns:localhost,ip:127.0.0.1,dns:$(hostname)"
    for a in $(hostname -I); do
        case "$a" in fe80:*) ;; *) SAN="$SAN,ip:$a" ;; esac
    done
    if [ "$DRY" = 1 ]; then
        echo "    (probelauf) keytool -genkeypair … -ext SAN=$SAN"
    else
        zufall 32 > /etc/baumeister-dashboard/dashboard.pass
        "$KEYTOOL" -genkeypair -alias dashboard -keyalg EC -groupname secp256r1 -sigalg SHA256withECDSA \
            -validity 3650 -dname "CN=$(hostname) Dashboard" -ext "SAN=$SAN" \
            -keystore /etc/baumeister-dashboard/dashboard.p12 -storetype PKCS12 \
            -storepass:file /etc/baumeister-dashboard/dashboard.pass -keypass:file /etc/baumeister-dashboard/dashboard.pass \
            >/dev/null 2>&1 || fail "keytool konnte das Zertifikat nicht erzeugen"
        chmod 0600 /etc/baumeister-dashboard/dashboard.p12 /etc/baumeister-dashboard/dashboard.pass
    fi
fi
if [ ! -f /etc/baumeister-dashboard/rcon.pass ]; then
    if [ "$DRY" = 1 ]; then
        echo "    (probelauf) rcon.pass mit 32 Zufallszeichen"
    else
        zufall 32 > /etc/baumeister-dashboard/rcon.pass
        chmod 0600 /etc/baumeister-dashboard/rcon.pass
    fi
fi

if [ ! -f /etc/baumeister-dashboard/claude.token ]; then
    # Zugangszeichen zwischen Dashboard und Claude-Anbindung (2026-12-06). Beide Dienste bekommen es per
    # LoadCredential; es öffnet nur die Anbindung auf 127.0.0.1, nicht die Claude API selbst.
    if [ "$DRY" = 1 ]; then
        echo "    (probelauf) claude.token mit 48 Zufallszeichen"
    else
        zufall 48 > /etc/baumeister-dashboard/claude.token
        chmod 0600 /etc/baumeister-dashboard/claude.token
    fi
fi
if ! grep -q '^claude\.zugang=' /etc/baumeister-dashboard/dashboard.properties 2>/dev/null; then
    # Ältere Einrichtung ohne die Schlüssel: anhängen statt die Datei zu ersetzen.
    if [ "$DRY" = 1 ]; then
        echo "    (probelauf) claude.adresse, claude.zugang, relay.lokal an dashboard.properties anhängen"
    else
        {
            echo "claude.adresse=http://127.0.0.1:18090"
            echo "claude.zugang=credential:claude.token"
            echo "relay.lokal=http://127.0.0.1:18080"
        } >> /etc/baumeister-dashboard/dashboard.properties
    fi
fi

if [ -n "$MC" ]; then
    step "RCON in $MC/server.properties (nur 127.0.0.1 über die Firewall; wirkt nach dem nächsten Neustart)"
    P="$MC/server.properties"
    [ -f "$P" ] || fail "$P fehlt"
    if [ "$DRY" = 1 ]; then
        echo "    (probelauf) enable-rcon=true, rcon.port=25575, rcon.password=<rcon.pass>, broadcast-rcon-to-ops=false"
    else
        cp -p "$P" "$P.vor-dashboard-$(date +%Y%m%d-%H%M%S)"
        PW=$(cat /etc/baumeister-dashboard/rcon.pass)
        setze() {
            if grep -q "^$1=" "$P"; then
                sed -i "s#^$1=.*#$1=$2#" "$P"
            else
                echo "$1=$2" >> "$P"
            fi
        }
        setze enable-rcon true
        setze rcon.port 25575
        setze rcon.password "$PW"
        # Sonst sähen Operatoren im Chat jede Abfrage des Dashboards (list, tps alle paar Sekunden).
        setze broadcast-rcon-to-ops false
    fi
fi

step "Zugang"
run install -d -m 0700 -o baumeister-dashboard -g baumeister-dashboard /var/lib/baumeister-dashboard
if [ ! -s /var/lib/baumeister-dashboard/zugang ]; then
    if [ "$DRY" = 1 ]; then
        echo "    (probelauf) Erstpasswort nach /root/baumeister-dashboard-erstpasswort, Hash nach /var/lib/…/zugang"
    else
        ERST=$(zufall 20)
        printf '%s\n' "$ERST" > /root/baumeister-dashboard-erstpasswort
        chmod 0600 /root/baumeister-dashboard-erstpasswort
        printf '%s\n' "$ERST" | "$JAVA" -jar /opt/baumeister-dashboard/baumeister-dashboard.jar --passwort-hash \
            > /var/lib/baumeister-dashboard/zugang || fail "Hash des Erstpassworts gescheitert"
        chown baumeister-dashboard:baumeister-dashboard /var/lib/baumeister-dashboard/zugang
        chmod 0600 /var/lib/baumeister-dashboard/zugang
        unset ERST
    fi
fi

step "Dienste starten"
run systemctl daemon-reload
run systemctl enable --now baumeister-dashboard-helfer.socket
run systemctl enable baumeister-dashboard.service
run systemctl restart baumeister-dashboard.service

if [ "$DRY" = 0 ]; then
    echo
    echo "Fertig. Im Heimnetz: https://$(hostname -I | awk '{print $1}'):8443/"
    echo "Zertifikat (SHA-256, beim ersten Besuch vergleichen):"
    "$KEYTOOL" -list -keystore /etc/baumeister-dashboard/dashboard.p12 -storetype PKCS12 \
        -storepass:file /etc/baumeister-dashboard/dashboard.pass -alias dashboard 2>/dev/null | grep -i 'SHA-256' || true
    [ -f /root/baumeister-dashboard-erstpasswort ] && echo "Erstpasswort: /root/baumeister-dashboard-erstpasswort"
fi
