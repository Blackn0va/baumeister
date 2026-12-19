# Server-Dashboard

**Den Linux-Server und den Minecraft-Server im Browser verwalten – nur im Heimnetz, ohne SSH.**

Ein kleiner Java-Dienst (nur JDK, keine Bibliothek) mit Weboberfläche auf `https://<server>:8443/`.

## Was es kann

| Bereich | Inhalt |
|---|---|
| Heute | **Gesamtampel** und je Bereich ein Chip (Minecraft, Takt, Rechner, Platten, Alarme, von außen; Schwellen wie die Automatik, Klick führt zur Seite), **Vergleich bis jetzt** mit gestern und dem gleichen Wochentag der Vorwoche (Spielerstunden, Spitze, TPS, Antwortquote, CPU), Spieler heute, Bauten (davon mit Claude), Claude-Kosten im Monat, Alarme, **von außen erreichbar?** (öffentliche IPv4 von der FRITZ!Box per UPnP, Ping durch die Portfreigabe, DDNS-Name passt) |
| Übersicht | CPU und RAM mit Verlauf (30 min), Last, Platten, Temperatur, Netz, Laufzeit, Dienste, Relay, Minecraft-Status mit Spielern und TPS |
| Minecraft | **Welt steuern**: Tageszeit, Wetter, Spielregeln (nur die, die der Server kennt); Start; Neustart und Stopp mit Vorlauf und Ansage im Spiel (10/5/2/1 min, 30/10/5–1 s), abbrechbar; Spieler kicken, bannen, Operator, Whitelist; Nachricht an alle; Sicherungen ansehen und sofort sichern; **Wartungsmodus** (Server für Spieler schließen, ohne ihn zu stoppen: trennt sofort alle ohne Zugang, weist neue Verbindungen mit dem Grund ab, die Serverliste zeigt ihn, übersteht Neustarts; Liste der Spieler, die trotzdem hinein dürfen; solange er an ist, eine Leiste auf jeder Seite und eine eigene Ampel) |
| Konsole | `logs/latest.log` live mit Filter, Befehle über RCON mit Verlauf (↑/↓) |
| Server | Dienste mit Zustand, Speicher und Neustarts; Journal je Dienst; Updates (`apt-get update`/`upgrade` im Hintergrund, mit Protokoll); Neustart des ganzen Servers mit Vorlauf und Ansage |
| Plugin | alle einfachen Einstellungen aus `config.yml` mit ihrer Erklärung, Suche, Speichern mit Sicherung und `/bm neuladen` (lehnt das Plugin ab, kommt die alte Datei zurück); Schnellaktionen Status, Leistung, Module, Stadtleben an/aus |
| Plugins | alle Plugins mit Name, Version, Datei, Größe, SHA-256, geladen ja/nein; **Einspielen** eines JARs aus der Ablage (der root-Helfer prüft ZIP-Kopf und plugin.yml selbst, sichert die alte Fassung nach plugins-backup-…/vor-dashboard-…, ersetzt atomar), Neustart mit Ansage wählbar; **vorige Fassung** mit einem Klick |
| Mods | Modliste und Dateien des Modpakets, Download freigeben/sperren, Link für einen Spieler (24 h, `/mods link`) |
| Knoten | eigene Apps und Mitspieler-Knoten am Relay mit Gerät, Plätzen und Leistung, gesammelte Token/s, freigeben/entziehen, Statistik |
| KI | Gespräch bleibt im Tab, mehrzeilige Eingabe, Antworten kopieren, **als Notiz speichern**; Fragen an die Claude API (Opus/Sonnet/Haiku 5.5, Monatsbudget mit Anzeige) oder an die eigenen Rechner über das Relay; API-Schlüssel hinterlegen |
| Baumeister & Vera | **Bauchronik** der letzten 30 Aufträge (Ergebnis, Blöcke, wer gerechnet hat) als Liste und Punkte auf der Karte; im Leitstand: **Vera** jedes Spielers und die **laufende Baustelle** auf der Karte (aus der Statusdatei des Plugins, alle 5 s), Vera herholen, warten, folgen, etwas sagen lassen; **Bauauftrag per Klick auf die Karte** – an Vera eines Spielers (in seinem Namen) oder an den Baumeister |
| Claude für den Baumeister | unter KI: Modus aus / Ersatz (nur ohne lokales Modell) / immer, auch für Vera, Modell, Denktiefe und der größere Rahmen für Claude-Pläne (Schritte, Blöcke, Ausdehnung) – damit gehen riesige Bauten; Aufträge und Kosten seit dem Start |
| Ausbau | **Dashboard ausbauen mit Claude:** Wunsch → Claude-Agent in Anthropics Cloud setzt ihn im Repo um, baut, testet, öffnet einen **Pull Request**; Obergrenze je Lauf (1–50 USD, aus dem Monatsbudget), Status, Kosten und Nachrichten live, Anhalten, Vorlagen und Zeichenzähler, Filter der Läufe; GitHub-Zeichen hinterlegen. „Einspielen“ holt nach dem Merge das von GitHub gebaute und geprüfte JAR (dreifach geprüft, Vorfassung bleibt, „zurück“ mit einem Klick) |
| Schutz | **Grief-Wache** aus CoreProtect (nur lesend): je Spieler eine **Einstufung** (verdächtig/beobachten/unauffällig/vertraut, Regeln wie der Grief-Alarm) mit Gründen und Vorschlag, Filter „nur auffällige“, **Verlauf** der stündlichen Auswertungen; abgebaut/gesetzt/benutzt/aus Kisten, zuletzt aktiv, Orte mit den meisten Änderungen (Sprung in den Leitstand); **Zurücksetzen/Wiederherstellen** je Spieler und Zeitraum (frische Bestätigung nötig) |
| Leistung | **Einschätzung mit Handlungsvorschlag** (Lag mit Ursache und Knopf, lange Ticks, Hänger, Heap voll oder wachsend, GC, steigende Rechenzeit, Chunks je Spieler, langsame Leitung), letzte Stunde in Zahlen; aus Sicht des Plugins: **TPS, Rechenzeit je Tick** (MSPT Ø/95 %/max mit Ampel), Hänger, Heap/GC, **Verlauf der letzten Stunde**, Chunks und Objekte je Welt, **Hotspots** (Chunks mit den meisten Objekten) mit „auf der Karte zeigen“ und „Gegenstände weg“; **Welt vorab erzeugen** mit Fortschritt, Tempo und Restzeit |
| Leitstand | **Weltkarte** aus den Minikarten-Daten des Plugins (alle Welten, Ziehen, weiches Zoomen per Rad/Knopf/Tastatur/zwei Fingern, Vollbild, Gitter, Maßstab, Ebene „Last“ (Hotspots, Bereich der Vorgenerierung), Rechtsklick- bzw. Langdruck-Menü oder Taste M: hier bauen, Vera herschicken, **Entfernung messen**, Koordinaten kopieren, hier vorab erzeugen – in der Stadtwelt mit **Anschluss**: erkennt die gebaute Stadt, an die die Fläche anschließt (bis 5 km, Umriss auf der Karte, Erdposition der Mitte), und baut ohne Ortsnamen deren echte Umgebung, nahtlos und maßstabgetreu; Koordinaten mit Chunk und Region, Heatmap-Hinweis beim Überfahren; Regionen mit ETag/304, Positionen nur mit Spielern online; Seitenleiste mit Reitern Spieler/Vera & Bau/Chronik/Live, Ansicht wird gemerkt; Spieler live über RCON `data get entity`, Klick auf einen Namen = verfolgen samt **Bewegungsspur** der letzten 2 h und Strecke; Spuren 24 h, alle 15 s, nur bei Bewegung), **Live-Feed** aus dem Server-Log (Betreten, Verlassen, Chat, Start/Stopp, Lags, Fehler, Dashboard-Aktionen) mit Hinweisen auf jeder Seite, Filtern und Scroll-Pause, Chat an alle |
| Spielerbuch | **Ranglisten** für immer und diese Woche, Profil mit **Platz je Kategorie**, Raten je Stunde gegen den Server-Median, **Spielertyp**, letzte 7 Tage und **Vergleich zweier Spieler**; Filter „letzte 7 Tage“/„online“; alle Spieler, die je da waren: Spielzeit, zuletzt online, Tode, Kills, Strecke, Abbau, Fortschritte, Geld, Ort beim Abmelden; Ranglisten nach 7 Kriterien, Profil mit meistabgebauten Blöcken, Gegnern, Todesursachen; Karte, Kick, Bann, OP, Whitelist direkt aus dem Profil (IP aus Essentials wird nie gelesen) |
| Automatik | **Überblick** (aktive Alarme, nächster Neustart und Bericht, letzte Zustellung), **Alarmverlauf** mit Dauer und 7-Tage-Statistik (übersteht Neustarts), **Testmeldung mit Ergebnis** (HTTP-Status oder Grund); täglicher Minecraft-Neustart zur Wunschzeit mit Ansage (ab Werk aus), täglicher Tagesbericht als Notiz „dev01 / Bericht …“, Alarme mit Hysterese (TPS, Platte, RAM, ausgefallene Dienste, gestörte Ziele, Claude-Budget ab 80 %, Claude-Fehler im Baumeister), Benachrichtigung per Discord/ntfy/JSON-Webhook (ab Werk leer); **Zeitplan** für eigene Ansagen und Konsolenbefehle (täglich um … oder alle N Minuten, Ansagen nur mit Spielern, „Jetzt“ zum Testen; stop/restart/reload gesperrt) |
| Verlauf | 7 Tage je Minute: CPU, RAM, Spieler (Spitze), TPS – Kurven 1 h / 24 h / 7 Tage in der Übersicht; **„Wann wird gespielt?“** als Raster Wochentag × Stunde mit vollster und ruhigster Stunde |
| Wochenbilanz | **Ranglisten der Woche** und Spielzeit je Spieler in dieser Woche aus Tagesständen (`spielerstand.json`), Vergleich mit der Vorwoche; die letzten 7 Tage: Spielerstunden, Spitze, aktive und neue Spieler, wie oft der Server antwortete, TPS mit Spielern, schlechteste Stunde, längste Zeit ohne Antwort, Bauten mit fleißigstem Bauherrn, Säulen je Tag; **Auszeichnungen** nach festen Schwellen (Dauerläufer, Eiserner Takt, Nachteulen, Volles Haus, Baufieber, Frischer Wind, Ruckelstunde, Stille Woche); **ruhigste Stunde** für den täglichen Neustart; „Als Notiz speichern“ legt sie unter Werkstatt → Notizen (dev01) ab |
| Speicher | Minecraft-Ordner nach Bereichen (Welt, Logs, Plugins, Plugin-Sicherungen …), Welt je Dimension, die 15 größten Dateien, freier Platz; **Aufräumen** alter `*.log.gz`/`absturz-*.log` und alter `plugins-backup-*` (Mindestalter 7 Tage, die neueste Sicherung bleibt immer) |
| Fehlerbild | **Quittieren** bekannter Muster (ausgeblendet, bis sie danach wieder auftreten); Warnungen und Fehler aus `latest.log` und den gepackten Logs (bis 7 Tage) zu Mustern gebündelt (Zahlen, UUIDs, Namen als Platzhalter) mit Anzahl und Zeitraum; Absturzberichte mit Beschreibung und Ausnahme, lesbar im Browser |
| server.properties | 24 freigegebene Werte (MOTD, Spielerzahl, Schwierigkeit, Sichtweite, Whitelist …) mit Typ und Grenzen, Sicherung je Änderung; Geheimnisse ohne Wert; RCON, Ports, online-mode, level-name gesperrt – auch im Helfer |
| Strg+K | Befehlspalette: jede Seite, Spieler auf der Karte, neue Notiz/Aufgabe, Upload, Claude fragen, Sicherheit prüfen, Logbuch, Wartungsmodus; **?** zeigt alle Kürzel, **Alt+1…4** wechselt den Bereich, Pfeiltasten in Reiterleisten |
| Werkstatt | **Notizen** je Projekt (Projektgedächtnis, Markdown mit **Vorschau**, Suche mit mehreren Wörtern und Projektfilter, alte Fassungen bleiben), **Aufgaben** als Board (offen/läuft/erledigt, Priorität, **Fälligkeit**, Suche, Bearbeiten in der Karte), **Ablage** für Builds und Releases (Upload, SHA-256, Links 1 h, bis 512 MiB je Datei, 10 GiB gesamt), **Erreichbarkeit** eigener Dienste (Status, ms, TLS-Tage; ab Werk leer) |
| Logbuch | **Wer hat wann was getan:** jede Aktion im Dashboard, jeder schreibende MCP-Aufruf, Anmeldungen, abgewiesene Zugänge, der Start des Dienstes und der tägliche Neustart der Automatik – mit Ergebnis (ok, abgelehnt, Störung, Fehler) und über Neustarts hinweg; Suche, Filter nach Weg und „nur Abgelehntes und Fehler“; Feldinhalte nur, wo sie freigegeben sind (Spielername, Befehl, Dienst – nie Passwörter, Schlüssel, Adressen, Texte; bei Einstellungen nur, welche geändert wurden); jede Zeile trägt den Hash der Zeile davor, **„Kette prüfen“** findet geänderte, gelöschte und eingefügte Zeilen |
| Konto | **Sicherheitsschlüssel** (YubiKey, FIDO2/WebAuthn: registrieren, entfernen, „nur noch mit Schlüssel“), **Sitzungen** (alle aktiven, einzeln beenden), **Anmeldeprotokoll** (letzte 300 Versuche mit Art und Ergebnis, Fehlversuche 24 h), Passwort ändern (beendet alle anderen Anmeldungen und gemerkten Geräte), gemerkte Geräte, MCP-Zugänge, Test-Center |

**Anmeldung mit YubiKey:** unter `https://dev01:8443/` (Name statt IP – Browser verweigern WebAuthn auf IP-Adressen
und bei Zertifikatsfehlern). Einmal das Zertifikat vertrauen (PowerShell, Windows fragt nach; Chrome und Edge):
`curl.exe -k -o $env:TEMP\dev01.pem https://dev01:8443/zertifikat.pem` und
`Import-Certificate -FilePath $env:TEMP\dev01.pem -CertStoreLocation Cert:\CurrentUser\Root`. Dann unter Konto →
Sicherheitsschlüssel einen (besser zwei) YubiKey registrieren; verlangt wird immer PIN + Berührung. Optional „nur noch
mit Schlüssel“: Passwort-Anmeldung und gemerkte Geräte sind dann gesperrt. Der Name kommt aus `fido.name` (ohne Angabe
der Rechnername); wer ihn ändert, macht alle Schlüssel ungültig.

**Bestätigung heikler Aktionen:** Plugins einspielen/zurückholen, server.properties, Aufräumen, Updates einspielen,
Rechner-Neustart, Plugin-Einstellungen, Automatik, MCP-Zugänge, Schlüssel und Passwort, dazu (seit 2026-12-13)
Operator geben, Konsolenbefehle im Zeitplan, Knoten freigeben, Gegenstände entfernen und neue Erreichbarkeits-Ziele
verlangen eine Anmeldung oder
Bestätigung (Schlüssel oder Passwort) aus den letzten 15 Minuten. Ein gemerktes Gerät muss also erst bestätigen.

**Einfacher Login:** „Dieses Gerät 90 Tage merken“ – das Gerät meldet sich danach ohne Passwort an. Das Zeichen wird bei
jeder Anmeldung ersetzt; taucht ein altes wieder auf (kopiertes Cookie), ist das Gerät abgemeldet.

**Navigation:** System · Minecraft · Werkstatt · MCP & KI, Konto rechts oben.

**MCP-Werkzeuge (108) in drei Stufen** – jede schließt die vorige ein, jedes Werkzeug trägt MCP-Hinweise
(nur lesend / zerstörerisch), damit Claude vor heiklen Aufrufen nachfragt. Einstieg für Claude ist **`lagebild`**
(Ampeln wie „Heute“, Alarme, geplanter Neustart, Leistungshinweise, offene Fehlermuster, Abstürze, Grief-Verdacht und
`weiter_mit`: welche Werkzeuge als Nächstes helfen); **`werkzeuge_suchen`** findet das passende Werkzeug.
Dazu **Ressourcen** (jede Notiz als `notiz://…`, `dev01://status`, `…/lagebild`, `…/ereignisse`, `…/bericht`,
`…/wochenbilanz`, `…/leistung`, `…/baumeister`), **Ressourcen-Vorlagen** (`notiz://{projekt}/{name}`,
`spieler://{name}`, `bericht://{datum}`, `absturz://{name}`, `journal://{dienst}`), **Ergänzung**
(`completion/complete`: Spieler, Projekte, Notizen, Absturzberichte, Dienste, Tage), **Prompts** mit erklärten
Argumenten (server_ueberblick, fehler_analysieren, release_vorbereiten, spieler_pruefen, leistung_analysieren,
neustart_planen, woche_zusammenfassen) und Ergebnisse zusätzlich als `structuredContent`:
- **lesen:** lagebild, werkzeuge_suchen, logbuch (mit `pruefen` auch die Hash-Kette), wartung_status, mcp_protokoll, alarmverlauf, ki_status, aussen_pruefen, downloads_liste,
  dashboard_fassung, ausbau_laeufe, spieler_vergleich, ranglisten, karte_heatmap, schutz_einstufung, schutz_protokoll,
  server_leistung, server_status, dienste, journal, verlauf, pakete_liste, sicherungen_liste, firewall_regeln,
  sicherheit_pruefen, datenbanken_pruefen, plugins_liste, bericht_heute, automatik, minecraft_status, server_log, log_suchen (auch gepackte Logs),
  ereignisse, spieler_positionen, spieler_spur, spielerbuch, spieler_profil, welten, plugin_einstellungen, knoten, mods,
  notizen_liste, notiz_lesen, notizen_suchen, aufgaben_liste, ablage_liste, ablage_link, erreichbarkeit,
  speicher, absturzberichte, absturzbericht_lesen, log_fehlerbild, aktivitaet, server_eigenschaften, baumeister_status,
  server_heute, wochenbilanz, welt_regeln, dns_aufloesen, tls_pruefen, http_pruefen (Sicherheitsköpfe), port_pruefen, ki_lokal
- **verwalten:** wartung_setzen (an, aus, erlauben, verbieten), bericht_speichern, konsole, nachricht, spieler_aktion, plugin_aktion, knoten_aktion, mods_link, sicherung_starten,
  minecraft_starten, plan_abbrechen, notiz_schreiben/_loeschen, aufgabe_anlegen/_aendern/_loeschen,
  ablage_hochladen/_loeschen, erreichbarkeit_ziel/_entfernen, ki_claude, zeitplan_setzen/_entfernen, vera_steuern,
  baumeister_bauen, welt_steuern, schutz_auswerten, welt_vorgenerieren, fehlerbild_quittieren, erreichbarkeit_jetzt,
  zeitplan_jetzt, wochenbilanz_speichern
- **voll:** gegenstaende_entfernen, automatik_setzen (ohne Webhook-Adresse), schutz_zuruecksetzen, plugin_einspielen, plugin_vorige_fassung, minecraft_neustart (mit Ansage), rechner_neustart, relay_neustart, plugin_einstellung_setzen,
  server_eigenschaft_setzen, aufraeumen, pakete_aktualisieren, pakete_einspielen

**Deploy aus Claude Code:** `ablage_hochladen` (liefert den curl-Befehl) → `plugin_einspielen` mit `vorlauf_s` → fertig; Rückweg `plugin_vorige_fassung`.

Netzprüfungen sind gebremst (20 je Minute, dasselbe Ziel höchstens alle 5 s – fail2ban auf streamwizard.de),
schreibende Werkzeuge auf 30 Aufrufe je Minute und Zugang. **Aufrufprotokoll** unter MCP & KI: die letzten Aufrufe mit
Zeit, Zugang, Werkzeug, Dauer und Ergebnis (nie die Argumente – darin stehen Notizen und Befehle; nur im Speicher), je
Werkzeug die Zahl der Aufrufe. Schreibende Aufrufe stehen zusätzlich dauerhaft im **Logbuch** (System → Logbuch), mit
den wenigen freigegebenen Argumenten; ein abgewiesener Zugang (kein oder falsches Zeichen) ebenfalls, höchstens einmal
je Adresse und Minute. Bewusst nicht über MCP: Webhook-Adresse, Link-Downloader starten, Ausbau-Läufe starten
oder mergen, Schlüssel, Passwort und MCP-Zugänge.

**Einhängen:** Claude Code im Heimnetz direkt (`claude mcp add --transport http …`), Claude Desktop über die lokale
Brücke `mcp-remote` – beide Befehle zeigt die Seite MCP & KI → MCP-Zugänge fertig an. claude.ai und die „Connectors“
von Claude Desktop laufen über die Server von Anthropic und erreichen eine LAN-Adresse nicht.

**MCP:** Unter MCP & KI einen Zugang anlegen (lesen, verwalten oder voll – siehe oben). Dann z. B.
`claude mcp add --transport http baumeister https://<server>:8443/mcp --header "Authorization: Bearer <zeichen>"`.
Das Zertifikat ist selbst signiert: `https://<server>:8443/zertifikat.pem` laden und `NODE_EXTRA_CA_CERTS` darauf
zeigen lassen.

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
- **Jede Änderung** braucht POST als Formular, das CSRF-Zeichen der Sitzung und dieselbe Herkunft (Origin); höchstens
  1000 Felder je Formular. Ein Test schickt jeder Route Müll und leere Formulare – keine darf mit 500 antworten.
- **gzip nur ohne Geheimnisse:** feste Dateien (app.js 89 KB → 25 KB, gemessen) und GET-Antworten der API; nie POST, Anmeldung, Sitzung, Konto (BREACH). Feste Dateien mit ETag → 304 ohne Inhalt, nach einem Deploy sofort neu.
  Die Erlaubnis gilt je Anfrage (seit 2026-12-16): Vorher hing sie an einem Attribut, das das JDK über alle Anfragen
  teilt – nach dem ersten GET war jede spätere Antwort ab 1 KiB komprimiert, auch POST und Konto.
- **Logbuch** (`logbuch.jsonl` im Zustandsordner, 0600): eine Zeile je Eingriff mit Weg, wer, Aktion, Ergebnis.
  Feldinhalte nur aus einer Freigabeliste je Route und Werkzeug – was dort nicht steht, erscheint nicht (fail-closed).
  Jede Zeile trägt den SHA-256 der Zeile davor; „Kette prüfen“ (auch im Test-Center und über MCP) rechnet alle Dateien
  von der Platte nach. Weil der Dienst seine eigene Datei neu verketten könnte, schreibt er stündlich den Kettenkopf als
  `logbuch_anker` ins Journal (gehört root): `journalctl -u baumeister-dashboard -g logbuch_anker`. 2 MiB je Datei,
  die 16 neuesten bleiben. Ein Schreibfehler hält keine Aktion auf, steht aber im Kopf der Seite.
- **CSP ohne Inline-Skript**; alle Serverdaten gehen per `textContent` in die Seite.
- **root nur über den Helfer:** Er kennt genau diese Zeilen und lehnt alles andere ab (Exit 2):
  `dienst start|stop|restart minecraft`, `dienst restart baumeister-relay`, `dienst start minecraft-backup`,
  `sicherungen`, `pakete aktualisieren|einspielen`, `rechner neustart`, `eigenschaften schreiben <bytes>` (geschützte
  Zeilen müssen gleich bleiben), `aufraeumen logs|plugin-sicherungen <tage>` (7–365).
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

## Alle Schlüssel verloren

Bei „nur noch mit Schlüssel“ als root `rm /var/lib/baumeister-dashboard/fido.json` und den Dienst neu starten – danach
gilt wieder das Passwort (und es gibt keine registrierten Schlüssel mehr).

## Entwicklung

```bash
mvn -f dashboard/pom.xml test     # 252 Tests, darunter HTTP Ende zu Ende, Müll an jeder Route, Logbuch-Kette und der Helfer im Probelauf (bash nötig)
```

Lokal ansehen: `dashboard.properties` mit `adresse=127.0.0.1`, `tls=nein`, `zugang=<datei>`, dann
`java -jar target/baumeister-dashboard.jar --konfig dashboard.properties` und `http://127.0.0.1:8443/`.
Unter Windows fehlen `/proc`, `systemctl` und der Helfer – die Seite zeigt dann „–“ und Fehlermeldungen.

## Stand

- ✅ Auf dem eigenen Server (Debian 13, Paper 26.2) eingerichtet und live geprüft: Anmeldung, Status, Log, Journal, Sicherungen, Pakete, Konsole
  über RCON, CSRF-Ablehnung, Planen und Abbrechen mit Ansage, Abmelden
- ✅ Oberfläche lokal im Browser geprüft (Desktop und Handybreite)
- ✅ Verwaltungsschicht live geprüft (Probe-Instanz auf dem Server): Knoten, Mods, Einstellungen speichern und zurück, veralteter Stand abgelehnt, Test-Center, MCP mit Umfangsgrenze, gemerktes Gerät
- ✅ Leistung, Vorgenerierung, Grief-Wache und Takt-/Grief-Alarm live auf dev01 (2026-12-09): Leistungsdatei alle 5 s,
  Vorgenerierung ≈ 8 Chunks/s bei MSPT 1–2 ms, CoreProtect-Auswertung über 7 Tage in 1,4 s
- ⏳ Rollback aus der Schutz-Seite und „Gegenstände weg“ an einem echten Hotspot noch nicht live ausgelöst (kein Griefer,
  niemand online); der Entfernen-Befehl selbst ist per RCON mit forceload geprüft
- ⏳ Neustart des Rechners und „Updates einspielen“ aus dem Dashboard noch nicht live ausgelöst
- ⏳ Claude-Anfrage erst mit hinterlegtem Schlüssel; Mitspieler-Knoten erst mit einem echten zweiten PC
- ⏳ Logbuch und Wartungsmodus (2026-12-16) lokal im Browser geprüft (Desktop und Handybreite, Chromium): Einschalten
  mit Grund, Liste, Leiste, Ampel, Beenden, Logbuch mit Suche und Kettenprüfung – gegen einen RCON-Stellvertreter, der
  die Statusdatei wie das Plugin schreibt. Noch nicht live auf dev01; der Plugin-Teil (Abweisen beim Beitritt,
  Serverliste, Trennen) ist nur per Unit-Test geprüft, nicht mit einem echten Spieler und nicht auf Paper 26.2
- ⏳ Anschluss in der Stadtwelt (2026-12-19) lokal im Browser geprüft (Chromium, volle CSP, Rechtsklick → „Hier vorab
  erzeugen …“) gegen einen RCON-Stellvertreter und eine nachgebaute Statusdatei: Erkennung, Umriss, Rückfrage, Befehl
  ohne Ortsnamen, Ablehnung ohne Anschluss. Noch nicht live auf dev01
- ⏳ Ausbau 2026-12-13 (Ampeln, Vergleich, Einschätzungen, Ranglisten, Alarmverlauf, Werkstatt, Tastatur) lokal mit
  Testdaten im Browser geprüft (Desktop und Handybreite), noch nicht live auf dev01; Wochenwerte erscheinen erst ab dem
  zweiten Tag nach dem Einspielen, der Vergleich mit der Vorwoche nach acht Tagen Verlauf
