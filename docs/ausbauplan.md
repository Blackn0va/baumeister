# Ausbauplan

Stand 2026-12-16, erstellt aus einem offenen Wunsch („das ganze System analysieren und einen umfassenden Ausbauplan
entwickeln“). Der Plan sagt, **was es gibt, was auffiel und was als Nächstes kommt – in Reihenfolge, ohne Termine**.

**Grundlage:** gelesen wurden die Doku (README, Handbuch, Gedächtnis) und der Code von Dashboard und Plugin, soweit er
die Bereiche unten trägt (Dashboard: HTTP-Schicht, Fachlogik, MCP, Sitzungen, Automatik, Seite; Plugin: Einstieg,
Befehle, Statusdatei, Modulverzeichnis). Gebaut und getestet wurden Dashboard und Plugin. Host-App, Client-Mod, Relay
und Claude-Anbindung sind nur aus ihrer Doku bekannt – Aussagen dazu sind Vorschläge, keine Befunde.

Zeichen: ✅ vorhanden · 🆕 mit diesem Ausbau dazugekommen · ◐ teilweise · ○ fehlt.

## So hängt es heute zusammen

```mermaid
flowchart LR
    B([Browser im Heimnetz]) -- TLS, Sitzung, CSRF --> D[Dashboard<br/>Java, nur JDK]
    C([Claude Code / Desktop]) -- MCP, Zeichen mit Stufe --> D
    D -- RCON, feste Befehle --> M[(Minecraft<br/>Paper / Spigot)]
    D -- liest Dateien alle 5 s --> P[Baumeister-Plugin<br/>Status, Leistung, Karte]
    P --- M
    D -- Unix-Socket, feste Aktionen --> H[root-Helfer]
    D -- localhost --> A[Claude-Anbindung<br/>Budget, Ausbau-Agent]
    A -- Pull Request --> G[(GitHub<br/>Prüfen, Artefakte)]
    G -- geprüftes JAR --> A
    P -- TLS, gepinnt --> R[Relay] --- K[Baumeister-Host<br/>GPU-PC, lokale KI]
```

Das Muster dahinter ist gut und bleibt: **Lesen über Dateien, Schreiben über wenige feste Befehle, root nur über den
Helfer, jede Schicht prüft selbst.** Der Plan baut darauf auf, statt es zu ersetzen.

## Befunde

| Nr. | Befund | Beleg | Stand |
|---|---|---|---|
| B1 | „Darf komprimiert werden“ galt für alle späteren Anfragen statt für eine – jede Antwort ab 1 KiB kam gzip-komprimiert, auch POST, Konto und Sicherheit, die die BREACH-Regel ausnimmt. Die Antworten mit Sitzungs- und Zugangszeichen sind kleiner und blieben deshalb verschont; die Regel selbst galt aber nicht mehr | Attribute von `HttpExchange` liegen im JDK am `HttpContext` (gemessen mit JDK 21); neuer Test ohne Fix rot | 🆕 behoben |
| B2 | Kein dauerhaftes Protokoll der Eingriffe: Aktionen nur im Journal und als Ereignis im Speicher, ohne Ergebnis | `WebServer.route`, `Ereignisse`, `McpProtokoll` („nur im Speicher“) | 🆕 Logbuch |
| B3 | Ein abgewiesener MCP-Zugang stand nirgends, nicht einmal im Journal | `WebServer.mcp` | 🆕 im Logbuch, gedrosselt |
| B4 | Ein Zugang für alles: Wer das Passwort hat, darf alles; „wer“ ist im Logbuch nur eine Adresse | `Sessions`, README „Ein Zugang“ | ○ siehe Schritt 4 |
| B5 | Die Routen stehen dreimal von Hand: im `switch`, in `needsConfirmation` und in der Liste des Müll-Tests – dort fehlen `downloads/*`, `ausbau/mergen`, `ausbau/plugin-einspielen`, `fido/nur-schlüssel` | `RobustheitTest.POST` | ○ siehe Schritt 2 |
| B6 | `downloads.js` war von den Seitenprüfungen (kein innerHTML, jede gesuchte Kennung existiert) ausgenommen | `SeiteTest.SKRIPTE` | 🆕 aufgenommen, besteht |
| B7 | Die Bremse „eine Passwortprüfung zur Zeit“ gilt nur für die Anmeldung, nicht für „bestätigen“ und „Passwort ändern“ | `WebServer.verifying` | ○ klein, siehe Schritt 1 |
| B8 | Sicherungen lassen sich ansehen und starten, aber nicht prüfen oder zurückspielen; ob eine Sicherung lesbar ist, zeigt sich erst im Ernstfall | `Dashboard.backups`, Helfer „sicherungen“ | ○ siehe Schritt 3 |
| B9 | Dashboard und Plugin gleichen sich über Dateien (alle 5 s) und RCON ab – robust, aber bis zu 5 s alt, und die Seite fragt reihum nach | `DashboardStatus`, `app.js` (Takt) | ○ siehe Schritt 5 |
| B10 | Beim Beitritt während der Wartung zählen Name und Op, nicht das Recht – abgewiesen wird, bevor es einen Spieler mit Rechten gibt; die spätere Stelle (`PlayerLoginEvent`) gilt bei Paper als abgekündigt (nach dessen Doku, hier nicht nachgemessen) | `Maintenance` (Kopf) | ◐ bewusst so, siehe Schritt 6 |
| B11 | Die Seite wird in keinem automatischen Lauf im Browser geöffnet; Fehler im Zusammenspiel der Skripte fallen erst beim Ansehen auf | `.github/workflows/pruefen.yml` | ○ siehe Schritt 2 |

## Wunschliste gegen den Bestand

### Dashboard

| Wunsch | Stand | Was fehlt / nächster Schritt |
|---|---|---|
| Startseite, Übersicht, Navigation | ✅ | „Heute“ mit Ampeln und Vergleich, vier Bereiche, Strg+K, Alt+1…4 |
| Benutzerverwaltung, Rollen und Rechte | ○ / ◐ | Stufen gibt es nur für MCP-Zugänge → Schritt 4 |
| Server-, Plugin-, Updateverwaltung | ✅ | Dienste, Journal, apt, Plugins einspielen und zurück |
| Live-Monitoring, Systemstatus, Performance-Insights | ✅ | Leistung alle 5 s, Einschätzung mit Vorschlag, Hotspots |
| Logviewer, automatische Fehlererkennung | ✅ | Konsole live, Fehlerbild mit Mustern, Absturzberichte, Alarme |
| Benachrichtigungen | ✅ | Discord, ntfy, JSON-Webhook, Hinweise auf jeder Seite |
| Audit-Logs, Ereignisverlauf, Aktivitätsfeed | 🆕 / ✅ | Logbuch dauerhaft mit Hash-Kette; Live-Feed und Anmeldeprotokoll gab es |
| API-, MCP-, KI-Verwaltung | ✅ | 108 Werkzeuge in drei Stufen, Aufrufprotokoll, Budget; eine eigene REST-Doku fehlt → Schritt 2 |
| Deployment-Verwaltung | ✅ | Wunsch → Pull Request → Merge → Einspielen, je mit Rückweg |
| Backup-Verwaltung | ◐ | ansehen, starten, Alarm bei Alter → Schritt 3 |
| Echtzeit-Konsole, Live-Metriken | ✅ | per Abfrage alle 2–5 s → Schritt 5 macht daraus einen Strom |
| Aufgabenverwaltung | ✅ | Werkstatt: Board mit Priorität und Fälligkeit |
| Bedienfeld für Moderatoren | ○ | braucht Rollen → Schritt 4 |
| Spieleranalyse, Kartenübersicht | ✅ | Spielerbuch, Wochenbilanz, Leitstand mit Spuren und Heatmap |
| KI-Assistent im Dashboard | ◐ | Fragen an Claude oder die eigene KI, aber ohne Blick auf den Server → Schritt 7 |
| Systemempfehlungen | ◐ | Leistung, Wochenbilanz und Lagebild geben Hinweise; eine gemeinsame Liste fehlt → Schritt 7 |
| Sicherheitscenter | ◐ | Test-Center, Konto und Logbuch liegen auf drei Seiten → Schritt 1 |
| Wartungsmodus | 🆕 | Plugin und Dashboard, mit Leiste und Ampel |
| Smart-Suche, Schnellaktionen | ◐ | Strg+K findet Seiten, Spieler, Aktionen – keine Inhalte → Schritt 1 |
| Widget-System, individuelle Dashboards | ○ | bewusst hinten: ein Admin, eine Übersicht → „Später“ |
| Dark/Light Mode | ○ | nur dunkel; Farben stehen teils fest im CSS → Schritt 1 |
| Mobile Optimierung | ✅ | Handybreite geprüft, Web-App-Manifest |

### Baumeister-Plugin

| Wunsch | Stand | Was fehlt / nächster Schritt |
|---|---|---|
| Befehle, Permissions, Events | ✅ | 56 Unterbefehle mit Rechtefilter, Stufen beim Setzen, fail-closed |
| Konfiguration, Fehlertoleranz, Performance | ✅ | Migration, Prüfung, Neuladen im Lauf; Abschalten in Schritten; Takt- und Heap-Wache |
| Datenhaltung | ◐ | viele einzelne Dateien mit je eigenem Leser; Migration gibt es nur für die config.yml → Schritt 6 |
| Lokalisierung | ○ | Texte stehen deutsch im Code – so gewollt; erst sinnvoll, wenn ein fremder Server es braucht |
| KI-Bauassistent (lokal und Claude) | ✅ | Plan → Prüfung je Block → NPC baut; Claude als Ersatz oder für große Bauten |
| KI-gestützte Bauvorschläge | ◐ | Vorschau eines Plans; keine Auswahl aus Varianten → Schritt 6 |
| Blueprint-System, Template-Bibliothek | ◐ / ✅ | Katalog, Schematics, Spiel-Vorlagen; einen eigenen Bau als Vorlage sichern geht nur über WorldEdit → Schritt 6 |
| Undo/Redo | ✅ / ○ | Rückgängig für 50 Bauten über Neustarts; Wiederholen fehlt → Schritt 6 |
| Regionsystem | ◐ | nutzt WorldGuard und PlotSquared; ein eigenes wäre Doppelarbeit |
| Bauprojekte, Team-Building, Bauaufgaben | ○ / ◐ | Helfer, Warteschlange und Tagesaufgaben gibt es; ein gemeinsames Projekt mit Abschnitten nicht → Schritt 6 |
| Fortschrittsanzeige, Bauhistorie | ✅ | Balken, `/bm fortschritt`, Baubuch, Bauchronik im Dashboard |
| Automatische Materiallisten | ○ | nur Tunnel aus der Kiste rechnet Material → Schritt 6 |
| Makros, Bau-Presets | ○ / ◐ | stehender Helfer-Wunsch je Spieler; gespeicherte Aufträge fehlen → Schritt 6 |
| Weltenübergreifende Vorlagen | ✅ | Bauteile und Schematics gelten serverweit |
| Versionsverwaltung für Bauwerke | ○ | der Rückgängig-Stapel ist keine Versionierung → „Später“ |

### Minecraft-Integration, KI, Entwicklerwerkzeuge

| Wunsch | Stand | Was fehlt / nächster Schritt |
|---|---|---|
| GUI-Menüs, Ingame-Dashboard | ✅ / ◐ | Hilfebuch, Katalog, Modulmenü; `/bm status`, `/bm leistung` als Text |
| Live-Status, Echtzeit-Statistiken, Servermeldungen | ✅ | Status- und Leistungsdatei alle 5 s, Ansagen, Zeitplan |
| Synchronisation Dashboard ↔ Plugin | ◐ / 🆕 | Datei + RCON; neu der Wartungsmodus in beide Richtungen → Schritt 5 |
| WebSocket, Live-Events | ○ / ◐ | der JDK-Webserver kann kein WebSocket; Server-Sent Events reichen → Schritt 5 |
| Claude-Agenten, automatisierte Entwickler-Workflows | ✅ | Ausbau-Agent mit Obergrenze je Lauf, Prüfung auf GitHub, Merge und Einspielen im Dashboard |
| MCP-Server | ✅ | Werkzeuge, Ressourcen, Vorlagen, Prompts, Ergänzung |
| Sicherheits- und Performanceanalyse | ◐ / ✅ | Test-Center und Prompts; eine wiederkehrende Sicherheitsrunde als Vorlage → Schritt 7 |
| Automatische Issues, Release Notes, Refactoring-Vorschläge | ○ | → Schritt 7 |
| Feature-Flags, Rollback | ✅ | Modulverzeichnis; „zurück“ für Dashboard und Plugin |
| Migrationssystem | ◐ | nur config.yml → Schritt 6 |
| Staging, Canary | ◐ / ○ | Testserver gibt es, aber nicht als Schritt vor dem Einspielen → Schritt 3 |
| CI/CD, Architekturdiagramme, API-Doku | ✅ / ◐ | zwei Workflows mit gepinnten Actions; Diagramm oben; Routen-Doku → Schritt 2 |
| Plugin-SDK | ○ | erst mit einem zweiten Plugin, das es braucht → „Später“ |

### Sicherheit und Performance

| Wunsch | Stand | Was fehlt / nächster Schritt |
|---|---|---|
| Authentifizierung, Session-, Token-Verwaltung | ✅ | PBKDF2, FIDO2, gemerkte Geräte mit Rotation, Zeichen nur als Hash |
| Autorisierung | ◐ | Bestätigung heikler Aktionen, Stufen für MCP; im Web alles oder nichts → Schritt 4 |
| Audit-Logs | 🆕 | Logbuch |
| Rate-Limits, API-Schutz | ✅ | Anmeldung, MCP-Schreiben, Netzprüfungen; CSRF, Origin, CSP, Feldgrenzen; B1 behoben, B7 offen |
| Secret-Management | ✅ | systemd-Credentials, Schlüssel nur beim Helfer bzw. der Anbindung |
| Backup- und Wiederherstellungskonzept | ◐ / ○ | → Schritt 3 |
| Caching, API-Aufrufe, Ladezeiten, Netz | ✅ | Zwischenspeicher 3 s–10 min, ETag/304, gzip, eine stehende RCON-Verbindung, Takt 5/15 s |
| Datenbankzugriffe | – | es gibt keine eigene Datenbank; CoreProtect wird nur gelesen |
| Hintergrundprozesse, Speichernutzung | ✅ | ein Takt-Thread mit Fehlergrenze; Rückgängig lagert auf die Platte aus |
| Startzeiten | ○ | nicht gemessen → Schritt 1 (eine Zeile im Start-Log) |

## Reihenfolge

Jeder Schritt ist für sich einspielbar. Was „fertig“ heißt, steht dabei – als Test oder Gegenprobe, wie im Repo üblich.

### Schritt 1 – kleine Dinge mit sofortigem Nutzen

1. **Sicherheit auf einer Seite:** Test-Center, Sitzungen, Anmeldeprotokoll und der Kopf des Logbuchs (Kette, letzte
   Ablehnungen) unter System → Sicherheit zusammenziehen; „Konto“ behält Passwort und Schlüssel. Fertig, wenn
   `SeiteTest` grün bleibt und `lagebild` eine unterbrochene Kette als Ampel meldet.
2. **Passwortprüfungen bremsen (B7):** „bestätigen“ und „Passwort ändern“ durch dieselbe Schranke wie die Anmeldung.
   Test: zwei gleichzeitige Bestätigungen, die zweite wartet.
3. **Suche über Inhalte:** `GET /api/suche?q=` über Notizen, Aufgaben, Spieler, Plugin-Einstellungen (nur Namen),
   MCP-Werkzeuge und das Logbuch; Strg+K zeigt die Treffer. Je Quelle höchstens fünf, alles über `textContent`.
4. **Helles Schema:** feste Farben im CSS auf Variablen ziehen, dann `prefers-color-scheme` und ein Schalter
   (gemerkt im Browser). Fertig, wenn kein Farbwert mehr außerhalb von `:root` steht (Test über die CSS-Datei).
5. **Logbuch abrunden:** Export als CSV (GET mit Sitzung), ein Eintrag je Tag mit der Zahl der Zeitplan-Läufe, die
   Kurzkennung der Sitzung in „wer“.
6. **Startzeit messen:** Dashboard und Plugin schreiben beim Start, wie lange er dauerte – erst dann lohnt Optimieren.

### Schritt 2 – ein Register für alle Routen (B5, B11)

Heute steht jede Route im `switch`, heikle zusätzlich in `needsConfirmation`, ihre Logbuch-Felder in `Logbuch`
und ihr Name in der Liste des Müll-Tests. Vorschlag: eine Tabelle `Route(name, methode, stufe, bestätigung, felder, handler)`
wie `McpEndpoint.Tool`.

- Der Müll-Test beschickt dann **jede** Route aus dem Register; keine fehlt mehr.
- `needsConfirmation` und die Freigabelisten des Logbuchs wandern in die Zeile der Route – wer eine Route ergänzt,
  muss beides entscheiden, statt es zu vergessen.
- Aus dem Register entsteht die Routen-Doku (`GET /api/routen`, im API-Tester als Auswahl).
- Die Spalte „stufe“ ist die Voraussetzung für Schritt 4.
- Dazu eine **Rauchprobe im Browser** im Workflow „Prüfen“: Dashboard lokal starten, anmelden, jede Seite öffnen,
  keine Skriptfehler und keine CSP-Verstöße in der Konsole. Für diesen Ausbau lief sie von Hand (Chromium); in den
  Workflow gehört sie über einen eigenen Pull Request – dieser Ausbau fasst `.github/` nicht an.

Umstellen in drei Teilen (lesende Routen, schreibende, Anmeldung), jeder mit unverändertem `WebServerTest`.

### Schritt 3 – Sicherung prüfen, zurückspielen, Wartungsfenster (B8)

1. **Prüfen:** Helfer-Aktion „sicherung pruefen <name>“ <!-- umlaut-ok: Helfer-Protokoll ASCII --> (Archiv
   vollständig lesbar, Zahl der Dateien, `level.dat` vorhanden); nach jeder Nachtsicherung von selbst, Ergebnis in
   der Liste und als Alarm „Sicherung unlesbar“.
2. **Zurückspielen in einen Probe-Ordner** (nie über die laufende Welt), mit Größenvergleich; erst danach ein
   Knopf „als Welt einsetzen“, der den Wartungsmodus und einen gestoppten Server verlangt und die alte Welt
   beiseitelegt. Frische Bestätigung, Stufe „voll“.
3. **Geführtes Wartungsfenster:** ein Ablauf aus vorhandenen Teilen – Wartung an → Sicherung → Plugin oder Paper
   einspielen → Neustart → Prüfung (Server antwortet, Plugin geladen, keine neuen Fehlermuster) → Wartung aus; bei
   einer roten Prüfung „vorige Fassung“ und Hinweis. Das ist zugleich die **Canary-Stufe** für einen Heimserver: Erst
   wenn die Prüfung grün ist, kommen Spieler wieder herein.
4. **Staging:** dieselbe Prüfung gegen die Probe-Instanz, bevor „Einspielen“ den echten Server anfasst.

### Schritt 4 – mehrere Zugänge mit Rollen (B4)

Die drei Stufen der MCP-Zugänge (lesen, verwalten, voll) gelten dann auch für Menschen:

- `zugänge.json` statt einer Zeile: Name, Rolle, Passwort-Hash, eigene Schlüssel. Der bisherige Zugang wird „voll“.
- Die Sitzung trägt Name und Rolle; jede Route prüft ihre Stufe aus dem Register (Schritt 2), fail-closed.
- **Bedienfeld für Moderatoren** = Rolle „verwalten“ mit eigener Startseite: Spieler, Kick/Bann, Grief-Wache,
  Nachricht, Wartungsliste – ohne Konsole, Einspielen, Einstellungen.
- Das Logbuch nennt den Namen statt der Adresse.
- Gegenproben: Rolle „lesen“ erreicht keine POST-Route; „verwalten“ keine der Stufe „voll“; ein Zugang ändert nie
  seine eigene Rolle.

### Schritt 5 – ein Ereignisstrom statt Nachfragen (B9)

1. **Dashboard → Seite:** `GET /api/strom` als Server-Sent Events (geht mit dem JDK-Webserver, braucht kein
   WebSocket): Ereignisse, Planleiste, Wartung, Ampelwechsel. Die Seite fragt dann nur noch beim Öffnen einer Seite.
   Grenzen: höchstens zwei Ströme je Sitzung, eigener kleiner Thread-Pool, damit acht HTTP-Threads frei bleiben.
2. **Plugin → Dashboard:** eine angehängte Ereignisdatei (`dashboard-ereignisse.jsonl`: Bau fertig, Spieler
   abgewiesen, Wartung geschaltet), die das Dashboard wie das Server-Log mitliest – das bestehende Muster, nur ohne
   5 s Verzug. Ein Socket zwischen beiden wäre schneller, aber eine neue Angriffsfläche; erst wenn die Datei nicht reicht.
3. **Ingame-Status:** `/bm status` als Kistenmenü mit denselben Ampeln (Datei vom Dashboard, vom Plugin gelesen).

### Schritt 6 – Bauen: Materialliste, Vorlagen, Projekte

1. **Materialliste zur Vorschau:** aus dem fertigen Plan je Block die Zahl, in Stapeln und Kisten; im Chat und als
   Buch. Reine Rechnung über den Plan – testbar ohne Server.
2. **Eigenen Bau als Vorlage sichern:** `/bm vorlage speichern <name>` schreibt den letzten eigenen Bau aus dem
   Baubuch als Schematic in den Katalog (ohne WorldEdit; Leser und Katalog gibt es). Rechte wie beim Bauen.
3. **Wiederholen:** ein zurückgenommener Bau bleibt als Plan liegen und lässt sich mit `/bm wiederholen` neu bauen –
   über die normale Prüfung, nicht als blindes Zurückschreiben.
4. **Gespeicherte Aufträge (Makros, Presets):** `/bm merke <name> <auftrag>` je Spieler, begrenzt; ausgeführt als
   gewöhnlicher Auftrag mit allen Prüfungen.
5. **Bauprojekte:** ein Projekt = Name, Mitglieder, Abschnitte mit Auftrag und Stand; Fortschritt im Spiel und auf der
   Karte des Dashboards. Baut auf Warteschlange, Helfern und Baubuch auf.
6. **Varianten vorschlagen:** zwei oder drei Pläne zu einem Auftrag nebeneinander als Vorschau; kostet Rechenzeit,
   deshalb nur auf Wunsch („zeig mir drei“).
7. **Datenhaltung:** ein gemeinsamer Leser/Schreiber für die JSON-Dateien des Plugins (atomar, Fassung im Kopf,
   Migration je Fassung) – erst mit dem zweiten Format, das sich ändern muss.
8. **Wartung nach Recht (B10):** prüfen, ob LuckPerms sich wie PlotSquared per Reflexion fragen lässt, bevor der
   Spieler existiert; sonst bleibt die Namensliste.

### Schritt 7 – KI, die mitarbeitet

1. **Assistent mit Blick auf den Server:** Die KI-Seite gibt Claude die lesenden Werkzeuge (`lagebild`, Logbuch,
   Fehlerbild) über die Anbindung mit; schreiben darf er nur über einen Vorschlag, den man anklickt.
2. **Empfehlungen an einer Stelle:** Hinweise aus Leistung, Wochenbilanz, Sicherheit und Sicherungen als eine Liste
   auf „Heute“, je mit Knopf – gerechnet nach festen Regeln, nicht von der KI.
3. **Aus dem Fehlerbild ein Issue:** offenes Muster → Entwurf (Muster, Häufigkeit, Logausschnitt ohne Namen) →
   nach Bestätigung über die Anbindung auf GitHub. Nie von selbst.
4. **Release Notes:** aus „[Unveröffentlicht]“ im CHANGELOG beim Einspielen eine Notiz „dev01 / Fassung …“.
5. **Wiederkehrende Runden als Vorlagen der Ausbau-Seite:** „Sicherheitsrunde“ (Befunde mit Gegenprobe),
   „Aufräumrunde“ (ein Refactoring, Tests unverändert grün), „Testlücken“ (Routen, Werkzeuge, Befehle ohne Test).

### Später oder bewusst nicht

- **Widget-System, individuelle Dashboards:** viel Oberfläche für einen Admin; erst mit Rollen (Schritt 4) lohnt eine
  zweite Startseite.
- **WebSocket zwischen Plugin und Dashboard, Plugin-SDK, Versionsverwaltung für Bauwerke, eigenes Regionsystem:**
  je erst, wenn der einfachere Weg oben nicht reicht.
- **Host-App und Client-Mod:** hier nicht baubar (Windows und Qt bzw. Fabric). Vorschläge: der Stand der Wartung und
  die letzten Einträge des Logbuchs als Reiter in der Host-App; ein Bildschirm in der Mod, der bei laufender Wartung
  Grund und Dauer zeigt. Den Grund selbst sieht schon jeder Client: Er steht in der gewöhnlichen Serverbeschreibung.

## Zielbild

```mermaid
flowchart LR
    B([Browser]) -- Sitzung mit Rolle --> REG[Routenregister<br/>Stufe · Bestätigung · Logbuch-Felder]
    C([Claude über MCP]) -- Zeichen mit Stufe --> REG
    REG --> F[Fachlogik]
    REG --> L[(Logbuch<br/>Hash-Kette, Anker im Journal)]
    F -- feste Befehle --> M[(Minecraft + Plugin)]
    M -- Status- und Ereignisdatei --> F
    F -- Strom --> B
    F -- geführte Abläufe --> W[Wartungsfenster<br/>Sicherung · Einspielen · Prüfung]
```

## Was dieser Ausbau umsetzt – und warum gerade das

| Umgesetzt | Warum zuerst |
|---|---|
| **Logbuch** (B2, B3) | Jeder weitere Schritt – Rollen, Moderatoren, geführte Abläufe, ein Assistent mit Werkzeugen – braucht die Antwort auf „wer hat was getan“. Ohne sie wäre mehr Bedienung nur mehr Unklarheit. |
| **Wartungsmodus** (Plugin und Dashboard) | Die erste Funktion, die beide Seiten in beide Richtungen verbindet, und die Voraussetzung für Zurückspielen und geführte Updates (Schritt 3). |
| **gzip-Leck behoben** (B1) | Eine Schutzregel, die im Kopf der Klasse steht, aber nicht galt – gefunden beim Lesen, mit Test belegt. Klein, aber genau die Art Fehler, die später teuer wird. |

Nicht umgesetzt, obwohl gewünscht: alles Übrige oben. Lieber drei Dinge mit Test und Gegenprobe als zwanzig halbe.
