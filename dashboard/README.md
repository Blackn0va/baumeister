# Server-Dashboard

**Den Linux-Server und den Minecraft-Server im Browser verwalten – nur im Heimnetz, ohne SSH.**

Ein kleiner Java-Dienst (nur JDK, keine Bibliothek) mit Weboberfläche auf `https://<server>:8443/`.

## Was es kann

| Bereich | Inhalt |
|---|---|
| Übersicht | CPU und RAM mit Verlauf (30 min), Last, Platten, Temperatur, Netz, Laufzeit, Dienste, Relay, Minecraft-Status mit Spielern und TPS |
| Minecraft | Start; Neustart und Stopp mit Vorlauf und Ansage im Spiel (10/5/2/1 min, 30/10/5–1 s), abbrechbar; Spieler kicken, bannen, Operator, Whitelist; Nachricht an alle; Sicherungen ansehen und sofort sichern |
| Konsole | `logs/latest.log` live mit Filter, Befehle über RCON mit Verlauf (↑/↓) |
| Server | Dienste mit Zustand, Speicher und Neustarts; Journal je Dienst; Updates (`apt-get update`/`upgrade` im Hintergrund, mit Protokoll); Neustart des ganzen Servers mit Vorlauf und Ansage |
| Konto | Passwort ändern (beendet alle anderen Anmeldungen) |

## Aufbau und Sicherheit

```
Browser ──TLS──▶ baumeister-dashboard (Benutzer ohne Rechte, systemd-gehärtet)
                   ├─ liest /proc, /sys, latest.log, Journal, systemctl show, apt list
                   ├─ RCON → 127.0.0.1:25575 (eine stehende Verbindung)
                   └─ Unix-Socket ──▶ baumeister-dashboard-helfer (root, je Anfrage, feste Aktionsliste)
```

- **Nur im Heimnetz.** Die Firewall gibt 8443 nur fürs LAN frei; nie im Router freigeben.
- **Ein Zugang**, Passwort als PBKDF2-SHA256 (600 000 Runden). Nach 5 Fehlversuchen je Adresse wachsende Sperre
  (30 s … 1 h), nach 50 Fehlversuchen aus allen Adressen in 10 min eine Gesamtsperre von 10 min.
- **Sitzung** als Cookie `__Host-bmd` (Secure, HttpOnly, SameSite=Strict), 30 min Leerlauf, höchstens 12 h.
- **Jede Änderung** braucht POST als Formular, das CSRF-Zeichen der Sitzung und dieselbe Herkunft (Origin).
- **CSP ohne Inline-Skript**; alle Serverdaten gehen per `textContent` in die Seite.
- **root nur über den Helfer:** Er kennt genau diese Zeilen und lehnt alles andere ab (Exit 2):
  `dienst start|stop|restart minecraft`, `dienst restart baumeister-relay`, `dienst start minecraft-backup`,
  `sicherungen`, `pakete aktualisieren|einspielen`, `rechner neustart`.
- RCON lauscht zwar auf allen Adressen (Minecraft kennt keine eigene RCON-Adresse), die Firewall lässt 25575 aber
  nicht herein. Das Passwort hat 32 Zufallszeichen und liegt nur in `server.properties` und als Credential beim Dienst.

## Einrichten

```bash
mvn -f dashboard/pom.xml package
# auf den Server: baumeister-dashboard.jar, einrichten.sh und deploy/ in einen Ordner, dann als root:
bash einrichten.sh --minecraft /srv/minecraft
```

Das Skript legt Benutzer, selbst signiertes Zertifikat (EC P-256, 10 Jahre, auf alle Adressen des Rechners), Units,
RCON-Passwort und den Zugang an. Ein zweiter Lauf ersetzt nur Programm, Helfer und Units; Geheimnisse und Passwort
bleiben. Danach:

1. Firewall: TCP 8443 nur aus dem Heimnetz erlauben.
2. Minecraft einmal neu starten, damit RCON aktiv wird.
3. `https://<server>:8443/` öffnen, die Zertifikatswarnung einmal bestätigen (Fingerabdruck steht am Ende der
   Skriptausgabe), mit dem Passwort aus `/root/baumeister-dashboard-erstpasswort` anmelden, unter **Konto** ein
   eigenes setzen und die Datei löschen.

**Rückweg:** `systemctl disable --now baumeister-dashboard baumeister-dashboard-helfer.socket`, dann
`/etc/systemd/system/baumeister-dashboard*`, `/opt/baumeister-dashboard`, `/etc/baumeister-dashboard`,
`/var/lib/baumeister-dashboard` und `/usr/local/libexec/baumeister-dashboard-helfer` entfernen, in
`server.properties` `enable-rcon=false` (die Sicherung `server.properties.vor-dashboard-*` liegt daneben).

## Passwort vergessen

```bash
printf '%s\n' 'neues-langes-passwort' | /opt/temurin-25-jre/bin/java -jar /opt/baumeister-dashboard/baumeister-dashboard.jar --passwort-hash \
  > /var/lib/baumeister-dashboard/zugang
```

## Entwicklung

```bash
mvn -f dashboard/pom.xml test     # 34 Tests, darunter HTTP Ende zu Ende und der Helfer im Probelauf (bash nötig)
```

Lokal ansehen: `dashboard.properties` mit `adresse=127.0.0.1`, `tls=nein`, `zugang=<datei>`, dann
`java -jar target/baumeister-dashboard.jar --konfig dashboard.properties` und `http://127.0.0.1:8443/`.
Unter Windows fehlen `/proc`, `systemctl` und der Helfer – die Seite zeigt dann „–“ und Fehlermeldungen.

## Stand

- ✅ Auf dem eigenen Server (Debian 13, Paper 26.2) eingerichtet und live geprüft: Anmeldung, Status, Log, Journal, Sicherungen, Pakete, Konsole
  über RCON, CSRF-Ablehnung, Planen und Abbrechen mit Ansage, Abmelden
- ✅ Oberfläche lokal im Browser geprüft (Desktop und Handybreite)
- ⏳ Neustart des Rechners und „Updates einspielen“ aus dem Dashboard noch nicht live ausgelöst
