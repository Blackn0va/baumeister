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
| Plugin | alle einfachen Einstellungen aus `config.yml` mit ihrer Erklärung, Suche, Speichern mit Sicherung und `/bm neuladen` (lehnt das Plugin ab, kommt die alte Datei zurück); Schnellaktionen Status, Leistung, Module, Stadtleben an/aus |
| Mods | Modliste und Dateien des Modpakets, Download freigeben/sperren, Link für einen Spieler (24 h, `/mods link`) |
| Knoten | eigene Apps und Mitspieler-Knoten am Relay mit Gerät, Plätzen und Leistung, gesammelte Token/s, freigeben/entziehen, Statistik |
| KI | Fragen an die Claude API (Opus/Sonnet/Haiku 5.5, Monatsbudget mit Anzeige) oder an die eigenen Rechner über das Relay; API-Schlüssel hinterlegen |
| Leitstand | **Weltkarte** aus den Minikarten-Daten des Plugins (alle Welten, Ziehen/Zoomen, Spieler live über RCON `data get entity`), **Live-Feed** aus dem Server-Log (Betreten, Verlassen, Chat, Start/Stopp, Lags, Fehler, Dashboard-Aktionen) mit Hinweisen auf jeder Seite, Chat an alle |
| Spielerbuch | alle Spieler, die je da waren: Spielzeit, zuletzt online, Tode, Kills, Strecke, Abbau, Fortschritte, Geld, Ort beim Abmelden; Ranglisten nach 7 Kriterien, Profil mit meistabgebauten Blöcken, Gegnern, Todesursachen; Karte, Kick, Bann, OP, Whitelist direkt aus dem Profil (IP aus Essentials wird nie gelesen) |
| Verlauf | 7 Tage je Minute: CPU, RAM, Spieler (Spitze), TPS – Kurven 1 h / 24 h / 7 Tage in der Übersicht |
| Strg+K | Befehlspalette: jede Seite, Spieler auf der Karte, neue Notiz/Aufgabe, Upload, Claude fragen, Sicherheit prüfen |
| Werkstatt | **Notizen** je Projekt (Projektgedächtnis, Markdown, Suche, alte Fassungen bleiben), **Aufgaben** als Board (offen/läuft/erledigt, Priorität), **Ablage** für Builds und Releases (Upload, SHA-256, Links 1 h, bis 512 MiB je Datei, 10 GiB gesamt), **Erreichbarkeit** eigener Dienste (Status, ms, TLS-Tage; ab Werk leer) |
| Konto | Passwort ändern (beendet alle anderen Anmeldungen und gemerkten Geräte), gemerkte Geräte, MCP-Zugänge, Test-Center (Sicherheit, Datenbanken, API-Tester) |

**Einfacher Login:** „Dieses Gerät 90 Tage merken“ – das Gerät meldet sich danach ohne Passwort an. Das Zeichen wird bei
jeder Anmeldung ersetzt; taucht ein altes wieder auf (kopiertes Cookie), ist das Gerät abgemeldet.

**Navigation:** System · Minecraft · Werkstatt · MCP & KI, Konto rechts oben.

**MCP-Werkzeuge (21):** zusätzlich ereignisse, spieler_positionen und spielerbuch (lesen). lesen – server_status, knoten, server_log, notizen_liste, notiz_lesen, notizen_suchen,
aufgaben_liste, ablage_liste, ablage_link, erreichbarkeit, ki_lokal; verwalten – zusätzlich konsole, nachricht,
notiz_schreiben, aufgabe_anlegen, aufgabe_aendern, ablage_hochladen (liefert einen fertigen `curl -k -T`-Befehl),
ki_claude.

**MCP:** Unter MCP & KI einen Zugang anlegen (nur lesen, oder verwalten = zusätzlich Konsole und Nachricht). Dann z. B.
`claude mcp add --transport http baumeister https://<server>:8443/mcp --header "Authorization: Bearer <zeichen>"`.
Das Zertifikat ist selbst signiert: `https://<server>:8443/zertifikat.pem` laden und `NODE_EXTRA_CA_CERTS` darauf
zeigen lassen. Neustarts, Pakete und Einstellungen gibt es über MCP bewusst nicht.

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
- ✅ Verwaltungsschicht live geprüft (Probe-Instanz auf dem Server): Knoten, Mods, Einstellungen speichern und zurück, veralteter Stand abgelehnt, Test-Center, MCP mit Umfangsgrenze, gemerktes Gerät
- ⏳ Neustart des Rechners und „Updates einspielen“ aus dem Dashboard noch nicht live ausgelöst
- ⏳ Claude-Anfrage erst mit hinterlegtem Schlüssel; Mitspieler-Knoten erst mit einem echten zweiten PC
