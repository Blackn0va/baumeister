# Changelog

Alle nennenswerten Änderungen. Format nach [Keep a Changelog](https://keepachangelog.com/de/1.1.0/), Versionen nach SemVer.

## [Unveröffentlicht]

### Neu
- Stadtwelt wächst von selbst (`/bm stadt wachsen`, Vorgabe an): Bei leerem, ruhigem Server baut der Baumeister die nächste freie 2 × 2-km-Kachel am Rand der gebauten Städte als echten Anschluss, Ring für Ring bis zum Weltrand. Kommt jemand online, pausiert der Bau. Zustand im Dashboard unter Vera & Bau.

### Geändert
- Vorab-Erzeugung startet standardmäßig nichts mehr von selbst: Die Warteschlange im Dashboard hat jetzt „Automatik an/aus“, Vorgabe aus.

### Neu
- Stadtwelt: Anschluss an gebaute Städte wird automatisch erkannt. Wählt man im Leitstand (Rechtsklick → „Hier vorab erzeugen …“) eine Fläche neben einer gebauten Stadt, zeigt das Vorab-Feld, woran sie anschließt und wo ihre Mitte auf der Erde liegt („Schließt an Ingolstadt an, Richtung Ost … Mitte 48,7630° N, 11,4449° O“); „Anschluss an Ingolstadt bauen“ baut ohne Ortsnamen die echte Umgebung dieser Stadt. Geplant wird im Rahmen der Stadt – gleiche Mitte, gleiche Projektion, gleiches 256-m-Raster –, also nahtlos und im selben Maßstab 1 Block = 1 m. Mit eigener Mitte an der gewählten Stelle wichen im selben Quadrat schon bei 1,4 km Abstand 9 021 von 206 650 Blöcken ab. Gilt bis 5 km Lücke; die gebauten Städte erscheinen dabei als Umriss auf der Karte, ein Ortsname setzt wie bisher einen anderen Ort hierher.
- Plugin: `/bm stadt hier <x> <z> [radius]` ohne Ort baut zuerst den Anschluss an die nächste gebaute Stadt (Fläche 2·radius × 2·radius in ganzen Etappen), erst ohne Nachbarn die Stelle der Erdwelt. Der Anschluss heißt „<Stadt> Anschluss <Richtung>“, steht mit eigenem Eintrag im Städteverzeichnis und setzt nach einem Neustart an derselben Stelle fort. Die Statusdatei fürs Dashboard enthält dafür die gebauten Städte (höchstens 200).

### Behoben
- Leitstand: Das Pflichtfeld „Welche Stadt?“ (seit 2026-12-18) blockierte im Vorab-Feld auch „Einreihen“ und „Jetzt starten“, und zwar in jeder Welt – auch dort, wo der Stadt-Teil gar nicht zu sehen ist. Ohne Ortsnamen schickte der Browser keine Anfrage (in Chromium nachgeprüft: mit Pflichtfeld 0 Anfragen, ohne 1). Der Name wird jetzt nur noch am Knopf „… hier bauen“ verlangt, und nur, wenn kein Anschluss erkannt ist.

### Geändert
- Dashboard „Echte Stadt hier bauen“: Ortsname ist jetzt Pflicht. Ohne ihn lag die gewählte Stelle der Stadtwelt auf der Erde in der Wildnis, der Server baute richtig nichts – nur kam seine Meldung nie im Dashboard an.
- Stadtbau meldet Fortschritt und Ergebnis („fertig“, „dort steht nichts“, „ließ sich nicht laden“) ins Dashboard (Leitstand → Vera & Bau).

### Behoben
- Minikarte: Beim Betreten entstand die Region nur aus den geladenen Chunks, galt dann als vorhanden und überschrieb beim Speichern die vorab erzeugte Datei – die Karte war danach teilweise schwarz. Jetzt wird die Datei nachgeladen und beim Speichern immer eingemischt.
- Dashboard-Karte: Spieler mit Koordinaten ab 10 Mio. (Minecraft schreibt dann „2.99E7“) erschienen nicht und ließen sich nicht verfolgen.
- Läuft die Host-App als „Rechenknoten“ (Einstellung „Meine Grafikkarte diesem Server zur Verfügung stellen“), sagt das Plugin das jetzt alle 15 min als Warnung samt Abhilfe, statt jede Minute nur „http_403“ zu loggen.

### Neu
- Leitstand-Karte: bis 1:1024 herauszoomen und Knopf „◱ Ganze Karte“ (Taste W). Beim Herauszoomen zeigt die Karte eine Gesamtübersicht der Welt (je Region ein Kleinbild, 1 Punkt = 32 Blöcke) aus einer einzigen Anfrage statt über tausend Einzelregionen; „Ganze Karte“ zeigt das größte zusammenhängende Gebiet, entlegene Regionen am Weltrand bleiben erreichbar.

### Behoben
- Stadtbau: Antwortet ein Overpass-Dienst mit HTTP 200, aber einer HTML-Fehlerseite (gemessen 2026-12-18 bei overpass.kumi.systems), gilt das jetzt als Ausfall – der nächste Dienst wird gefragt und nichts gespeichert. Vorher landete die Seite 30 Tage als Kachel im Zwischenspeicher und die Stadt blieb grüne Fläche. Schon gespeicherte HTML-Kacheln werden verworfen und neu geholt.
- `/bm stadt hier` baut an einer Stelle, an der auf der Erde nichts steht (Wildnis, Meer), nichts mehr, sondern nennt die Stelle (z. B. „61,40° N, 97,84° W“) und wie es mit Ortsnamen geht.

### Neu
- `/bm stadt hier <x> <z> <radius> <Ort>` und im Dashboard das Feld „Welche Stadt?“: setzt den genannten Ort mit seiner Mitte genau an die gewählte Stelle der Stadtwelt.

### Neu
- Stadtwelt: „Echte Stadt hier bauen“ im Vorab-Feld des Leitstands und `/bm stadt hier <x> <z> [radius]` – baut den Ort, der an dieser Stelle der Erde liegt, aus OpenStreetMap (ohne KI). Vorab erzeugen allein legt in der flachen Stadtwelt nur Boden an.
- Leitstand: Vorgenerierung auf der Karte bestimmen – Rechtsklick „Hier vorab erzeugen …“ oder in Leistung „Auf der Karte wählen …“; Radius mit Live-Vorschau, dann einreihen oder sofort starten. Für jede Welt mit Kartendaten (Plotwelt, Weltbau, Stadt …).
- Leitstand-Ebene „Vorab“: laufender Lauf und alle Einträge der Warteschlange als Rahmen auf der Karte.
- Warteschlange anhalten und fortsetzen; angehalten bleibt sie auch über einen Neustart des Dashboards.

### Behoben (Bedienung)
- Radiusfelder der Vorgenerierung lehnten Werte ab, die kein Vielfaches von 16 waren (z. B. 1000).
- Plugin: Das gewollte Verfallen alter Rückgängig-Einträge („zu_alt“) steht als INFO im Log statt als Warnung.

### Behoben
- Mod-Download: Nach einer Zertifikatsverlängerung konnte der Download-Server dauerhaft ausfallen („Address already in use“ beim Neubinden unter Linux). Jetzt wird bis 3 s wiederholt und sonst jede Minute neu versucht.
- Leitstand-Chronik: Gleiche Fehlermeldungen erscheinen höchstens einmal je Minute, die Wiederholungen werden gezählt. Vorher schoben 27 gleiche Zeilen je Vorfall Chat und Kommen/Gehen aus der Chronik.
- Fehlerbild und Chronik: Papers Meldung „Detected unsafe terrain read during worldgen“ (Minecraft-Fehler MC-307918 im Deep Dark, behoben erst in 26.3) gilt als bekannt – eng gefasst auf Sculk-Flecken und Ancient City.

### Neu
- **Warteschlange für die Vorgenerierung (Dashboard):** Unter Leistung → „Welt vorab erzeugen“ reiht „Danach
  einreihen“ weitere Läufe ein; das Dashboard startet den nächsten, sobald der laufende fertig ist. Ein angehaltener
  Lauf oder ein unbekannter Plugin-Stand hält die Schlange an, damit nie ein Lauf einen anderen stumm ersetzt. Vorher
  ging eine Kette nur per Skript auf dem Server.
- **Logbuch (Dashboard):** Unter System → Logbuch steht, wer wann was am Server getan hat – jede Aktion im Dashboard,
  jeder schreibende MCP-Aufruf, Anmeldungen, abgewiesene Zugänge, der Start des Dienstes und der tägliche Neustart der
  Automatik, je mit Ergebnis (ok, abgelehnt, Störung, Fehler). Vorher standen Aktionen nur im Journal des Dienstes und
  als Ereignis im Speicher, ohne Ergebnis und nach einem Neustart weg. Feldinhalte kommen nur aus einer Freigabeliste
  hinein (Spielername, Befehl, Dienst – nie Passwörter, Schlüssel, Adressen oder Texte; bei Einstellungen nur, welche
  geändert wurden). Jede Zeile trägt den Hash der Zeile davor: „Kette prüfen“ (auch im Test-Center und als
  MCP-Werkzeug `logbuch`) findet geänderte, gelöschte und eingefügte Zeilen; stündlich steht der Kettenkopf als
  Gegenprobe im Journal. Suche, Filter nach Weg und „nur Abgelehntes und Fehler“.
- **Wartungsmodus (Plugin und Dashboard):** `/bm wartung an [Grund]` schließt den Server für Spieler, ohne ihn zu
  stoppen: Wer keinen Zugang hat, wird mit dem Grund getrennt, neue Verbindungen werden abgewiesen, die Serverliste
  zeigt „Wartungsmodus“ – auch nach einem Neustart, bis `/bm wartung aus`. Hinein dürfen Operatoren und die Spieler
  auf der Liste (`erlauben`/`verbieten`; wer im Spiel einschaltet und Admins, die dabei online sind, kommen von selbst
  darauf). Im Dashboard unter Minecraft → Server & Spieler mit Grund und Liste; solange er an ist, steht er als Leiste
  auf jeder Seite und als eigene Ampel auf „Heute“, damit ein geschlossener Server nicht vergessen wird. Für Claude:
  `wartung_status` und `wartung_setzen` (jetzt 108 MCP-Werkzeuge), das Lagebild nennt ihn.
- **Ausbauplan:** [docs/ausbauplan.md](docs/ausbauplan.md) – Stand je Bereich, gefundene Schwachstellen und die
  nächsten Schritte für Dashboard, Plugin, KI und Betrieb in Reihenfolge.

### Neu
- **Ausbau mit Modellwahl:** Auf der Ausbau-Seite lassen sich jetzt Modell (Fable 5.2 als stärkstes, Opus 5.5 als
  Vorgabe, Sonnet 5.5 als günstiges) und Denkaufwand (hoch, sehr hoch, maximal) je Lauf wählen. Die Laufkarte zeigt,
  womit gearbeitet wurde. Erlaubt ist nur diese feste Liste – Dashboard und Claude-Anbindung prüfen sie beide.
- **MCP-Ausbau (Dashboard):** 19 neue Werkzeuge (jetzt 105). `lagebild` ist der Einstieg für Claude: Gesamtampel
  und Ampeln wie auf „Heute“, aktive Alarme, geplanter Neustart, Leistungshinweise, offene Fehlermuster,
  Absturzberichte und Grief-Verdacht in einem Aufruf, dazu `weiter_mit` – welche Werkzeuge als Nächstes helfen.
  `werkzeuge_suchen` findet das passende Werkzeug. Was die Seite kann und MCP bisher nicht: Alarmverlauf, KI-Stand,
  von außen erreichbar, Link-Downloader (nur ansehen), Fassung, Ausbau-Läufe (nur ansehen), Spielervergleich,
  Ranglisten, Heatmap, Grief-Einstufung mit denselben Regeln wie der Alarm; Fehlermuster quittieren, Ziel jetzt
  prüfen, Zeitplan-Eintrag jetzt, Wochenbilanz speichern; mit Stufe „voll“ Gegenstände im Chunk entfernen und die
  Automatik einstellen (ohne Webhook-Adresse). `ereignisse` filtert nach Art und liefert nur Neues ab einer id,
  Aufgaben haben eine Fälligkeit, die Notizsuche einen Projektfilter.
- **MCP-Protokoll:** Ressourcen-Vorlagen (`spieler://`, `bericht://`, `absturz://`, `journal://`, `notiz://`),
  neue Ressourcen (Lagebild, Leistung, Wochenbilanz, Baumeister), Ergänzung (`completion/complete`) für Spieler,
  Projekte, Notizen, Absturzberichte, Dienste und Tage, Prompts mit erklärten Argumenten und vier neue
  (spieler_pruefen, leistung_analysieren, neustart_planen, woche_zusammenfassen), Ergebnisse zusätzlich als
  `structuredContent`.
- **MCP-Aufrufprotokoll und Schreibbremse:** MCP & KI zeigt die letzten Aufrufe (Zeit, Zugang, Werkzeug, Dauer,
  Ergebnis – nie die Argumente) und je Werkzeug die Zahl der Aufrufe. Schreibende Werkzeuge sind auf 30 Aufrufe je
  Minute und Zugang gebremst, damit ein entgleister Agent nicht hundert Konsolenbefehle je Minute schickt.

### Neu
- Link-Downloader: Untertitel (Deutsch/Englisch) als .srt mitladen und Livestreams von Anfang an aufnehmen
  (wartet bis zu 5 min auf einen gleich beginnenden Stream).
- Link-Downloader: fertige Downloads werden nach einstellbarer Zeit (Standard 7 Tage, „nie“ möglich) automatisch
  gelöscht; dazu „Alle fertigen jetzt löschen“. Laufende bleiben immer unberührt.
- „yt-dlp und deno aktualisieren“: deno kommt jetzt mit, geprüft gegen die SHA-256, die GitHub zum Release ausweist.

### Neu
- **Downloads (Werkstatt):** Jeden Link laden – Videos, Livestreams, Seiten mit eingebettetem Video, direkte Dateien
  und HLS/DASH – mit yt-dlp auf dev01, danach im Browser herunterladen. Qualität (beste, bis 1080p/720p, nur Ton als
  mp3) und Höchstdauer (Livestreams werden höchstens so lange aufgenommen) wählbar, Fortschritt live, Anhalten und
  Löschen. Jeder Download läuft als eigene, abgeschottete systemd-Einheit (512 MB, niedrige Priorität, kein Zugriff
  aufs Heimnetz). yt-dlp liegt unter /opt/yt-dlp und wird per Knopf nur ersetzt, wenn Signatur und Prüfsumme stimmen.
- **Ausbau mergen im Dashboard:** Fertige Läufe mit Pull Request haben einen Knopf „Mergen“. Die Claude-Anbindung
  mergt nur, wenn der PR offen ist, zum Zweig des Laufs gehört, GitHub ihn als konfliktfrei meldet und alle Prüfungen
  grün sind – und genau den geprüften Stand (Squash). Damit geht der ganze Weg Wunsch → PR → Merge → Einspielen im
  Dashboard, ohne GitHub zu öffnen.
- **Plugin einspielen per Knopf:** GitHub legt nach jedem Merge auch das geprüfte Plugin-JAR ab. Auf der Ausbau-Seite
  zeigt die Karte „Plugin auf dev01“, was auf dem Server liegt und was auf main neu ist; „Plugin einspielen“ holt das
  JAR (Prüfsumme von GitHub, im Artefakt und plugin.yml „Baumeister“ geprüft), legt es über den Plugin-Weg des
  Helfers nach plugins/ und startet Minecraft wahlweise in 60 s oder 5 min mit Ansage neu – oder erst beim nächsten
  Neustart. Die alte Fassung bleibt in der Plugin-Sicherung.
- **Ausbau auch fürs Plugin:** Der Cloud-Agent darf jetzt neben dem Dashboard auch das Baumeister-Plugin erweitern und
  baut und testet es im Container (`bash lib/holen.sh && mvn -q package`). Dafür erreicht der Container zusätzlich die
  gepinnten Quellen der Server-APIs; die bestehende Umgebung wird beim nächsten Lauf selbst nachgezogen. Plugin-
  Änderungen spielt nach dem Merge weiter jemand von Hand ein – „Einspielen“ kennt nur das Dashboard.
- **Plugin auf GitHub geprüft:** Jeder Pull Request baut jetzt auch das Baumeister-Plugin und lässt alle Tests laufen
  (Workflow „Plugin“, gut 1 min). `lib/holen.sh` holt die Server-APIs dafür aus öffentlichen Quellen und prüft jede
  Datei per SHA-256 gegen den belegten Stand; lokal genügt dasselbe Skript statt Zusammensuchen von Hand.
- **Übersicht mit Ampeln und Trend:** „Heute auf dev01“ zeigt oben eine Gesamtampel und je Bereich (Minecraft, Takt,
  Rechner, Platten, Alarme, von außen) einen Chip mit Satz, der zur passenden Seite führt. Die Schwellen folgen denen
  der Automatik, damit Ampel und Alarm nie widersprechen; fehlende Daten sind grau statt rot. Darunter der **Vergleich
  bis jetzt** – Spielerstunden, Spitze, TPS, Antwortquote und CPU heute gegenüber gestern und demselben Wochentag
  letzte Woche, jeweils von 0 Uhr bis zur jetzigen Uhrzeit (sonst sähe jeder Vormittag wie ein Einbruch aus). Der
  Verlauf hält dafür 8 statt 7 Tage; die Heatmap zeigt weiter genau eine Woche.
- **Robuster:** Ein Test schickt jeder GET- und POST-Route Müll (Pfade, Überläufe, Steuerzeichen, kaputte Escapes)
  und leere Formulare – keine antwortet mit einem internen Fehler. Formulare mit mehr als 1000 Feldern werden vor dem
  Zerlegen abgelehnt (413), Regionskoordinaten der Karte geprüft (400 statt int-Überlauf). Neu bestätigungspflichtig
  (frische Anmeldung oder Schlüssel): Operator geben, Konsolenbefehle im Zeitplan, Knoten freigeben, Gegenstände
  entfernen und neue Erreichbarkeits-Ziele.
- **Bedienung für alle:** Reiterleisten mit Pfeiltasten (Pos1/Ende) und `aria-selected`, **Alt+1…4** wechselt den
  Bereich, **?** zeigt alle Tastaturkürzel, Sprunglink „Zum Inhalt springen“, sichtbarer Fokus auch an Textfeldern,
  Links und Karten, jedes Formularfeld mit Namen für Bildschirmleser (37 Felder hatten nur einen Platzhalter),
  Symbol-Knöpfe (◎ ✕ ✎) heißen wie ihr Tooltip, Fehlermeldungen als `role=alert`. Ein schmaler **Ladebalken** zeigt
  Anfragen über 400 ms. Fehlermeldungen sind Sätze statt Pfaden („Datei fehlt: config.yml – läuft der
  Minecraft-Server mit dem Baumeister-Plugin …?“ statt „/srv/minecraft/plugins/Baumeister/config.yml“) und je
  HTTP-Status verständlich. Handy: Kopf und Unterreiter in einer wischbaren Zeile, Kacheln zweispaltig, größere
  Tippflächen; `prefers-reduced-motion` schaltet Animationen ab. Der Live-Feed fragt außerhalb des Leitstands nur
  noch alle 7,5 statt 2,5 s. Ein Test prüft die Seite selbst (Beschriftungen, keine Inline-Stile, kein HTML aus
  Zeichenketten, jede gesuchte Element-ID existiert).
- **Werkstatt, KI und Ausbau bequemer:** Notizsuche mit mehreren Wörtern (alle müssen vorkommen, auch in
  verschiedenen Zeilen), Trefferzahl je Notiz, höchstens 5 Zeilen je Notiz (eine lange verdrängt nicht mehr alle
  anderen), Projektfilter, **Markdown-Vorschau** (ohne innerHTML, Links bleiben Text), Zeichenzähler und Warnung beim
  Schließen mit ungespeicherten Änderungen. Aufgaben mit **Fälligkeit** (überfällige oben und rot), Suche, Ansicht
  „nur hohe Priorität / nur überfällige“ und Bearbeiten direkt in der Karte statt im Browser-Dialog. Ablage mit
  Suchfeld. KI-Seite: mehrzeilige Eingabe (Enter sendet, Umschalt+Enter neue Zeile), Antworten kopieren, Gespräch
  **als Notiz speichern**, Gespräch übersteht Neuladen im selben Tab. Ausbau: Zeichenzähler, Vorlagen für Wünsche,
  Filter der Läufe (laufend / mit / ohne Pull Request) mit Gesamtkosten, und ohne laufenden Agenten fragt die Seite nur
  noch alle 30 statt 10 s nach.
- **Automatik übersichtlicher, mit Alarmverlauf und echtem Webhook-Test:** Oben ein Überblick – aktive Alarme mit
  lesbaren Namen, wann der tägliche Neustart und der Tagesbericht als Nächstes laufen, ob die letzte Meldung beim
  Webhook ankam. Die Alarmgrenzen stehen gruppiert (Server, Rechner, Grief) mit Einheiten. Der **Alarmverlauf**
  (`alarmverlauf.json`, 300 Ereignisse, übersteht Neustarts) zeigt Eintreten und Erholung mit Dauer, offene Alarme mit
  „seit …“, Filter nach Alarm und eine 7-Tage-Statistik („Platte /srv 3× (2 h 10 min)“). **Testmeldung** wartet jetzt
  bis 10 s auf den Dienst und sagt, was passiert ist (zugestellt mit HTTP-Status, 404 = Adresse prüfen, Verbindung
  abgelehnt, DNS, TLS) – vorher ging sie still in den Hintergrund. Höchstens ein Test je 10 s, nur an die gespeicherte
  Adresse.
- **Spielerbuch und Wochenbilanz mit Wochenwerten:** Das Dashboard merkt sich einmal am Tag den Stand jedes Spielers
  (Spielzeit, Abbau, Strecke, Monster, Tode, Fortschritte; `spielerstand.json`, 35 Tage). Daraus: **Ranglisten** „für
  immer“ und „diese Woche“ im Spielerbuch und in der Wochenbilanz, Spielzeit dieser Woche je Spieler („Wer war da?“
  sortiert nicht mehr nach Gesamtspielzeit, wo Veteranen jeden Neuen schlagen) und Spielzeit gegenüber der Vorwoche.
  Profile zeigen den **Platz je Kategorie**, Raten je Spielstunde gegen den Median des Servers, einen **Spielertyp**
  (Bergmann, Entdecker, Kämpfer, Handwerker, Allrounder, Neuling) und die letzten 7 Tage; „Vergleichen mit …“ stellt zwei
  Spieler nebeneinander. Filter „in den letzten 7 Tagen da“ / „gerade online“, Spielerkarten per Tastatur öffnen.
- **Leistung und Grief-Wache mit Einschätzung:** Die Leistungsseite sagt, was auffällt und was zu tun ist – Lag mit
  Ursache (voller Chunk mit Knopf „Gegenstände entfernen“, bei Dorfbewohnern „im Leitstand zeigen“), einzelne lange
  Ticks, Hänger über 1 s (→ Fehlerbild), Heap fast voll oder stetig wachsend, Speicherbereinigung, steigende
  Rechenzeit, zu viele Chunks je Spieler (→ server.properties), langsame Leitung einzelner Spieler. Unter der Kurve
  steht die letzte Stunde in Zahlen (Mittel, längster Tick mit Uhrzeit, tiefste TPS, Heap je Stunde). Die Grief-Wache
  stuft jeden Spieler ein (verdächtig ab der Grenze des Grief-Alarms je Stunde, beobachten bei Abbau ohne Bauen oder
  vielen Kistenentnahmen, vertraut für Ops und Ausnahmen), nennt die Gründe und einen Vorschlag, filtert auf
  „nur auffällige“ und zeigt den **Verlauf** der stündlichen Auswertungen als Säulen mit Grenzlinie.
- **Leitstand flüssiger und sparsamer:** Kartenregionen kommen mit ETag – nach 60 s fragt der Browser nach und bekommt
  304, solange das Plugin die Region nicht neu geschrieben hat (kein Entpacken und Schattieren auf dem Server).
  Regionen werden über eine Farbtabelle gezeichnet (ein Zugriff je Punkt statt Rechnung je Farbkanal), die Heatmap
  rechnet ihren Höchstwert einmal beim Laden statt in jedem Bild. Spielerpositionen (zwei RCON-Befehle je Spieler) fragt
  die Karte nur noch ab, wenn jemand online ist, die Plugin-Statusdatei jeden dritten Takt (außer während einer
  Baustelle). Neu: **Entfernung messen** (Kontextmenü), Koordinaten unter dem Zeiger mit Chunk und Region, Hinweis
  beim Überfahren der Heatmap, Menü per Taste **M** ohne Maus, und auf dem Handy klappen die Ebenen ein.
- **Wochenbilanz:** neue Dashboard-Seite unter *System* (und MCP-Werkzeug `wochenbilanz`): die letzten sieben Tage
  mit Spielerstunden, Spitze, aktiven und neuen Spielern, Antwortquote des Servers, TPS mit Spielern, schlechtester
  Stunde, längster Zeit ohne Antwort und den Bauten der Woche, dazu Säulen je Tag. **Auszeichnungen** nach festen,
  nachrechenbaren Schwellen (z. B. „Eiserner Takt“ ab 19,5 TPS mit Spielern, „Nachteulen“ ab 25 % Spielzeit zwischen
  0 und 5 Uhr) und die **ruhigste Stunde** für den täglichen Neustart. „Als Notiz speichern“ legt die Bilanz als
  Markdown ins Projektgedächtnis. Alles aus Daten, die das Dashboard schon hat – keine neuen Dateien, kein RCON.
- Weniger Last im Hintergrund: Ein offener Dashboard-Tab fragt den Serverzustand nur noch auf Übersicht, Server &
  Spieler, Dienste und Leitstand (und während ein Neustart angesetzt ist) alle 5 s ab, sonst alle 15 s. Jede Abfrage
  startet systemctl und fragt RCON – auf Seiten wie Notizen oder Konto war das zwei Drittel umsonst.
- Ausbau: Endet ein Lauf des Cloud-Agenten, kommt ein Hinweis im Dashboard (Live-Feed „🛠“) und eine
  Webhook-Meldung mit dem Link zum Pull Request bzw. dem Grund, warum keiner entstand.
- **Einspielen nach dem Merge:** Der neue Workflow „Prüfen“ baut und testet Dashboard und Claude-Anbindung bei
  jedem Pull Request und legt auf main das Dashboard-JAR samt SHA-256 ab. Auf der Ausbau-Seite zeigt das Dashboard,
  welcher Commit läuft und was auf main neu ist; „Einspielen“ holt genau dieses JAR (nur Läufe auf main, Prüfsumme
  von GitHub, Prüfsumme im Artefakt, Manifest – dreifach geprüft: Anbindung, Dashboard, Helfer), sichert die
  Vorfassung (die drei neuesten bleiben) und startet das Dashboard neu. „Vorige Fassung zurück“ holt sie wieder.
- **Dashboard ausbauen mit Claude:** Unter *MCP & KI → Ausbau* einen Wunsch eintippen – ein Claude-Agent arbeitet
  in Anthropics Cloud (Managed Agents) am Repo, baut, testet und öffnet einen Pull Request. Kosten aus dem
  Claude-Guthaben mit harter Obergrenze je Lauf (1–50 USD, vorher im Monatsbudget reserviert), ein Lauf zur Zeit,
  Anhalten jederzeit, Nachrichten des Agenten und Kosten live im Dashboard. Auf den Server kommt nichts ohne Merge.
  Das GitHub-Zeichen wird im Dashboard hinterlegt (Helfer, 0600 root) und ist im Container nie sichtbar.
- **Sicherungs-Alarm:** Ist die neueste Sicherung älter als 36 Stunden (einstellbar) oder gibt es keine, meldet die
  Automatik das – geprüft alle 10 Minuten. Ist der Helfer nicht erreichbar, gibt es kein Urteil statt eines Fehlalarms.
- Leistungsseite: **Verbindungen** – Ping je Spieler mit Ampel (gut ≤ 80 ms, mittel ≤ 200 ms), schlechteste zuerst.
  So sieht man, ob „es ruckelt“ an der Leitung eines Spielers liegt oder am Server.
- **Dashboard als Web-App:** Manifest und Icons (192/512, maskable fürs Android-Startbild), Theme-Farbe – im Handy-
  Browser „Zum Startbildschirm hinzufügen“ öffnet das Dashboard danach ohne Browserleiste mit eigenem Symbol. Icons
  erzeugt `dashboard/tools/icons.py` aus der Optik des Favicons (ohne Pillow).
- **Neue Spieler:** Wer zum ersten Mal auf den Server kommt, erscheint im Live-Feed als „🆕 Neuer Spieler“ (Filter
  „Kommen/Gehen“) und geht an den Webhook. Bekannte Spieler stehen in `bekannte-spieler.txt` im Zustandsordner, beim
  ersten Start aus `usercache.json` befüllt – Stammspieler gelten also nie als neu.
- Leitstand: Kartenebene **Last** – Hotspots als Kreise (Größe nach Objektzahl, rot ab 200, Klick öffnet die
  Leistungsseite) und der Bereich einer laufenden Vorgenerierung als Rahmen mit Fortschritt. Die Karte selbst füllt
  sich bei einer Vorgenerierung von allein (die Minikarte liest jeden Chunk beim Entladen).
- **Takt-Alarm mit Ursache:** Liegt die Rechenzeit je Tick drei Messungen in Folge über der Grenze (Vorgabe 40 ms,
  nur mit Spielern online), meldet die Automatik das samt dem Chunk mit den meisten Objekten.
- Schutz-Seite: Kicken und Bannen direkt an jeder Spielerkarte.
- Übersicht: Kachel **Server-Takt** unter „Heute auf dev01“ (TPS, Rechenzeit je Tick, Fortschritt einer laufenden
  Vorgenerierung); ein Klick öffnet die Leistungsseite.
- **Grief-Alarm:** Die Automatik wertet CoreProtect alle 15 Minuten aus, solange jemand online ist. Wer kein Op ist
  und in der letzten Stunde mindestens 500 Blöcke abgebaut hat, löst einen Alarm aus (Hinweis auf jeder Seite, Webhook,
  „erledigt“, sobald er darunter fällt). Grenze und Takt sind auf der Automatik-Seite einstellbar.
- **Grief-Wache:** neue Dashboard-Seite „Schutz“ und `/bm protokoll [stunden]`: je Spieler, wie viel er abgebaut,
  gesetzt, benutzt und aus Kisten genommen hat, wann zuletzt, und wo am meisten (Sprung in den Leitstand). Das Plugin
  wertet die SQLite-Datenbank von CoreProtect nur lesend aus (7 Tage auf dev01: 1,4 s). „Zurücksetzen“ und
  „Wiederherstellen“ rufen `co rollback/restore u:<name> t:<h>h r:#global` auf – nur nach frischer Bestätigung.
  Bereits Zurückgesetztes zählt nicht mehr, so sieht man das Ergebnis. MCP: `schutz_protokoll`, `schutz_auswerten`,
  `schutz_zuruecksetzen`.
- **Welt vorab erzeugen:** `/bm vorgenerieren <welt> <radius> [x z] [mitspielern]` (und im Dashboard auf der
  Leistungsseite) erzeugt Chunks im Hintergrund in einer Spirale um die Mitte, damit Spieler später ohne Nachlader
  laufen. Läuft nur, solange niemand online ist, pausiert bei Last (letzter Tick über 60 ms) oder knappem Heap,
  überspringt schon Erzeugtes und setzt nach einem Neustart fort. Fortschritt, Tempo und Restzeit im Dashboard;
  MCP-Werkzeug `welt_vorgenerieren`. Gemessen auf dev01: etwa 8 neue Chunks/s bei MSPT 1–2 ms.
- **Leistung im Dashboard:** neue Seite mit TPS, Rechenzeit je Tick (MSPT, Mittel/95 %/max, Ampel nach 50-ms-Budget),
  Hängern, Heap und GC, Verlauf der letzten Stunde (MSPT, TPS, Heap, Objekte, mit Zeiger), Chunks und Objekten je Welt
  und den **Hotspots** – den Chunks mit den meisten Objekten samt häufigster Art. Ein Klick zeigt den Chunk im
  Leitstand (markiert), „Gegenstände weg“ räumt herumliegende Items in diesem Chunk ab. Das Plugin schreibt dafür alle
  5 s `dashboard-leistung.json` (Hotspots alle 30 s, Zähldauer wird mitgemessen); MCP-Werkzeug `server_leistung`.
- **Leitstand neu gebaut:** Karte als Bühne mit Glas-Bedienelementen und einer Seitenleiste mit Reitern (Spieler,
  Vera & Bau, Chronik, Live). Weiches Zoomen und Fliegen, Zoom-Knöpfe, Vollbild (F), Tastatur (Pfeile, +/−, 0, G, H),
  Doppelklick-Zoom, Zwei-Finger-Zoom und Langdruck auf dem Handy, Hinweis beim Überfahren der Marker,
  Kontextmenü (hier bauen, Vera herschicken, zentrieren, Koordinaten kopieren), Koordinaten unter dem Zeiger,
  Maßstab, Gitter (Regionen/Chunks), Verfolgen-Chip. Ansicht, Ebenen und Reiter bleiben über Neuladen erhalten.
  Live-Feed mit Filtern (Chat, Kommen/Gehen, Probleme, Dashboard) und Scroll-Pause samt „Neue Meldungen“-Knopf;
  Vorschläge für Bauaufträge.
- **„Heute auf dev01“:** Kopf der Übersicht mit Spielern heute, Bauten (davon mit Claude), Claude-Kosten im Monat,
  Alarmen und **Erreichbarkeit von außen** – öffentliche IPv4 von der FRITZ!Box (UPnP, nur im Heimnetz), Server-Ping
  durch die Portfreigabe und Prüfung, ob der DDNS-Name auf die aktuelle Adresse zeigt. MCP `server_heute`.
- **Weltsteuerung:** Tageszeit, Wetter und 24 Spielregeln (snake_case wie in 26.2, nur was der Server kennt) per Klick;
  MCP `welt_regeln`, `welt_steuern`.
- **Karte mit Ebenen:** Spieler, Vera, Bauten und eine Heatmap der Bewegungen der letzten 24 h ein- und ausschalten.
- **Claude-Kosten je Tag:** Die Claude-Anbindung führt den Verbrauch je Tag, die KI-Seite zeigt ihn als Säulen.
- **Bauchronik übersteht Neustarts** (dashboard-chronik.json im Plugin-Ordner).
- **Bauchronik:** Das Plugin merkt sich die letzten 30 Aufträge (wer, was, wo, Ergebnis, Blöcke, wer gerechnet hat:
  lokal, Claude, Knoten oder ohne KI) und gibt sie über die Statusdatei ans Dashboard – Liste im Leitstand, fertige
  Bauten als Punkte auf der Karte.
- **Fehlerbild quittieren:** bekannte Muster ausblenden, bis sie nach der Quittung wieder auftreten.
- **Claude-Alarme:** Automatik meldet Budget ab 80 % und Fehler des Claude-Wegs im Baumeister (Feed und Webhook).
- **Claude API für den Baumeister (optional):** `claude.modus` aus / ersatz (nur wenn kein lokales Modell antwortet) /
  immer, optional auch für Vera. Pläne von Claude bekommen einen größeren Rahmen (bis 250 Schritte, 800 000 Blöcke,
  380 Blöcke je Richtung – einstellbar), damit gehen riesige Bauten. Der Weg führt über die Claude-Anbindung auf dem
  Server (eigenes Zeichen nur für Pläne, Monatsbudget, gestreamt bis 64 000 Token). Schalter im Dashboard unter KI.
- **Vera und Baustelle im Dashboard:** Statusdatei des Plugins (`dashboard-status.json`, alle 5 s, nur bei Änderung)
  zeigt Vera je Spieler und den laufenden Bau auf der Weltkarte. `/bm vera <spieler> komm|warte|folge|sag|geh|bau`
  steuert sie; Bauauftrag per Klick auf die Karte, Höhe `boden` = oberster Block. MCP: baumeister_status,
  vera_steuern, baumeister_bauen.
- **Dashboard-Anmeldung mit YubiKey (FIDO2/WebAuthn):** Sicherheitsschlüssel registrieren und ohne Passwort anmelden
  (PIN + Berührung), auf Wunsch nur noch mit Schlüssel. Heikle Aktionen (Deploy, server.properties, Aufräumen,
  Updates, Zugänge) verlangen eine Bestätigung aus den letzten 15 Minuten. Dazu Sitzungsliste mit Beenden und ein
  Anmeldeprotokoll; Fehlversuche erscheinen im Live-Feed. Prüfung ohne Bibliothek (CBOR, COSE ES256/EdDSA/RS256).
- **Dashboard-Pflege:** Seite System → Speicher (Bereiche, Welt je Dimension, die 15 größten Dateien, freier Platz)
  mit Aufräumen alter Logs und Plugin-Sicherungen (Mindestalter 7 Tage, die neueste Sicherung bleibt); Minecraft →
  Fehlerbild (Warnungen und Fehler aus dem Log zu Mustern gebündelt, Absturzberichte lesen); Minecraft →
  server.properties (24 freigegebene Werte, Geheimnisse verborgen, RCON/Ports/online-mode gesperrt – der Helfer prüft
  das selbst noch einmal); Übersicht → „Wann wird gespielt?“ (Wochentag × Stunde, ruhigste Stunde für Neustarts).
  MCP: speicher, aufraeumen, log_fehlerbild, absturzberichte, absturzbericht_lesen, aktivitaet, server_eigenschaften, <!-- umlaut-ok -->
  server_eigenschaft_setzen.
- **Bewegungsspuren im Leitstand:** Wer verfolgt wird, zieht eine Linie über die Karte (letzte 2 h, ältere Punkte
  blasser) und zeigt die gelaufene Strecke. Spuren 24 h, alle 15 s, nur bei Bewegung; MCP `spieler_spur`.
- **Zeitplan in der Automatik:** eigene Ansagen und Konsolenbefehle täglich zu einer Uhrzeit oder alle N Minuten,
  an/aus, „Jetzt“ zum Testen. Ansagen ab Werk nur, wenn jemand online ist; stop/restart/reload gesperrt (dafür gibt
  es den Neustart mit Vorlauf). MCP `zeitplan_setzen`, `zeitplan_entfernen`.
- **Plugin-Deploy über das Dashboard:** neue Seite Minecraft → Plugins (Liste mit Version, SHA-256, geladen) und
  Einspielen eines Plugin-JARs aus der Ablage mit Prüfung, Sicherung der alten Fassung und Neustart mit Ansage;
  vorige Fassung per Klick. MCP: plugins_liste, plugin_einspielen, plugin_vorige_fassung – Deploy aus Claude Code in
  drei Schritten.
- **Dashboard-Automatik:** täglicher Minecraft-Neustart mit Ansage (ab Werk aus), täglicher Tagesbericht ins
  Projektgedächtnis, Alarme mit Hysterese (TPS, Platte, RAM, Dienste, Erreichbarkeit) und Benachrichtigung per
  Discord/ntfy/JSON-Webhook. MCP: Ressourcen (Notizen, Status, Ereignisse, Bericht), Prompts und die Werkzeuge
  bericht_heute, bericht_speichern, automatik.
- **MCP-Werkzeugkasten:** 57 Werkzeuge in drei Stufen (lesen, verwalten, neu: voll) mit MCP-Hinweisen für
  zerstörerische Aufrufe – Journal, Firewall, Sicherheits- und Datenbankprüfung, Logsuche über gepackte Logs,
  Spielerprofil, Plugin-Einstellungen lesen/setzen, Knoten, Mod-Links, Sicherung, Neustarts mit Ansage, Pakete,
  DNS/TLS/HTTP/Port-Prüfung (gebremst). Die Seite MCP-Zugänge zeigt fertige Befehle für Claude Code und Claude Desktop
  und listet alle Werkzeuge.
- **Dashboard-Spielerbuch:** Profile aller Spieler aus Vanilla-Statistik, Fortschritten, usercache und Essentials
  (Spielzeit, zuletzt online, Tode, Kills, Strecke, Abbau, Geld, Ort beim Abmelden), Ranglisten und Profilansicht mit
  Aktionen; Befehlspalette findet jeden Spieler. MCP: spielerbuch.
- **Dashboard-Leitstand:** Weltkarte aller Welten aus den Minikarten-Daten des Plugins (ohne einen Chunk zu laden),
  Spieler live auf der Karte, Live-Feed aus dem Server-Log mit Hinweisen (Betreten, Chat, Start/Stopp, Lags, Fehler),
  Chat an alle, 7-Tage-Verlauf (CPU, RAM, Spieler, TPS) und eine Befehlspalette (Strg+K). MCP: ereignisse,
  spieler_positionen.
- **Dashboard-Werkstatt:** neuer Bereich mit Projektgedächtnis (Notizen je Projekt, Suche, alte Fassungen bleiben),
  Aufgaben-Board, Ablage für Builds und Releases (Upload per Seite oder `curl -T` aus Claude Code, SHA-256,
  Download-Links 1 h) und Erreichbarkeit eigener Dienste. Alles auch als MCP-Werkzeuge (jetzt 18), damit Claude auf
  jedem Gerät dasselbe Gedächtnis, dieselben Aufgaben und dieselbe Ablage nutzt. Navigation: System, Minecraft,
  Werkstatt, MCP & KI.
- **Dashboard als Verwaltungsschicht:** neue Reiter Plugin (alle Einstellungen aus config.yml mit Erklärung, speichern
  mit Sicherung und Neuladen), Mods (Modpaket ansehen, Download freigeben, Link für einen Spieler), Knoten (eigene
  Rechner und Mitspieler-PCs am Relay, gesammelte Leistung, freigeben/entziehen) und KI (Claude API mit Monatsbudget
  über den neuen Dienst `claude-anbindung/`, oder die eigenen Rechner). Im Konto: Gerät 90 Tage merken, MCP-Zugänge
  für Claude Code, Test-Center für Sicherheit, Datenbanken und API. Neu im Plugin: `/mods link <spieler>` (Admin/
  Konsole) erzeugt einen Download-Link für jemanden, der nicht im Spiel ist.
- **Server-Dashboard (`dashboard/`):** Weboberfläche im Heimnetz (`https://<server>:8443/`), um den Linux-Server und
  den Minecraft-Server ohne SSH zu verwalten: CPU/RAM mit Verlauf, Platten, Temperatur, Dienste mit Journal, Updates,
  Sicherungen, Neustart des Rechners; Minecraft starten, neu starten und stoppen mit Vorlauf und Ansage im Spiel,
  Spieler kicken/bannen/Operator/Whitelist, Nachricht an alle, Live-Konsole mit Befehlen über RCON. Ein Zugang
  (PBKDF2), Sperre bei Rateversuchen, CSRF-Schutz, root nur über einen Helfer mit fester Aktionsliste. Einrichtung:
  `dashboard/einrichten.sh`, siehe [dashboard/README.md](dashboard/README.md).
- **Rechenknoten – Grafikkarten von Mitspielern:** Mitspieler stellen ihre Grafikkarte (NVIDIA, AMD, Intel, auch
  integrierte Grafik) über die Baumeister-App bereit: „Meine Grafikkarte diesem Server zur Verfügung stellen“, dann
  `/bm knoten anmelden <fingerabdruck>` im Spiel, ein Admin gibt mit `/bm knoten freigeben <spieler>` frei
  (`/bm knoten` zeigt, wer mitrechnet, `/bm knoten entziehen <name>` trennt). Das Relay verteilt Baupläne nach
  gemessener Leistung auf alle freien Rechner – mehrere Aufträge laufen parallel. Ein Knoten bekommt nur Baupläne von
  Spielern ohne Admin- und Gefahr-Recht, nie Vera, Sprache, Stadt oder Admin-Bauten; solche Pläne bauen höchstens bis
  „Inhalte“. Die App im Knotenmodus leitet nur Rechenaufträge weiter, ein fremder Server kann nicht mithören. Neu in
  der Konfiguration: `fernverbindung.knoten` (Plugin), `knoten.*` und `knoten.datei` (Relay), Recht
  `baumeister.knoten`.
- **Rechenknoten-Statistik:** `/bm knoten top` zeigt, welcher Mitspieler-PC wie viele Baupläne gerechnet hat
  (fertig, nachgebessert, verworfen, Token/s). Der Besitzer bekommt im Spiel einen Dank, der Auftraggeber erfährt den
  PC. Nach `fernverbindung.knoten.entzug-nach-fehlschlägen` (3) unbrauchbaren Plänen in Folge wird ein Knoten
  automatisch entzogen. Den eigenen PC lehnt `/bm knoten freigeben` mit klarer Meldung ab, statt still zu scheitern.
- **Bewohner bauen in Baufeldern:** Mit `stadtleben.bauen.an: true` (zusätzlich `stadtleben.weltänderung: true`)
  bauen Bewohner in Feldern, die ein Admin mit `/bm stadtleben feld bauen <name> an` freigibt, nach und nach Zaun,
  Laterne, Gartenbeet, Marktstand, Brunnen oder Hütte – sichtbar Block für Block über die Bau-Pipeline des
  Baumeisters, jeder Block mit Rechteprüfung im Namen eines Admins (immer, auch bei `bau.rechte-prüfen: false`), nie
  über Bestehendes. Je Feld ein Bau zur Zeit, höchstens `bauen.je-feld` (4) Bauten, `bauen.pause-minuten` (3)
  dazwischen. Bewohner-Bauten haben einen eigenen Rückgängig-Stapel: `/bm stadtleben feld rückgängig <name>`; der
  Stapel des Admins bleibt unberührt. Spieleraufträge gehen vor und beenden einen laufenden Bewohner-Bau. Fertige
  Bauten werden Arbeitsorte. Vorgabe: aus.
- **Bewohner wie Spieler:** Stadtleben-Bewohner stehen mit Name, Kopf, Ping und Spielmodus in der Tab-Liste
  (PacketEvents 2.14.0 im Plugin, verschoben und gepinnt), reden als „<Lotte> …“, kommen und gehen mit gelber
  Zeile (abschaltbar mit `stadtleben.kommen-gehen-melden`), tragen Ausrüstung je Beruf, schwingen bei der Arbeit
  den Arm und schleichen gelegentlich. Kennt PacketEvents die Serverfassung nicht, bleiben sie Mannequins ohne
  Tab-Eintrag, mit einer Logzeile. Für Server-Ping, Schlaf und Rechte zählen sie nicht. Das Plugin-Jar wächst
  dadurch von 2,4 auf 8,2 MB.
- **Gedächtnis der Bewohner:** höchstens 20 kurze Fakten je Bewohner, Ablauf nach 7 Tagen, Spieler nur unter
  Pseudonym. Löschen mit `/bm stadtleben vergessen [bewohner]` (nur Admin).

- **Bewohner benutzen Dinge wie Spieler:** Sie öffnen Holz- und Kupfertüren, Tore und Falltüren auf dem Weg und
  schließen sie hinter sich, aber nur wo Interagieren erlaubt ist (WorldGuard kann es verbieten, dann bleibt die Tür
  zu); Eisentüren öffnen sie nie. Nachts schlafen sie in einem freien Bett nahe ihrer Wohnung und stehen auf, wenn
  ein Spieler das Bett will; Spieler-Schlaf und Nachtüberspringen bleiben unberührt. Mittags sitzen sie auf
  Treppenstufen und Plattenbänken, bei der Arbeit stehen sie am Block ihres Berufs mit Armschwung, Geräusch und
  Partikeln. Einzige Weltänderung ist der Türzustand, Behälter bleiben zu. Abschaltbar über `stadtleben.nutzen.*`.

- **Bewohner folgen auf Zuruf:** „Lotte, komm mit“ oder „folge mir“ – sie gehen hinter dem Spieler her; „bleib hier“
  oder „geh nach Hause“ beenden es. Folgen endet von selbst nach 10 Minuten, beim Weltwechsel oder wenn der Spieler
  geht. Mittags finden sich Bewohner in Gruppen von 2 bis 4 zusammen und reden dort.
- **Arbeitsfelder:** `/bm stadtleben feld setzen <name> <radius>`, `feld entfernen <name>`, `feld liste` (nur Admins).
  Mit `stadtleben.weltänderung: true` (Vorgabe aus) ernten Bauern dort reife Feldfrüchte und pflanzen nach, Holzfäller
  fällen natürliche Bäume und setzen Setzlinge, Gärtner legen Pfad und Blumen an. Jede Änderung läuft über die
  Bau- und Abbau-Ereignisse im Namen des Admins, der das Feld gesetzt hat (WorldGuard und PlotSquared können sie
  verbieten, CoreProtect protokolliert sie), höchstens `stadtleben.feld-blöcke-je-minute` (Vorgabe 20). Ernte kommt
  in die Kiste an der Feldmitte. Behälter und Redstone fassen sie nie an.

### Geändert
- Fehlerbild: Papers Update-Hinweis („2 releases behind … 26.3“ samt Sternchenrahmen) gilt als **bekannt und
  gewollt** (Entscheidung, auf 26.2 zu bleiben) und ist von selbst ausgeblendet, mit Grund statt Quittier-Knopf. Nur
  WARN aus Papers Update-Thread mit genau diesem Text; ERROR und andere Quellen nie.
- Der Root-Helfer des Dashboards gibt jeder Datei, die er schreibt (config.yml, server.properties, Plugin-Jars), den
  Besitzer ihres Ordners. So kann der Minecraft-Server unter einem eigenen Benutzer statt als root laufen.
- Das Dashboard lädt schneller: app.js kommt gzip-komprimiert (89 KB → 25 KB), feste Dateien werden per ETag nur
  neu geladen, wenn sie sich geändert haben. Antworten mit Geheimnissen bleiben unkomprimiert (BREACH).
- **Bewohner reden mit Zusammenhang:** Sie beziehen Tageszeit, Wetter, einen Bau in der Nähe, wer dabei ist und die
  letzten vier Sätze des Gesprächs ein; bei einer Begegnung antwortet der zweite auf den ersten. Ohne KI sagen sie
  361 feste Sätze statt 28, je nach Beruf, Charakter, Tageszeit, Wetter und Anlass, ohne kurze Wiederholungen.
- **Bewohner bleiben nicht mehr hängen:** Feststecken wird stufenweise gelöst (neu planen, ausweichen mit Sprung,
  Umweg); Teleport nur noch als letzter Ausweg und nie, wenn ein Spieler hinsieht. Wasser, Lava und hohe Kanten
  meiden sie. Gemessen mit 12 Bewohnern im Parcours (Spigot 1.21.11, 10 min): Teleports je Bewohner-Stunde 18,8 → 0.
- Bewohner-Chat vorher grün „[Lotte, Bäckerin] …“, jetzt im Spielerformat.
- Ist die Baumeister-App länger aus, erinnert das Log seltener daran: erste Stunde alle 15 Minuten, bis zu einem Tag
  stündlich, danach alle 6 Stunden. Vorher blieb es bei 15 Minuten – auf dem Testserver waren nach 10 Tagen ohne App
  fast 3000 von 3362 Logzeilen dieselbe Meldung.
- Bei eingeschaltetem Stadtleben steht einmal pro Stunde der Takt im Log (`stadtleben | takt |`: Mittel und p99 der
  letzten Minute, teuerster Tick der Stunde samt Ursache). Vorher zeigte ihn nur `/bm stadtleben status`.
- Relay: Ist keine App verbunden, steht das einmal im Log und danach einmal pro Stunde als Summe. Vorher 20 Zeilen
  plus Summe je Minute – auf dem Testserver 306 195 gleiche Zeilen in 10 Tagen, 99 % des Relay-Journals.
  Abweisungen von außen bleiben bei 20 Zeilen je Minute.

### Behoben
- Dashboard: Die Regel „nie komprimieren, wo Geheimnisse stehen“ (BREACH) galt nicht mehr, sobald die erste
  komprimierbare Anfrage durch war. Die Erlaubnis hing an einem Attribut der Anfrage, das das JDK über alle Anfragen
  teilt – danach kam jede Antwort ab 1 KiB gzip-komprimiert, auch POST, Konto und Sicherheit. Die Antworten mit
  Sitzungs- und Zugangszeichen sind kleiner und blieben deshalb unkomprimiert; getroffen hat es größere wie die Liste
  der Sitzungen und Anmeldungen. Die Erlaubnis gilt jetzt nur für die eigene Anfrage. Der bisherige Test sah es
  nicht, weil seine Antworten kleiner blieben.
- Grief-Alarm meldete den Admin selbst (dev01: Rechte über LuckPerms, `ops.json` leer) und blieb nach dem Abmelden
  tagelang offen. Jetzt gibt es eine Ausnahmeliste (Automatik-Seite), und solange ein Grief-Alarm offen ist, wird
  auch ohne Spieler weiter ausgewertet – er erholt sich nach einer Stunde.
- Spielernamen in Chatzeilen gingen unverändert an die KI; sie werden jetzt durch das Pseudonym ersetzt.
- Baufelder mit Gärtnerin: Nach ihrem Wegkreuz durch die Feldmitte passte nur noch eine Laterne nach der anderen. Wege dürfen jetzt im Rand eines Baus liegen (nie darunter), und die Ecken liegen symmetrisch zur Mitte – auch Marktstand, Beet und Hütte finden wieder Platz.
- Bewohner liefen auf die Laterne eines Bewohner-Baus hinauf statt davor stehen zu bleiben.
- Hinweise bei Bewohner-Bauten nannten `/bm rückgängig` (das nähme den letzten Bau des Admins zurück); sie nennen jetzt `/bm stadtleben feld rückgängig <name>`.
- Abschalten: Warf ein Dienst dabei (etwa nach einem Jar-Tausch unter laufendem Server), fielen alle späteren aus, auch das Speichern von Rucksack und Aufgaben. Jeder Schritt läuft jetzt für sich.

## [0.2.0] – 2026-11-22

### Geändert
- **LlmProbe mit dem Server-Katalog:** Die Messprobe prüft Blocknamen wie der Server; Gegenstände wie `redstone`
  zählen nicht mehr als Block.
- **Bewohner arbeiten an echten Orten:** Im Stadtleben gehen Bewohner zur Arbeit an vorhandene EssentialsX-Warps,
  Baumeister-Warps, Reisepunkte (`/bm orte`) oder vor fertige Bauten in der Nähe der Spieler, höchstens zwei je Ort;
  passt keiner, bleibt es beim Platz nahe der Wohnung. `/bm stadtleben status` zeigt den Arbeitsort jedes Bewohners.
  Gemessen mit 12 Bewohnern auf Spigot 1.21.11: 0,10 ms je Tick im Mittel, während eines Baus mit Lag-Wache 0,04 ms.
- **Schlankerer KI-Prompt:** Modulliste und Maschinenregeln gehen nur noch bei Technik-Aufträgen mit (Maschine,
  Modulname, Wörter wie Kolben, Farm, Sensor, Zugbrücke); ein schlichtes Haus bekommt sie nicht mehr. Gemessen mit
  PlanBench auf dem lokalen Modell: 33 % weniger Tokens, 37 % weniger Rechenzeit, keine abgeschnittenen Antworten
  mehr (vorher 2), dafür 1 verworfener Plan mehr (4 statt 3).
- **Plan-Vorschau der Host-App wie der echte Bau:** Häuser und Hochhäuser zeigt die Vorschau jetzt so, wie das
  Plugin sie baut (Fenster, Leiter, Einrichtung, Lampen, Dachplatten, hohles fill, Betten, Aliasnamen);
  abgeschnittene Antworten zeigen die vollständigen Schritte statt nichts. Gemessen an 50 echten Plänen:
  35 von 46 zellgenau statt 16 von 41. Maschinen und Bauformen wie die Burg zeigt sie weiter vereinfacht.
- **Weniger verworfene KI-Pläne bei Maschinen:** Setzt die KI eine Lampe oder einen Hebel genau dorthin, wo die
  Maschine oder Schaltung schon ihre eigene Lampe bzw. ihren Hebel hat, fällt der überflüssige Schritt weg –
  vorher wurde deshalb der ganze Plan verworfen. Ein anderer Block oder Zustand dort bleibt eine Absage.
- **Vorbilder mit Dach:** Treppenreihen eines Dachs werden im Lehrset ein Dach-Schritt statt vieler Linien.
- **Logik in Stockwerken in allen vier Richtungen geprüft:** 24/24 auf dem Spigot-Testserver, bis 16 Lampen in
  vier Stockwerken.
- **KI ohne Host schneller:** Ist der Spiele-PC mit der KI aus, sagt der Baumeister nach dem ersten bekannten
  Ausfall sofort ab und nennt den Schnellbau ohne KI (Pyramide, Burg, Hochhaus …), statt jedes Mal 13 s zu
  warten. Sobald der Host wieder antwortet, gilt er wieder als da. Eine abgeschnittene KI-Antwort fragt er
  einmal mit mehr Platz nach, statt den Plan zu verwerfen.
- **Weniger KI-Runden:** Eine ungültige Seite (facing) bei Mauer, Burg und Garten richtet der Baumeister selbst
  auf die Vorgabe. Alle Selbstkorrekturen loggen einheitlich `plan | <art>_gerichtet`, eine gekürzte Größe
  erscheint in den Nachbesserungen.
- **Lehrset mit Reparaturrunden:** Der DatasetGenerator nimmt Aufträge, die erst nach einer Rückmeldung des
  Prüfers gelangen, als Gespräch über mehrere Runden auf; `train_qlora.py` lernt dort nur die korrigierte Antwort.

### Behoben
- **Bäume ohne Ort:** Plant die KI einen Baum ohne Position, steht er jetzt vor dem Bauwerk, statt den Plan scheitern
  zu lassen („eine Burg mit Bäumen davor“). Gemessen mit dem lokalen Modell an allen 24 Testaufträgen: 22 angenommen,
  2 verworfen (vorher 4).
- **Bewohner nicht mehr auf dem Dach:** Liegt ein Warp oder Reisepunkt unter einem Dach, arbeiten Bewohner jetzt unten
  am Ort statt oben auf dem Dach. Auf Paper 26.2 mit EssentialsX geprüft.
- **Sortierer-Probe ohne Scheinfehler:** Steht Erde selbst in der Sortenliste eines Item-Sortierers, nimmt die
  Maschinenprobe einen anderen Fremdgegenstand; vorher meldete sie für richtig sortierende Maschinen einen Fehler.
- **Tür in der Wand:** Stellt die KI eine Tür frei, in die Luft oder mitten in den Raum, rückt sie jetzt in die
  nächste passende Außenwand auf Bodenhöhe, statt den Plan scheitern zu lassen (Wachturm, Leuchtturm). Gemessen mit
  dem lokalen Modell an fünf Aufträgen: 5 statt 3 angenommen.
- **Maschinen nicht mehr eingemauert:** Sand, Kies, Erde oder Wasser, die die KI vor einem Bibliotheksmodul plant,
  ummanteln es nicht mehr (Zuckerrohrfarm). Wände, Böden, Stein und Bauteile neben dem Modul bleiben stehen.
- **Kein Stillstand mehr bei fernen Zielen:** Die Prüfsumme des Bauplatzes (Vorschau bestätigen) und `/bm ort`
  laden ihre Chunks jetzt vorher, statt sie mitten im Server-Takt zu laden oder zu erzeugen. Lässt sich ein Chunk
  nicht laden, wird nicht gebaut bzw. nicht teleportiert – ein ungeladener Bereich zählt nie als leer.
- **Client-Mod:** Ein Bau, der vor dem ersten Block gestoppt wird, bleibt nicht mehr im Gedächtnis – der nächste
  Nachtrag setzt nicht mehr auf einem Bau auf, den es nicht gibt.
- **Lehrset-Prüfer (PlanJudge):** Gegenstände wie `redstone`, `potato` oder `string` zählen nicht mehr als Block,
  sondern werden wie vom Plugin auf dem Server aufgelöst (Alias, ItemNames, Ersatzblock). Gemessen: Lehrset
  unverändert, 2 von 66 PlanBench-Urteilen geändert.

### Neu
- **Module auf einen Blick:** Jede Funktion des Plugins ist ein Modul mit an/aus, Zustand und Grund (z. B. „Stadtleben:
  wartet auf KI“). `/bm module` zeigt die Liste, `/bm module an|aus <id>` schaltet (nur Admins), ein Kistenmenü zeigt
  dasselbe zum Anklicken. Das Plugin meldet den Stand an die Host-App (Reiter „Module“) und an die Client-Mod
  (Bildschirm „Module“, Taste M).
- **Stadtleben ohne KI:** Mit `stadtleben.ohne-ki: true` laufen die Bewohner auch, wenn die KI nicht erreichbar ist, und
  reden dann mit festen Sätzen; kommt die KI zurück, reden sie wieder über sie. Vorgabe aus.
- **Client-Mod 0.4.0:** Bildschirm „Module“ mit den eigenen Funktionen der Mod als Schalter und den Modulen des Servers.
- **Festwertspeicher `festwertspeicher_4x4`:** erster Baustein des Steuerwerks für den Prozessor – 4 Wörter zu 4 Bit aus
  16 Hebeln, Adresshebel A0/A1, Lampen D0–D3. Auf Spigot 1.21.11 in allen vier Richtungen geprüft, mit Bedienhinweis
  nach dem Bau.
- **Vorbilder mit Kugeln:** Der Rückübersetzer erkennt Kugeln und Kuppeln (voll oder hohl) als einen `sphere`-Schritt,
  statt sie in Scheiben und Reihen zu zerlegen (Kugel mit Radius 6: voll 16 → 1 Schritt, hohl 89 → 1). Übernommen nur,
  wenn der Plan dadurch kürzer wird; der Rückbau bleibt Block für Block gleich.
- **Stadtleben:** Mit `/bm stadtleben an` (nur Admins) laufen bis zu 12 Bewohner mit Name, Beruf und Tagesablauf
  nahe den Spielern herum: morgens zur Arbeit, mittags bummeln, abends heim, nachts schlafen. Sie schauen Spieler an,
  grüßen und reden per lokaler KI – ansprechen mit einer Chatzeile, die mit ihrem Namen beginnt. Nur bei erreichbarer
  KI und tagsüber, ohne Weltänderung, höchstens eine KI-Anfrage je 45 s und keine, solange ein Bauplan oder Vera
  rechnet. Vorgabe aus. `/bm stadtleben status` zeigt Bewohner, KI-Anfragen und Tickkosten; `/bm neuladen`
  übernimmt Anzahl und Abstand.
- **Item-Sortierer für mehrere Sorten:** `item_sortierer_N` sortiert 2 bis 8 Sorten in je eine Kiste, den Rest in den
  Überlauf – auch mit den Sorten im Namen (`item_sortierer_3:coal,iron_ingot,gold_ingot`). Sorten, die sich nicht
  bis 64 stapeln, lehnt er ab. Auf dem Spigot-Testserver in allen vier Richtungen geprüft. <!-- umlaut-ok: Maschinen-ID -->
- **Relay mit belegten Grenzen:** Jede Schutzgrenze des Relays hat jetzt einen eigenen Test: die Fristen für die
  Antwort der App und für den Kopf einer Anfrage, ein Plugin, das nicht liest, hängendes Schreiben, zu viele lokale
  Verbindungen und das Speicherbudget. Am Verhalten ändert sich nichts.
- **Client-Mod mit Gedächtnis:** Wie im Plugin merkt sich der Client den letzten Bau eine Stunde lang im Umkreis von
  48 Blöcken. Ein Nachtrag wie „mach das Dach rot“ ändert diesen Bau, statt einen neuen zu planen;
  `/kbau rückgängig` nimmt den Nachtrag zurück und vergisst ihn. Unsinnige KI-Werte in den Einstellungen fallen
  auf die Vorgabe zurück, die Wartezeit auf die KI ist einstellbar (Vorgabe 10 min).
- **Eigener Begleitername auch beim Sprechen:** Heißt die Begleiterin im Plugin anders als Vera (`begleiter.name`),
  nimmt die Spracherkennung der Host-App diesen Namen in ihren Vortext. Vorher stand dort fest „Vera“, ein anderer
  Name wurde schlechter verstanden. Der Name kommt über die bestehende Verbindung; ein ungültiger fällt auf „Vera“
  zurück. Die Host-App braucht dafür das neue Plugin (ältere schicken keinen Namen – dann bleibt es bei Vera).
- **Akkumulator mit Löschen:** Die neue Maschine `akkumulator_mit_loeschen` addiert wie der 4-Bit-Akkumulator bei
  jedem Takt B; steht der Hebel L an, setzt der nächste Takt den Speicher auf 0. Vorher ging das nur über einen
  Überlauf. Auf dem Spigot-Testserver in allen vier Richtungen geprüft. <!-- umlaut-ok: Maschinen-ID -->
- **Burg mit Hof, Bogenbrücke mit Rampen:** Eine Burg ab Hofseite 9 bekommt einen gepflasterten Weg vom Tor zu einem
  Brunnen in der Mitte; Mauern, Türme und Tor bleiben wie vorher. Liegt das Deck einer Bogenbrücke über dem Boden,
  führt an beiden Enden eine Treppe hinauf – vorher endete sie in der Luft.
- **Doku für Spieler und Entwickler:** [Spielen](docs/spielen.md) erklärt mit Bildern, was man sagen kann und was der
  Baumeister nicht tut; [Entwicklung](docs/entwicklung.md) zeigt Aufbau, Ablauf eines Auftrags, Pakete und Tests. Das
  README beginnt mit „Wo fange ich an?“ und sagt je Bereich ehrlich, was geht und was noch nicht. Neue Bilder:
  Tunnel, Treppen und Brücken sowie ein Kopfbild, gezeichnet aus den echten Plänen.
- **Wiederherstellen beim Start (für Betreiber):** Was unter `plugins/Baumeister/wiederherstellen/` im Format des
  Rückgängig-Stapels liegt, setzt der nächste Start zurück und löscht es danach. Je Block wird so geprüft wie bei
  `/bm rückgängig`: Zurück kommt nur, wo noch steht, was der Eintrag nennt, und nie über einen Behälter mit Inhalt.
  Gedacht für Server ohne Konsole und für Schäden, deren Rückgängig-Eintrag schon aus dem Stapel gefallen ist.
- **Tunnel graben – mit dir zusammen:** „Baumeister, grab mit mir einen Tunnel“ (oder über Vera, oder `/bm tunnel`):
  Er gräbt vor dir her, nie mehr als drei Blöcke voraus, und hört nicht auf, solange du mitgehst. Mit Länge gräbt er
  allein, mit „schnell“ im Schnellgang. Der Tunnel wird schön: ausgemauert, Bogen in den oberen Ecken, abgesetzter
  Boden, alle 6 Blöcke ein Gurtbogen mit Laterne – keine Fackeln. Jeder Abschnitt bekommt erst die Hülle, dann wird
  ausgeräumt; Lava, Wasser und Kies kommen so nicht in den Gang, Höhlen werden zur Röhre. Gebautes reißt er nie ab –
  davor hört er auf und sagt, wo.
- **Tunnel schnurgerade quer über die Karte:** Weiterbauen („bau weiter“, „grab den Tunnel weiter“, oder „grab einen
  Tunnel“ mitten im Gang) nimmt Richtung, Mitte und Höhe vom Gang, nicht von deinem Blick – wer beim Sagen zur Seite
  schaut, bekommt keinen Tunnel mehr quer zum alten. Über Täler, Schluchten, Seen und Meere läuft er auf derselben Höhe
  als geschlossene Röhre weiter, mit Fenstern in Augenhöhe und Pfeilern bis zum Grund, statt dort aufzuhören;
  „durch den Berg“ oder „bis ins Freie“ endet wie bisher am Durchbruch. Längen bis 10 000 Blöcke (auch „10.000“),
  Stück für Stück auf derselben Linie; „durch die ganze Karte“ im Schnellgang. Mineschächte gräbt er durch – nur ihre
  eigenen Bretter, Zäune, Stämme, Schienen, Spinnweben und Fackeln, was ein Spieler hineingebaut hat, bleibt. Am
  Weltrand ist
  Schluss.
- **Treppe bis zur Oberfläche:** „bau mir eine Treppe nach oben“ (`/bm treppe`) gräbt eine Stufe je Block bis ans
  Tageslicht, mit Laternen und Bogen wie der Tunnel. Unter einem See macht sie keinen Ausgang.
- **Treppe aus dem Gang heraus:** Wer in einem Tunnel zur Seitenwand schaut und „Treppe nach oben“ sagt, bekommt eine
  Treppe durch die Wand bis zur Oberfläche; der Gang bleibt frei. Vorher hielt sie sofort an der eigenen Laterne oder
  Decke des Gangs („Gebautes“), mitten in einem langen Tunnel erst recht – dort fand die Erkennung kein Ende in
  Reichweite.
- **Treppe nach unten:** „bau eine Treppe nach unten“ (`/bm treppe runter`) gräbt je Block eine Stufe tiefer: so viele
  Stufen wie genannt, bis zu einer Höhe („bis y -40“, „bis Höhe -40“) oder bis zur letzten Schicht Grundgestein.
  Höhlen unterwegs dichtet sie ab wie der Tunnel. Quer durch einen Gang baut sie nicht: Sie hält davor und sagt, wie es
  hineingeht (im Gang „Treppe nach oben“).
- **„trotzdem“ für Admins:** „bau weiter trotzdem“ gräbt durch Gebautes, an dem er sonst aufhört. Kreuzt der Tunnel
  dabei einen anderen Gang, wird es eine Kreuzung – dessen Innenraum bleibt frei, statt dass eine Mauer quer
  hindurchgeht. Gefüllte Kisten, Spawner, Endportalrahmen, die unterste Schicht Grundgestein und der Weltrand bleiben,
  Grundstücke gelten weiter.
- **Grundgestein im Weg:** Wer gefährliche Blöcke ändern darf (Admins), dem gräbt er Grundgestein über der untersten
  Schicht ab, damit der Tunnel eben bleibt. Die unterste Schicht und das Netherdach (ab y 127) bleiben.
- **Abraum in vollen Fässern:** Was beim Graben anfällt, sammelt sich; sind 27 Stapel beisammen, steht ein volles Fass
  in einer Nische der Tunnelwand (Öffnung zum Gang), am Ende kommt der Rest in ein letztes. Für alle: Admins bekommen
  die Fässer frei; wer aus der Kiste baut, füllt erst die Materialkiste, dann kostet jedes Fass ein Fass oder eine
  Kiste daraus. Ohne beides kommt der Rest am Ende neben die Kiste – verloren geht nichts.
- **Brücke ohne Ende, auch übers Meer:** „bau eine Brücke übers Meer“ (`/bm brücke`) baut auf deiner Höhe vor dir her:
  Deck, Geländer, Laternen alle 6 Blöcke, alle 12 Blöcke Pfeiler bis zum Meeresgrund (bis 48 tief). Vor einem Berg
  endet sie.
- **Weiterbauen:** „bau die Brücke weiter“, „grab den Tunnel weiter“ (`/bm weiterbauen`) erkennen, was dasteht –
  auch alte oder selbst gegrabene Gänge – und bauen am Ende genauso weiter: Breite, Steine, Bogen, Lichtabstand.
- **Material aus der Kiste:** Wer kein Admin ist und nicht im Kreativmodus spielt, stellt für Tunnel, Treppe und Brücke
  eine Kiste mit Material neben sich. Was darin liegt, bestimmt das Aussehen; fehlt etwas, wartet der Baumeister und
  sagt es. Alles Abgebaute kommt in die Kiste. Alle anderen Bauten bleiben wie bisher frei.
- **„schneller“ und „langsamer“ für jeden Bau:** im Chat an den Baumeister schaltet den laufenden Bau in den Schnellgang
  und zurück – bisher nur beim Stadtbau.
- **Lobby und Portalhalle für einen frischen Server:** „bau mir eine riesige Lobby“ baut ohne KI eine Spawn-Lobby
  (33 × 33 bis 81 × 81, oder „Lobby 60x60“) mit Glaskuppel über einem runden Platz in der Mitte, Säulen, Fensterband,
  Lichtringen im Boden und Portalrahmen aus Obsidian an den Seitenwänden und an der Rückwand. „bau eine Portalhalle mit
  6 Portalen“ baut eine lange Halle mit rotem Teppich, Oberlicht und Portalrahmen links und rechts. Die Rahmen
  bleiben beim Bau leer, entzündet werden sie mit `/bm portal` (siehe unten). Nachts spawnt drinnen nichts:
  gemessen auf einem frischen Paper 26.2 an der größten Lobby, 5 447 begehbare Stellen, keine davon dunkel
  (niedrigstes Blocklicht 4). Die größte Lobby stand in 28,5 s, ohne einen Tick über 50 ms. Im Hilfebuch unter
  Schnellbau.
- **Portale, die wirklich wohin führen:** Ein Admin stellt sich in einen leeren Obsidianrahmen oder schaut hindurch und
  sagt `/bm portal <Warp|Welt|spawn> [Anzeige]`. Das Portal brennt dann, ein Schild darüber nennt das Ziel, und wer
  hineingeht, landet sofort dort, ohne Umweg über den Nether und ohne Zombifizierte Piglins in der Lobby. Ohne sicheren
  Platz am Ziel (zwei freie Blöcke über festem Boden) springt niemand. `/bm portal liste` zeigt alle, auch erloschene,
  `/bm portal entfernen` löscht eins. Geprüft auf einem frischen Paper 26.2: Minecraft entzündet die Rahmen von Lobby
  und Portalhalle mit Feuer selbst, mit derselben Achse wie `/bm portal`; die Portale überstehen einen Neustart, und ein
  herausgebrochener Rahmenblock löscht das Portal wie im Spiel. Der Sprung mit einem echten Spieler ist noch nicht
  im Spiel geprüft.
- **Alle Portale auf einmal verbinden:** `/bm portal alle` sucht im Umkreis von 48 Blöcken jeden leeren
  Obsidianrahmen und gibt jedem ein Ziel – Warps zuerst (meistbesucht vorn), dann die übrigen Welten, nur mit sicherem
  Landeplatz und keines doppelt. Das Hauptportal der Rückwand bekommt das erste Ziel, die übrigen folgen im
  Uhrzeigersinn ab deiner Blickrichtung. Schon verbundene Portale bleiben. Vorher musste man sich in jeden der 9 Rahmen
  der riesigen Lobby einzeln stellen. Auch als Knopf in `/bm einrichten` und im Hilfebuch.
- **Frischen Server einrichten:** `/bm einrichten` führt in vier Schritten mit Knöpfen im Chat durch: Lobby bauen
  (vier Größen), Weltspawn auf den Platz in der Mitte setzen, Portale verbinden, Portalhalle und Burgen dazu.
  `/bm einrichten spawn` setzt den Weltspawn genau auf deinen Stand und `respawn_radius` auf 0 – sonst landen neue
  Spieler im Überleben bis zu 10 Blöcke daneben, auf dem Dach oder neben der Lobby. Im Hilfebuch als eigenes Kapitel
  „Einrichten“ für Admins.
- **Keine Lag-Maschinen:** Nach jedem Bau misst der Baumeister 10 s lang, was dort ohne Eingabe von selbst schaltet.
  Liegt das über `bau.lag-grenze-je-sekunde` (50), sagt er es und baut den Bau wieder ab – egal ob der Plan von der
  KI, aus dem Katalog oder aus einer Vorlage kommt. `/bm lagprobe` misst einen Bereich von Hand. Schematics lassen sich
  über `gesperrt.txt` im Schematic-Ordner aus dem Katalog nehmen.
- **Ganze Bauwerke des Spiels als Vorlagen:** `/bm spielbauwerk <art>` lässt den Server Wüstentempel, Hexenhütten,
  Außenposten, ganze Dörfer, Bastionen, Prüfungskammern oder die antike Stadt in einer eigenen Flachwelt erzeugen und
  speichert sie als Schematic – danach baut der Baumeister sie Block für Block wie jede Vorlage („bau mir einen
  Wüstentempel“). Dazu Ozeanmonument, Waldanwesen, Endportal-Festung, verlassene Mine, warme Ozeanruine und
  gestrandetes Schiffswrack – 25 Arten. Die offiziellen Namen gehen auch: „Sumpfhütte“, „Endsiedlung“, „Antike
  Stätte“, „eine Prüfungskammer“. Dazu 13 Naturgebilde des Spiels: Wüstenbrunnen, Amethystgeode, Eisstachel,
  Riesenfichte, Riesentropenbaum, Schwarzeiche, Kirschbaum, Mangrove, Blasseiche, Azaleenbaum, große Eiche und rote
  und braune Riesenpilze. Die Dateien entstehen auf dem Server und liegen nicht im Repo. Solche Bauwerke gehen den
  zusammengesetzten Vorlagen vor: „ein Wiesendorf“ ist jetzt das echte Dorf, „ein Wüstentempel“ die Pyramide (vorher
  das Straßendorf bzw. das Tempelhaus aus dem Wüstendorf); „ein Wüstendorf mit 8 Häusern“ bleibt das Straßendorf.
- **Mehr Bauten aus dem Spiel ohne KI:** 6 Schiffswracks, 2 Segelschiffe, 8 Fossilien, 14 Netherfossilien („bau mir
  ein Netherfossil“), 16 große und 32 kleine Unterwasserruinen („eine kleine Ruine“) und ein überwachsener Wachturm –
  die Varianten wechseln von Bau zu Bau. 263 statt 189 Vorlagen.
- **Mauern mit Tor:** Eine gerade Mauer ab 9 Blöcken hat in der Mitte eine Durchfahrt wie das Burgtor (3 breit,
  Wehrgang und Zinnen laufen darüber weg) – vorher war jede Mauer ein geschlossener Riegel.
- **Mehrere Hochhäuser ohne KI:** „3 mal 20 Stockwerke“ oder „drei Hochhäuser mit 20 Etagen“ baut die Türme sofort
  nebeneinander (bis 8, so viele wie in `bau.max-ausdehnung` passen). Vorher wurde daraus eine Grundfläche 3×20, und
  der Auftrag ging ohne Geschosszahl ans Modell.
- **Lizenz und Mitmachen:** GPL-3.0-or-later (`LICENSE`, im Plugin-JAR und im Host-Setup), `CONTRIBUTING.md`, `SECURITY.md`, Vorlagen für Pull Requests und Issues; README mit Bildern von
  Stadtbau, Maschinen und Logik.
- **Sprache vom Server:** Vera und der Baumeister sprechen im Voice Chat mit Piper auf dem Server, ohne App –
  jeder mit eigener Stimme, Vera als Cartoon-Kumpel (`sprache.vera-tonhöhe`). Aussprache wie in der App
  („Krieper“, „Rädstohn“, Abkürzungen, Uhrzeiten, keine Zeichennamen).
- **Vorrat fester Sätze:** Alle festen Sätze von Vera und dem Baumeister werden einmal vorab gesprochen und kommen
  danach sofort – auch ohne LLM (`sprache.vorrat`).
- **Bedienung im Hilfebuch:** Kapitel Schnellbau, Suchen (Erze und Orte mit Vera), Sammlung, Mods und für Admins
  Stimme (Stimmen wählen, Cartoon-Ton, Probe hören). `/bm sprache` für dasselbe im Chat.
- **Katalog:** `/bm katalog [suchwort]` zeigt alle Schematics als Kistenfenster, Klick baut vor dir.
- **Alle Schematics:** auch alte `.schematic` (MCEdit, vor 1.13) und große Bauwerke bis 1 Mio. Blöcke
  (`schematics.max-blöcke`, `schematics.max-ausdehnung`).
- **Pyramide ohne KI:** „Baumeister, bau mir eine Pyramide [aus Sandstein] [21 breit | 10 hoch]“ baut sofort eine
  Stufenpyramide mit Eingang – wie Burg, Mauer, Brücke, Garten und Baum ohne Sprachmodell.
- **Ollama als KI:** `llm.modell` setzt den Modellnamen in jeder Anfrage – damit läuft der Baumeister auch mit
  Ollama statt der Baumeister-App (`llm.url: http://127.0.0.1:11434/v1/chat/completions`). `/bm status` erkennt
  Ollama als erreichbar.
- **Vera findet Orte:** „Vera, wo ist das nächste Dorf?“ – auch Netherfestung, Festung mit dem Endportal, Bastion,
  Ozeanmonument, Waldanwesen, Außenposten, Tempel, Iglu, antike Stadt, Prüfungskammer, Schiffswrack, Ozeanruine,
  Portalruine, Mine und Endstadt. Gleiche Regeln wie bei Erzen (Recht „Erze suchen“, nie im Abenteuer).
- **Schematics bauen:** Jede `.schem`, `.litematic` und `.nbt` in `plugins/Baumeister/schematics/` ist ein Bauteil –
  „Baumeister, bau mir einen Taktgeber“ (mit „Variante 3“ eine bestimmte), `/bm schematics [suche]` zum Stöbern,
  `/bm maschine <name>` für Admins. Ohne WorldEdit, neue Dateien gelten ohne Neustart, Blockdaten und Befehle aus
  Dateien werden nie gesetzt (`docs/schematics.md`).
- **Download-Seite neu und mit HTTPS:** Die Seite hinter `/mods` ist jetzt dunkel mit Karten je Launcher, Knöpfen,
  Schritt-für-Schritt-Anleitung, Modliste und Serveradresse. Mit einem Let's-Encrypt-Zertifikat
  (`mods.download.zertifikat`/`schlüssel`) läuft derselbe Port mit HTTPS; neue und verlängerte Zertifikate gelten ohne
  Neustart.
- **Modpaket direkt vom Server.** `/mods` gibt jedem Spieler einen eigenen Download-Link (24 Stunden gültig) auf das
  Modpaket – `.mrpack` für Prism Launcher und Modrinth App, ZIP mit allen Mods für den normalen Launcher. Ohne
  Link kommt niemand an die Dateien. Einschalten mit `mods.download.an` (Vorgabe aus).
- **Installation auf fremden Servern:** Anleitung in drei Stufen (`docs/installation.md`), ein Paket mit Plugin,
  Relay, App-Setup, Client-Mod und Prüfsummen (`tools/paket/Paket-Erstellen.ps1`) und ein Einrichtungsskript für das
  Relay, das mit dem vorhandenen Java arbeitet (`relay/einrichten.sh`).
- **Jeder Block mit Inhalt, Befehlsblöcke eingeschlossen.** Baupläne setzen Zustände und Daten wie `/setblock` –
  Schilder, Truhen samt Inhalt, Bannermuster, Töpfe, Befehlsblöcke. Vier Stufen statt einer Sperrliste, geprüft beim
  Setzen: für alle · Inhalte (Kreativmodus in der Welt des Baus oder `baumeister.bauen.inhalte`) · Gefährliches
  (`baumeister.admin.gefaehrlich`: Lava, TNT, Feuer, Spawner, Grundgestein abtragen …) · Befehle <!-- umlaut-ok: Rechte-/Dateiname -->
  (`baumeister.admin.befehlsblock`). Unbekanntes zählt als höchste Stufe. Wer in LuckPerms `*` oder
  `baumeister.admin` hat, darf alles wie ein OP.
- **Befehle aus dem Modell nur per Klick.** Schreibt das Modell (oder `bauenbei`) Befehlsblöcke, bekommst du jeden
  Befehl ungekürzt aufgelistet – mit Weltkoordinaten und sichtbaren Sonderzeichen – und klickst [Befehle bestätigen],
  [ohne Befehle bauen] oder [abbrechen]. Das gilt 10 Minuten, nur für dich und nur für genau diese Fassung.
  Bestätigbar sind nur reine Impuls- und Ketten-Befehlsblöcke ohne Strom daneben; „immer aktiv“ am Impuls-Block wird
  zu „braucht Redstone“. Ein Auftrag mit Recherche-Text (Wikipedia) baut höchstens bis „Inhalte“.
- `/bm befehlsblock [befehl]` zeigt bzw. setzt den Befehlsblock, auf den du schaust – in jedem Spielmodus.
- **Befehlsknopf und Befehlskette** als geprüfte Bauteile: „bau einen Befehlsknopf mit dem Befehl time set day“,
  „eine Befehlskette mit den Befehlen say a; say b; say c“.
- `/bm selbsttest blöcke|daten|stabil <liste>` (Admins): setzt jeden Blockzustand über den Weg eines Baus in alle vier
  Richtungen und liest ihn zurück, prüft je Block-Entity ein Datenbeispiel und zeigt, was Minecraft von selbst
  angleicht.
- **Baumeister-App über die URL.** Die App verbindet sich per `wss://` mit dem Relay auf dev01 (Port 25580), beide
  Seiten am Fingerabdruck erkannt – kein SSH-Tunnel mehr nötig. Das Relay läuft als gehärteter Dienst, das
  Login-Banner zeigt die angemeldete App. Einrichtung: [docs/fernverbindung.md](docs/fernverbindung.md).
- Gesprochenes aus der Baumeister-App gilt nur für die Spieler, die bei dieser App eingetragen sind
  (`fernverbindung.apps.<name>.spieler`); das Relay sagt bei jeder Antwort, welche App sie geschickt hat. Ohne
  Eintrag bleibt alles wie mit dem SSH-Tunnel.
- Farmen erklären sich: Beim Auftrag sagt der Baumeister, was du bereitlegen sollst („Leg schon bereit: 3 Betten,
  3 Dorfbewohner (Spawn-Eier), einen Zombie und ein Namensschild“), und nach dem Bau Schritt für Schritt, was du noch
  tun musst – auf Deutsch, für alle neun Farmen. Vorher kam nur „Ich baue dir das Bauteil 'eisenfarm'.“
- Acht Farmen ohne LLM, jede auf dem Testserver gebaut und geprüft, mit Gegenprobe (ohne ihr tragendes Teil fällt sie
  durch): **Weizenfarm** (Ackerland 9 × 7, Hebel spült die Ernte in Trichter und Truhe, Hebel aus und an holt das
  Wasser zurück; gemessen Ernte nach 3–31 s in der Truhe, Wasser nach 2,1 s weg), **Eisenfarm ohne Lava** (drei
  Dorfbewohner auf Betten, ein Zombie dahinter, ein Teich trägt die Golems in eine Grube mit Seelenlagerfeuern;
  Golems kommen tagsüber, solange die Bewohner wach sind; gemessen Golem nach 2–26 s in der Grube, Eisen rund 28 s
  später in der Truhe – Betten, Bewohner und Zombie bringt der Spieler), **Hühnerfarm** (Eier in
  die Truhe), **Kürbis- und Melonenfarm** (Beobachter am Stängel, Kolben zerbricht die Frucht), **Bambus-** und
  **Kaktusfarm**, **Bruchsteingenerator** (die Lava gießt der Spieler). Erkannt werden auch „Golemfarm“, „iron farm“, „Kornfarm“, „Eierfarm“, „Cobblestone-Generator“; zwei Farmen
  auf einmal oder Zusätze („mit Lava“) gehen weiter ans Modell.
- `/mods` (auch `/modpaket`): Minecraft-Fassung des Servers, Liste der Mods samt Fassungen und – wenn `mods.link` in
  der config.yml steht – ein Knopf zum Herunterladen. Das Paket baut
  [`tools/modpaket/Modpaket-Erstellen.ps1`](tools/modpaket/Modpaket-Erstellen.ps1) auf dem Spiele-PC aus dem
  Mods-Ordner: `.mrpack` für Prism Launcher und Modrinth App (Mods von Modrinth als geprüfter Link, der
  Baumeister-Client im Paket), ZIP für den normalen Launcher und eine Liste; `-Hochladen` legt alles auf dev01 ab.
  Ein Server kann Mods nicht selbst an Clients schicken.
- Vera schwimmt besser: Taucht der Spieler, taucht sie auf seine Tiefe mit (vorher sank sie nur), und über einen
  1 Block hohen Rand klettert sie selbst aus dem Wasser (vorher nur per Teleport). Gemessen (SwimProbe): Tauchen
  Tiefenfehler 0,3 statt 2,5 Blöcke ohne Teleport, Ufer 0,8 s nach dem Spieler an Land.
- Vera fährt mit: Sitzt du in einem Boot, auf einem Kamel oder einem Glücklichen Ghast mit freiem Platz, steigt sie
  ein – und mit dir wieder aus. Vorher schwebte sie neben dem Boot her.
- Vera craftet: „crafte mir 4 Fackeln“, „stell mir eine Werkbank her“ – aus deinem eigenen Inventar, genau die
  Zutaten, Reste (leere Eimer) zurück. Im Kreativmodus gibt sie direkt. Rezepte auf Paper 26.2 geprüft (CraftProbe).
- XP-Farm ohne LLM: „bau mir eine XP-Farm“ (auch Mobfarm, Monsterfarm, Erfahrungsfarm) baut eine geprüfte Mobfarm
  ohne Spawner – dunkle Plattform 22 Blöcke hoch, Wasserkanäle, Fallschacht, Schlagkammer mit Truhen. Mobs kommen
  mit 1–2 Leben an, Spinnen sterben beim Fall und verstopfen nichts (Testserver: Zombie und Skelett geprüft).
- Server auf Minecraft 26.2 (Paper 26.2, Java 25): neueste Fassung, auf der alle Plugins laufen (CoreProtect endet bei
  26.2). Vorher zwei geprüfte ZIP-Sicherungen; der Server liegt jetzt auf der zweiten Platte (NVMe).
- Baumeister-Client 0.2.0 für Minecraft 26.2.
- Redstone in 3D: Große Logik baut der Baumeister in Stockwerken übereinander – bis 16 Ausgänge auf bis zu
  4 Stockwerken (je 4 Ausgänge und 16 Terme). Die Hebel bleiben unten, je Eingang steigt ein Fackelturm nach oben.
  „3d“ vor der Formel (auch „übereinander“, „gestapelt“, „vertikal“) stellt jeden Ausgang in ein eigenes Stockwerk.
  Ohne Modell: „bau mir einen 3-zu-8-Dekoder“ (8 Lampen, 2 Stockwerke), „2-zu-4-Dekoder“ und „Taschenrechner in
  3D/übereinander/als Turm“. Die Ansage nennt die Lampen je Stockwerk. Auf dem Testserver mit voller Wahrheitstabelle
  geprüft: 4/4 (5-Bit-Parität mit 17 Termen, Dekoder, 2-Bit-Addierer auf 3 Stockwerken).
- Bildschirm mit bewegten Bildern: „bau mir ein Display/einen Bildschirm“, „… mit Uhr“, „… mit Laufschrift Hallo“,
  „zeig katze.gif“ oder `/bm bildschirm` – Karten in unsichtbaren Rahmen vor einer Rückwand; Animation, Uhr,
  Laufschrift, Bilder und GIFs aus `plugins/Baumeister/bildschirm/`. Bildrate nach Größe gedeckelt (Leitung der
  Zuschauer), gerechnet nur, wenn jemand in der Nähe ist; `/bm bildschirm weg` baut ab. „Redstone-Display“,
  „7-Segment“ und „Zahlenanzeige“ bauen weiter die Redstone-Maschine.
- Vera als Mitspieler: Charakter Kumpel, Frech oder Anpassen („sei frech“, im Buch oder `/bm begleiter charakter`),
  Sprüche bei Tod, Sturz, wenig Leben, Hunger, Diamanten, Levelaufstieg, Nacht und Langeweile.
- Vera benutzt auf Zuruf Türen, Tore, Falltüren, Hebel, Knöpfe, Glocken, Notenblöcke und Kisten, öffnet Holztüren
  auf ihrem Weg selbst und probiert herumstehend Glocken, Notenblöcke und Türen aus.
- Rechteverwaltung im Admin-Buch: Stufen Alle/Ops/Aus für Veras Fähigkeiten und für jeden Spieler alle Rechte des
  Plugins (Erlaubt/Verboten/Standard), gespeichert in `vera-rechte.yml`.
- Vera fliegt mit Elytren und im Kreativflug so schnell wie du hinter dir her.
- Vera ohne Baumeister-App: Uhrzeit, Wetter, Reisen (auch verhörte Warp-Namen), Erze suchen, Fliegen, Beschwören,
  Reparieren am Ort, Bedienung aus dem Baubuch, Loch graben und kurze Gespräche ohne Modell – über denselben Weg wie
  die Modellantwort. Gemessen an 171 echten Sätzen: 74 % ohne Modell (vorher 33 %).
- 7-Segment-Anzeige 0–F als geprüfte Maschine `anzeige`: vier Hebel (Binärzahl), Decoder aus dem Logik-Compiler, Ziffer
  aus 27 Lampen im Boden. „bau ein (funktionierendes) Display“ baut sie ohne Modell. Auf dem Testserver mit echtem Bau
  geprüft: 432/432.
- Vera baut Redstone um: „Reparier meine Schaltung“ dreht falsch herum gesetzte Verstärker und setzt Verstärker ans
  Ende aufgebrauchter Signale, prüft nach und baut zurück, was nicht half. „Was macht diese Schaltung?“ schaltet die
  Hebel durch und nennt die Formel je Ausgang (gemessen: UND, ODER, NICHT, durch Block 4/4 richtig).
- Vera findet ihren Weg (A*): um Mauern, durch Höhlen und Tunnel, schmale Stege und Treppen hinauf, Leitern
  hoch – gemessen auf 7 Parcours ohne Teleport und ohne Sturz. Sie duckt sich, schwimmt, gleitet und schläft wie du,
  hält im Dunkeln eine Fackel, schaut sich nach Tieren und Spielern um und springt bei Levelaufstieg vor Freude.
- Stimme: Vera spricht Satz für Satz (erster Ton früher), hört auf, wenn du ihr ins Wort fällst
  (`begleiter.unterbrechen`), und hat in Simple Voice Chat einen eigenen Lautstärkeregler „Begleiterin“.
- Spielmodus: Vera bekommt jeden Wechsel Kreativ/Überleben mit und sagt, was jetzt gilt.
- Vera und der Baumeister verstehen Redstone: „Prüf meine Schaltung“ / „Warum geht die Lampe nicht?“ nennt den
  Fehler aus den echten Blockzuständen (Verstärker falsch herum oder gesperrt, Signal aufgebraucht, Lücke, Fackel als
  NICHT); Redstone-Fragen und Maschinen-Aufträge bekommen die gelesene Schaltung als Kontext. Knopf im Hilfebuch.
  Fehler kommen vor Erklärungen; dunkle Fackeln und gesperrte Verstärker gelten als gewollt (NICHT-Gatter,
  Speicher). „Repariere meine Schaltung“ prüft ebenfalls, umgebaut wird nichts.
- Vera läuft wirklich: mit Schwerkraft, springt auf Blöcke, klettert Leitern, schwimmt an der Oberfläche und
  geht nicht mehr durch Wände. Hängt sie 2 s fest oder ist sie über 20 Blöcke weg, kommt sie per Teleport nach;
  fliegt der Spieler, schwebt sie wie bisher hinterher.
- Vera klingt wie eine Trickfilmfigur: kurzer Plapperton zu jedem Satz (Frage steigt, Ausruf hüpft,
  `begleiter.plapperton`), Notenpartikel beim Witz; in der App neue Tonlage „Cartoon“ als Vorgabe.
- Hilfebuch als Gegenstand im Inventar (wie der Rucksack, `/hilfe holen`); Rechtsklick schlägt es aktuell auf.
  Blättern über ◀ · Inhalt · ▶ unten auf jeder Seite, unabhängig vom Client.
- Hilfebuch `/hilfe` als Bedienpult für neue Spieler: alles per Klick (Vera, Abenteuer, Rucksack, Warps, Einladen,
  Bauwerke), mit aktuellen Listen und nur dem, was man darf; öffnet sich beim ersten Beitreten einmal von selbst.
  Dazu `/vera <satz>` für Sätze an Vera per Klick.
- Rucksack-Suche (`/rucksack suche`, „Vera, wo ist … im Rucksack?“), Einsammeln gewählter Sorten beim Aufheben,
  Teamkisten (`/rucksack team`) und „Vera, gib mir … aus meinem Rucksack“.
- Warps für alle (`/warp`, `/warps`, `/setwarp`, `/delwarp`), ersetzen GWarp; dessen Warps werden übernommen.
- Tagesaufgaben mit Punkten, Serie und Rangliste (`/aufgaben`).
- Abenteuer im Team: Was einer schafft, zählt für alle; Hardcore heißt ein Leben fürs Team.
- Bauwerke merken („Ecke eins/zwei“, „merk dir das Bauwerk als …“) und gespiegelt oder doppelt so groß nachbauen.
- Vera hält Nachtwache, sagt, wer an deiner Kiste war, und repariert Explosions- und Brandschäden (CoreProtect).
- Rucksack: eine Kiste im Inventar mit 100 Seiten × 45 Plätzen (4500 Stapel), Blättern, „Alles einlagern“ und
  „Sortieren“; `/rucksack` mit den Aliasen von Minepacks (`/backpack`, `/bp`). Ersetzt MinepacksStable. Der Inhalt
  liegt auf dem Server, eine kopierte Kiste kopiert nichts; kein Öffnen im Kreativmodus; beschädigte Dateien bleiben
  zu und werden nie überschrieben.

### Geändert
- **Rückgängig reicht 50 Bauten zurück statt 5:** Vorher drängten fünf kleine Bauten einen älteren Eintrag still aus
  dem Stapel – so war am 2026-11-16 der Hohlraum nach zwei Stunden nicht mehr zurückzunehmen. Jetzt steht jedes
  Herausfallen im Log (`rückgängig | aus_dem_stapel`). Mehr Arbeitsspeicher kostet das nicht: Nur die neuesten 5
  Einträge halten ihre Daten im Speicher, ältere liest der Baumeister von der Platte. `/bm status` nennt, wie viele.
  Gemessen mit 12 Bauten à 4 032 Blöcken: 20 160 statt 48 384 Blöcke im Speicher.
- **Tunnel und Brücke edler:** Sockel in der untersten Wandreihe, Mittelstreifen im Boden, Gurtbögen als gemeißelte
  Ringe (im Tiefenschiefer gemeißelter statt polierter), im Nether ein Mittelstreifen aus vergoldetem Schwarzstein. Die
  Brücke bekommt eine Balustrade – alle 3 Blöcke ein gemauerter Pfosten, die Laternen stehen darauf –, einen
  Mittelstreifen im Deck und Kapitelle auf den Pfeilern. Vorhandene Tunnel gehen beim Weiterbauen einheitlich in ihrem
  bisherigen Stil weiter.
- Im Hilfebuch neues Kapitel „Graben“; der Schnellbau-Knopf „Brücke“ heißt jetzt „Bogenbrücke“ (die Bauform mit
  Bögen), „Brücke“ baut die endlose.
- Baumeister-Client 0.3.0 (Stand nach den Blockstufen; vorher hießen zwei verschiedene Stände 0.2.0).
- Die Server-APIs zum Kompilieren (`lib/*.jar`) stehen nicht mehr im Repo – Herkunft und Hashes in `lib/README.md`.
- Host: Vorgabe der Fernadresse ist ein Platzhalter (`wss://dein-server.example.net:25580/kanal/v1`). Eingerichtete
  Installationen behalten ihre gespeicherte Adresse.

### Behoben
- **Tunnel, Treppen und Brücken überall genannt:** Die Hilfe zu `/bm` kannte sie nicht (nur das Hilfebuch im
  Kapitel „Graben“), `plugin.yml` ließ neun Befehle aus, darunter `tunnel`, `treppe`, `brücke` und
  `weiterbauen`, und Vera nannte auf „was kann der Baumeister bauen?“ keine Tunnel und Treppen. Jetzt stehen in
  der `/bm`-Hilfe alle Befehle, die ein Spieler benutzen darf – ein Test hält das für neue Befehle fest.
- **„stopp“ hält den Tunnel wirklich an:** Ein „/bm stop“ in der Pause zwischen zwei Stücken eines langen Tunnels
  verpuffte, das nächste Stück begann trotzdem – auf dev01 zweimal hintereinander. Jetzt endet der ganze Auftrag, auch
  in der Pause; eigene wartende Aufträge fallen mit weg. „tunnel stopp“ hält ebenso an, und ein neuer Grabauftrag löst
  den laufenden eigenen ab, statt dahinter zu warten.
- **„/bm grab ein tunnel“ gräbt:** Ein Satz nach `/bm` statt eines Unterbefehls zeigte nur die Hilfe. Grabsätze –
  auch „/bm hör auf mit dem tunnel“ – gehen jetzt den Weg von `/bm tunnel`; alles andere bleibt bei der Hilfe.
- **Grabbefehle gehen nicht mehr an die KI:** „/bm tunnel stopp“ landete bei der KI und setzte einen Redstone-Block;
  „/bm tunnel 20000 schnell“ wartete in der Warteschlange und höhlte dann, von der KI als Tunnel gedeutet,
  49 × 43 × 4 Blöcke Fels aus. Jetzt sagt eine zu lange Länge ab (höchstens 10 000), und `/bm tunnel`, `/bm treppe`
  und `/bm brücke` gehen nie an die KI – was er nicht versteht, beantwortet er mit einem Beispiel.
- **Vera sagt „lag“ wieder deutsch:** Seit der Aussprache-Regel für „Lag“ (Server-Lag) wurde auch das Verb zu „Läg“
  („der Stein Läg dort“). Jetzt nur das großgeschriebene Substantiv. „300/s“ und „/Tag“ werden ebenfalls vorgelesen.
- **Große Bauten frieren den Server beim Planen nicht mehr ein:** Bei „bau eine riesige Lobby“ stand dev01 zweimal
  über 10 s, bevor der erste Block kam. Die Reihenfolge innerhalb einer Schicht suchte für jeden Block alle übrigen
  ab. Jetzt sucht sie nur in der Nähe, mit Block für Block derselben Reihenfolge wie vorher. Gemessen an der größten
  Lobby: 1 130 ms → 38 ms je Planung.
- **Vera steht nicht mehr im Weg:** Kommt jemand auf sie zu, tritt sie zur Seite (zu seiner Linken) und schaut ihn
  dabei an; in Türen, auf Treppen, Leitern und Baustellen bleibt sie nicht stehen, aus dem Zielstrahl beim Bauen und
  Abbauen geht sie heraus, im engen Gang ohne Nische lässt sie ihn vorbei. Ein Rechtsklick mit Block oder Werkzeug auf
  sie zählt als „du stehst im Weg“ statt als Ansprechen. Gemessen mit einem Geist-Spieler (WegProbe): Berührungen in
  Tür, Gang und auf freiem Feld von 3–4 auf 0.
- **Spiel-Bauwerke stehen richtig im Boden:** Der Wüstentempel schwebte 14 Blöcke über seiner eigenen Schatzkammer,
  Iglu-Keller und Dorfwege lagen zu hoch. Jetzt beginnt jede Vorlage so tief unter den Füßen, wie sie im Spiel in den
  Boden reicht; Fallgrube, Keller und Gänge werden ausgehoben (live: 9 TNT und die Kammer unter der Oberfläche, nichts
  schwebt). Bauwerke mit TNT, Lava oder Spawnern baut ein Spieler ohne Stufe „gefährlich“ jetzt ohne diese Blöcke statt
  gar nicht. „Kannst du mir einen Wüstentempel bauen?“, „ein Ozean Monument“, „einen roten Riesenpilz“ und
  „Variante zwei“ treffen die Vorlage; „Kirschbaum“ und „große Eiche“ fängt der Kunstbaum nicht mehr ab.
- **Erzeugen ohne Stocken:** /bm spielbauwerk schreibt die Datei im Hintergrund direkt aus den Chunk-Aufnahmen statt den
  Quader im Server-Tick zu erfassen; nur noch veränderte Zellen (antike Stadt rund 48 000 statt 1,2 Mio. Einträge, alle
  Vorlagen zusammen 4,7 statt 20 MB). Abgebrochene Läufe hinterlassen nichts im Katalog, Plätze werden nie doppelt
  vergeben.
- **Sicherheit:** Ein Spieler konnte sich mit „merk dir das Bauwerk als iglu_1“ den Namen einer Vorlage sichern; baute
  danach ein Admin „ein Iglu“, kam das Spieler-Bauteil mit Admin-Rechten. Namen aus der Sammlung sind jetzt gesperrt,
  Dateien gehen gemerkten Bauteilen vor.
- **Katalogsuche:** „/bm katalog mine“ listete alle Familien, „erz“ alle Spiel-Bauwerke; die Herkunft sucht jetzt nur
  über die Stichwörter „spiel“ und „technik“.
- Ein Auftrag an einer noch nie besuchten Stelle (`/bm bauenbei`, Warteschlange, Vera) hielt den Server bis zu 4,4 s an,
  weil der Bauplatz synchron erzeugt wurde. Jetzt lädt der Baumeister ihn vorher – auf Paper im Hintergrund, auf
  Spigot höchstens 2 Chunks je Tick („Ich lade erst den Bauplatz …“). Gemessen: 4,4 s → 0,08 s für den Befehl.
- Ein nach Süden gebauter Akkumulator (`akkumulator_4bit`) startete mit dem Wert 8 statt 0: Ein Speicher fing beim
  Bau einen Zwischenzustand ein. Jeder frisch gebaute Speicher beginnt jetzt bei 0, in jeder Richtung.
- Client-Mod: `/kbau stop` während der Planung verwarf nur das Ergebnis, die Anfrage lief weiter, und der
  Baumeister-Host rechnete den Plan samt Nachbesserungen zu Ende. Jetzt schließt der Stopp die Verbindung, und der Host
  hört auf.
- `/bm gelaende` legte für denselben Ort jedes Mal einen neuen Platz in der hohen Geländewelt an – der Reisepunkt
  zeigte nur noch auf den letzten. Derselbe Ort mit demselben Radius führt jetzt an den ersten Platz zurück.
- `/bm weltbau rückgängig` ging nur bis zum nächsten Neustart – danach waren alle Kacheln vergessen. Jetzt überstehen
  sie den Neustart (eigener Ordner `rückgängig-weltbau/`, gleiche Grenzen und Prüfungen wie `/bm rückgängig`).
- Ein Rückgängig, das ein Neustart unterbrach (oder das noch in der Warteschlange stand), war verloren, und der halbe
  Bau blieb stehen. Der Eintrag bleibt jetzt bis zum Ende des Zurücksetzens gespeichert und lässt sich nach dem
  Neustart wieder aufrufen.
- `/bm rückgängig` überschrieb, was andere nach dem Bau an derselben Stelle gebaut hatten – auch eine gefüllte Truhe.
  Jetzt bleiben solche Blöcke stehen, und die Meldung sagt, wie viele. Rückgängig-Einträge von vor dem Update
  setzen weiter wie bisher zurück.
- Burg, Mauer, Brücke, Garten oder Baum ohne Materialangabe vom Modell wurden verworfen („Schritt 1: block fehlt“).
  Jetzt nimmt der Baumeister das Standardmaterial (Steinziegel, Eichenzaun, Eichenstamm) und baut.
- Ein Bauplan mit einem Gegenstand statt Block (z. B. Elytren) wurde still mit Stein gebaut. Jetzt geht er zuerst zur
  Nachbesserung ans Modell; erst ohne freie Runde bleibt es beim Ersatzblock.
- Vera fand Diamanten unter y = 0 nicht: gesucht wurde nur `diamond_ore`, dort liegt aber Tiefenschiefer-Erz. Jetzt
  zählen alle Formen eines Erzes, Gold auch im Nether.
- `/mods` nannte auf Paper 26.2 „Minecraft 26.2.build.135“ – eine Fassung, die kein Launcher kennt. Jetzt „26.2“.
- Statt „Verbindung zum LLM abgebrochen (IOException)“ steht im Chat ein verständlicher Satz, wenn der PC mit der KI
  nicht verbunden ist.
- Auf Servern, deren Welt nicht „world“ heißt, zählten keine Tagesaufgaben und Vera bot kein Abenteuer an. Die
  Vorgabe ist jetzt die Hauptwelt samt Nether und End, wie immer sie heißt; der Name im Chat kommt aus
  `spielwelt-name`.
- Das Hilfebuch zeigt die Knöpfe Farmwelt, Plotwelt und Grundstück nur noch, wo es Warp bzw. PlotSquared gibt.
- Eisenfarm läuft rund um die Uhr: Bisher sahen die Bewohner den Zombie im Stehen, gerieten in Panik und schliefen
  nie – nach einem Tag kamen keine Golems mehr. Jetzt ein Zombie für die Nacht, den nur Liegende sehen, und einer für
  den Tag hinter Falltüren, die nachts zuklappen. Auf beiden Testservern in allen vier Richtungen über einen Tag und
  zwei Nächte geprüft.
- XP-Farm: Keine Bahn bleibt nach dem Bau trocken, und kein Zombie springt mehr aus dem Kanal auf die Fläche.
- Lücken aus zwei Sicherheitsprüfungen geschlossen, jede mit Gegenprobe: Paar aus Bauteil- und Plan-Hälfte
  ungeprüft, zu tief verschachteltes Text-JSON, Topfscherben und Feuerwerk ohne Wertprüfung, Konsolenrechte für
  Befehlsblöcke, „merk dir das Bauwerk“ über riesige Bereiche samt falscher CoreProtect-Einträge, Befehle ohne
  vollständige Anzeige bestätigbar, Vera-Befehle nur über eine Sperrliste geprüft.
- Veras Gehör über die App bricht mit zwei Spielern im Voice-Chat nicht mehr ab.
- XP-Farm: Die zwei Beutetruhen ließen sich nicht öffnen – sie lagen unter der Glasscheibe, ringsum Boden und
  Trichter. Jetzt liegen sie vor der Scheibe im Boden; die Beute ist auf dem Testserver bis in die Truhe geprüft.
- Vera hält beim Folgen enger Schritt: Ziel ist jetzt du selbst (Halt bei 3 Blöcken). Gemessen in der Natur-Welt im
  Mittel 2,4–3,8 statt 2,8–5,4 Blöcke Abstand, in den Bergen kein Stehenbleiben mehr 5–6 Blöcke hinter dir.
- Die erste Ansage nach dem Beitreten stockt nicht mehr (Sprach-Kodierer vorgewärmt).
- Veras Stimme im Voice-Chat stockt nicht mehr bei Speicherpausen des Servers und zwischen den Sätzen: eigener Sender
  mit 200 ms Vorlauf, festem Takt und Nachholen, ein durchgehender Strom über alle Sätze.
- Vera bleibt nicht mehr am Startpunkt stehen, wenn ihre Spur abreißt (Schnee, Blockkanten, Boot): Die Spur zählt nur,
  solange sie zu dir passt, sonst geht sie direkt zu dir; ab 22,5 Blöcken Abstand zu dir holt sie sich heran.
- Umlaute an Wortgrenzen: „öffne mein Tagebuch, Vera“ und „… über das ganze Grundstück“ werden jetzt verstanden.
- Vera läuft nicht mehr zum Startpunkt zurück, wenn du einen anderen Weg gehst: Ihr Ziel liegt auf ihrer Seite statt
  „hinter deinem Rücken“ nach der Blickrichtung, und ohne Weg nimmt sie den neuesten erreichbaren Punkt deiner Spur
  statt den nächsten (der oft auf einem alten Wegstück lag). Sie hält jetzt erst bei 3 und läuft ab 4 Blöcken los
  (vorher Anlaufen und Halten bei derselben Schwelle) und holt gleitend auf: in der Natur-Welt im Mittel 2,8–5,4 statt
  4,2–6,5 Blöcke Abstand.
- Vera folgt in Höhlen, auf Wendeltreppen und an Schluchten, statt festzuhängen oder sich in den Fels zu teleportieren:
  Sie läuft deinen Weg nach, wenn der Platz schräg hinter dir im Stein oder hinter einer Wand liegt, und landet bei
  einem Teleport auf deiner Spur. Gemessen im Gang mit Parallelgang: vorher 120 Ticks im Stein, jetzt keiner.
- Hört Vera dich im Voice-Chat nicht (Baumeister-App aus), sagt sie es jetzt – einmal sofort, danach höchstens alle
  10 Minuten – statt deine Sätze still zu verwerfen.
- Vera hört dich im Voice-Chat wieder: Wer sie einmal gerufen hat, bekommt sie jetzt bei jedem Beitreten zurück, bis
  „tschüss“. Vorher fiel man nach einem Wiederkommen oder zwei Neustarts von der Liste, Vera blieb weg, und ohne sie
  hört das Plugin niemanden. Wer im Voice-Chat ist und Vera nie gerufen hat, bekommt einen Hinweis, wie man sie holt.

### Neu
- Abenteuer-Tagebuch: „Vera, zeig mein Tagebuch“ öffnet ein Buch mit allen Etappen und der Zeit, die jede gedauert
  hat; nach dem Drachen öffnet es sich von selbst. Es kommt nie ins Inventar (Fair-Play).
- Vera erzählt Minecraft-Witze („Vera, erzähl mir einen Witz“) – ohne KI, keiner doppelt, bis alle dran waren.
- Rangliste: „Vera, wer ist am weitesten?“ zeigt die fünf Weitesten auf dem Server samt Hardcore-Bestleistungen und
  deinen Platz. Vera hüpft vor Freude, wenn du eine Etappe schaffst, und kommt mit Herzen.
- Vera hat ein Outfit: Elytren, violette Lederhose und Stiefel mit Amethyst-Verzierung, Laterne in der Hand. Sie ist
  fröhlicher und frecher (Prompt), jubelt abwechslungsreich und warnt mit wechselnden Sätzen.
- Kreativmodus im Abenteuer: normal pausiert es (Vera darf dann wieder geben und bauen lassen) und geht im
  Überlebensmodus weiter; im Hardcore endet es.
- Abenteuer: Boss-Leiste mit Etappe und Ziel (rot im Hardcore), dazu Titel, Klang und Totem-Partikel bei jeder
  geschafften Etappe.
- Abenteuer mit Vera in der Farmwelt: „lass uns Minecraft spielen“ (normal) oder „… hardcore“ (ein Leben) startet
  eine Geschichte in 14 Etappen vom ersten Holz bis zum Enderdrachen. Vera erkennt den Fortschritt, sagt das nächste
  Ziel an, zeigt auf „wo geht's lang?“ den Weg (Bäume, Dorf, Ruinenportal, Netherfestung, Festung, Drache) und
  warnt vor Nacht, Hunger, wenig Leben und Creepern. Im normalen Modus kämpft sie mit. Solange das Abenteuer läuft,
  gibt sie nichts, führt keine Befehle aus und teleportiert nicht. `/bm begleiter abenteuer [normal|hardcore|stand|aus]`.
- Schnellaufträge rücken neben den Bestand: Würde ein fester Plan (Fort Knox, Bunker, Pool, Hochhaus …) ein
  bestehendes Bauwerk überbauen, sucht der Baumeister die nächste freie Stelle daneben und sagt, wohin („Da steht
  schon etwas – ich baue 23 Blöcke weiter rechts“). Vorher wurde der Auftrag verworfen, und das Modell schaffte Fort
  Knox neben einem Haus nicht.
- Vera gibt Gegenstände ohne Modell, wenn der Wunsch klar ist („gib mir 16 Fackeln“, „kannst du mir Elytren geben?“,
  „einen Stack Fackeln“) – nur bei sicherem Treffer im Register, Prüfung wie immer (Kreativ oder Recht).
- Vera bündelt die Befehle einer Antwort: Braucht einer eine Rückfrage, warten alle auf das „ja“ und laufen danach
  der Reihe nach; „mach das rückgängig“ deckt das ganze Bündel ab.
- Pool ohne LLM: „bau mir einen (kleinen/großen) Pool“ baut ein eingelassenes Becken mit Wasser auf Bodenhöhe,
  Terrasse, Leiter und Licht. Vorher fünf Anläufe über das Modell, darunter Wasser unter einer Abdeckung und eine
  Mulde mit 14 Blöcken Wasser.
- Vera reicht klare Bauaufträge („bau mir …“, „kannst du mir … bauen?“) ohne Modell an den Baumeister – sofort und
  auch, wenn die App gerade einen Bauplan rechnet (vorher HTTP 503, Auftrag verloren). „Pull“ nach einem Artikel
  wird als „Pool“ gelesen; auf unverständliche Sätze fragt Vera nach, statt etwas zu tun.
- Wer über Simple Voice Chat spricht, wird nicht mehr zusätzlich über das App-Mikrofon gehört: Das Plugin meldet der
  App die Spieler im Voice-Chat, die App lässt ihre Sprechtaste ruhen, und Sätze vom App-Mikrofon dieser Spieler
  verwirft das Plugin.
- Vera versteht Mitspieler: Wer in Hörweite einer Vera steht, redet im Chat und im Voice-Chat mit ihr, auch ohne
  eigenen Begleiter; sie handelt mit dessen Rechten. Wegschicken, Mitnehmen und Rückgängig bleiben beim Besitzer.
- Neue Fähigkeiten von Vera: Orte merken und hinbringen (auch zum letzten Tod und zum Bett, Teleport nur im
  Kreativmodus oder mit `baumeister.begleiter.reisen`), Mitspieler und Orte finden, Erinnerungen nach Minuten,
  „was ist das?“ für den angeschauten Block oder das Tier.
- Begleiter „Vera“ (Name einstellbar): „Hey Vera“ oder `/bm begleiter` ruft einen Helfer, der folgt, im Chat antwortet
  (LLM mit eigener Grammatik `begleiter`), exakt rechnet, Blöcke in der Nähe sucht, Notenblock-Lieder spielt,
  Bauaufträge an den Baumeister weitergibt und Gegenstände gibt – Letzteres nur im Kreativmodus oder mit
  `baumeister.begleiter.geben`, Erze suchen im Überlebensmodus nur mit `baumeister.begleiter.suchen`. Seine Antworten
  liest die Baumeister-App auf dem PC des Spielers vor (`POST /baumeister/v1/begleiter/sagen`).
- Zwischenschicht aus den Minecraft-Bauvorlagen (189 Vorlagen aus dem Server-JAR, auf dev01 alle geladen): ganze Dörfer („ein
  Wüstendorf mit 8 Häusern“ – Straße vor dem Spieler, Häuser mit der Tür zur Straße, Dorfplatz am Ende),
  Dorfgebäude in fünf Stilen (Wiese, Wüste, Savanne, Schnee, Taiga; Vorgabe ist das Biom unter dem Spieler), Iglu,
  Segelschiff, Schiffswrack, Endschiff, Wachturm, Ruinenportal, Zelt, Fossil, Ruine. Reine Vorlagen-Aufträge bauen ohne
  LLM in Millisekunden. Schafft das LLM bei einem neuen Bau keinen Plan oder ist es nicht erreichbar, baut der
  Baumeister die passende Vorlage, statt abzusagen („ein Haus mit Pool“ → Dorfhaus). Vera kennt die Vorlagen.
- Gegenstände und Blöcke aus dem ganzen Register des Servers (ItemNames): Vera und Baupläne finden die echte ID
  auch bei Verwechslungen („redstone_comparator“ → comparator), deutschen Namen („Fackeln“, „Diamant Spitzhacke“)
  und Tippfehlern. „redstone“ als Block ist Redstone-Staub statt Ersatzblock Stein.
- Vera erklärt die Bedienung des Baus, in dem man steht: Das Baubuch hält die Erklärung des Baumeisters und die
  Bedienhinweise der Bauteile (gilt für Bauten ab jetzt).
- Die Reparatur sagt, was sie zurücksetzt („8736× dark_oak_slab“).

- Hörfehler: „Rapstone“, „Redstein“ u. Ä. werden vor jedem Bauauftrag zu „Redstone“ (sonst verfehlte „ein Rapstone
  Computer“ die Prozessor-Werkstatt und das LLM legte Redstone-Staub auf 55 Reihen). Vorlagenwörter ab 5 Zeichen
  vertragen ein falsches Zeichen, „Iglo“ ist ein Iglu, kalte Gewässer-Biome geben Schneedörfer.
- Reparieren: Jeder fertige Bau des Baumeisters kommt ins Baubuch (`plugins/Baumeister/bauten/`, Soll-Zustand Block
  für Block, bis 100 000 Blöcke). „Vera, reparier das“ setzt im Bau, in dem der Spieler steht, fehlende oder durch
  anderes Material ersetzte Blöcke zurück – als normaler Bauauftrag mit Rechteprüfung und Rückgängig. Umgelegte Hebel
  und offene Türen bleiben. „Rückgängig“ und Umbauten halten das Baubuch aktuell. Fremde Maschinen repariert Vera nicht.
- Bauprompt kleiner: Die vollen Beschreibungen der Module (~1850 Token) gehen nur bei Redstone-, Maschinen- und
  Farmaufträgen mit; sonst Name und Größe. Ein Haus spart ~1640 Token – mehr Platz für den Plan (vorher 741 Token
  bei 8192 Kontext) und kürzere Wartezeit.
- Bauauftrag mit neuem eigenständigem Bauwerk („ein Haus“, „einen Redstone Computer“) baut frisch am Standort,
  auch wenn in der Nähe ein Bau im Gedächtnis ist (plan/OrderIntent). Vorher plante das Modell so etwas als Änderung
  des alten Baus – zweimal nur Weg und Zaun am alten Platz.
- Begleiter: Aktion `recipe` – Rezepte aus den Rezepten des Servers (Werkbank, Ofen-Arten, Steinsäge), nicht aus dem
  Gedächtnis des Modells. Vera kennt die getesteten Maschinen und Farmen des Baumeisters und weiß, dass es keinen
  Schnee-Befehl gibt.
- Begleiter: Rückfrage vor fill/setblock/clone in Worten („Das macht 726 Blöcke um dich herum zu redstone“), vorher
  gesicherter Bereich und „mach das rückgängig“ (CoreProtect protokolliert vanilla-fill nicht). Prompt: Maschinen
  reparieren kann Vera nicht – ehrlich sagen statt einen Befehl zu raten.
- Begleiter wartet höchstens 45 s auf das Modell (vorher die Bau-Grenze von 900 s samt zwei Wiederholungen) und
  sagt nach 8 s, dass er noch nachdenkt; danach nennt er den Grund. Prompt: Gegenstand gewünscht → geben, nicht
  suchen; keine Wiederholung der letzten Antwort.
- Begleiter für Admins: Aktion `command` führt beliebige Befehle als der Spieler aus (Recht
  `baumeister.begleiter.befehle`, Vorgabe op). Folgenreiche Befehle erst nach „ja“ (30 s). Der Kontext nennt dem
  Modell, ob Befehle und Geben erlaubt sind.
- Begleiter im Spiel über Simple Voice Chat (softdepend `voicechat`, API 2.6.0): Sprachpakete des Spielers mit
  gerufenem Begleiter gehen gesammelt an den Host (`/begleiter/hoeren`), Veras Antwort kommt als Ton
  (`/begleiter/stimme`) und spielt an ihrer Position. Nur angesprochene Sätze oder ein laufendes Gespräch wirken.
- Weltbau mit Küste: Meer, Häfen und Buchten kommen aus der OSM-Küstenlinie (`natural=coastline`, `SeaMask`) statt
  allein aus dem Höhenmodell. Falsch erhöhtes Land im Meer wird bis auf Meereshöhe abgetragen (höchstens 24 Blöcke),
  der Meeresboden fällt vom Ufer weg ab (bis 12 Blöcke), flaches Land am Meer wird Strand. Eine Etappe, deren Küste
  nicht zum Gelände passt (verdrehte Laufrichtung), bleibt ohne Küste. Anlass: Sydney – das Höhenmodell führt
  Darling Harbour/Cockle Bay als Land (11,7 m).
- Häfen und Buchten als Wasser-Relation: Der Weltbau fragt `natural=water`-Multipolygone mit ab; `water=harbour`,
  `bay`, `sea` u. a. werden Meer am Meeresspiegel, Inseln (innere Ringe) bleiben Land, Seen und Flüsse bleiben
  Wasserflächen. In Sydney gibt es an Circular Quay keine Küstenlinie, nur die Relation „Port Jackson“.
- Gruben am Ufer: Landsäulen bis 4 Zellen vom Meer, die mehr als 3 Blöcke unter dem Meeresspiegel liegen (kaputte
  Tiefenpixel, bis y −200), schüttet der Weltbau mit Stein auf; Wiese, Weg und Strand der Säule stehen obenauf.
- Stadt-/Weltbau unter Paper: fehlende Chunks werden außerhalb des Hauptthreads geladen bzw. erzeugt, das Ticket kommt
  erst danach (`ChunkHolder`). Vorher erzeugte jedes Ticket den Chunk synchron – auf dev01 bis 3,6 s Stillstand je
  Chunk. Unter Spigot bleibt der alte Weg. Die Schlusszeile „stadt | ende“ nennt `chunks_async`.
- Schnellaufträge verstehen Geschosszahlen als Wort („zwanzig Stockwerke“, „zehnstöckig“, bis 49) und Grundflächen
  mit „mal“ oder „×“ („20 mal 24“) – vorher gingen solche Aufträge für Minuten ans LLM.
- Stadt- und Weltbau laufen unabhängig von der KI: Sie warten nicht mehr auf eine laufende LLM-Planung (vorher bis zu
  900 s). Wird ein KI-Plan fertig, während ein Stadt- oder Weltbau läuft, merkt sich der Baumeister ihn und baut ihn
  danach von selbst; „stopp“ verwirft ihn, `/bm status` zeigt, dass er wartet. Gebaut wurde Stadt und Welt schon immer
  ohne KI (OpenStreetMap und Höhendaten).
- Client-Mod: laufende Anzeige in der Aktionsleiste über der Hotbar – Blöcke, Prozent, geschätzte Restzeit bzw.
  Pausengrund mit „[K] weiter“.
- Host-App: „Speichern …“ neben „Leeren“ sichert die Live-Konsole als Textdatei (mit Version und Zeitpunkt).
- Vorbereitung für ein eigenes, kleines Baumeister-Modell (`tools/train/README.md`): ein Lehrset-Generator
  (Auftragstext → Plan-JSON aus den festen Bauwegen, nur Pläne ohne jeden Prüfbefund), ein Messgerät für die
  Annahmequote über 24 feste Testaufträge im Gespräch des Plugins, ein QLoRA-Trainingsskript für Qwen2.5-Coder 1.5B und
  der GGUF-Export für die Host-App. Das Plugin selbst ändert sich nicht.
- Bauwerk-Dateien ohne WorldEdit lesen (.schem v1–v3, .litematic, Strukturdateien .nbt) und in Bauschritte
  zurückübersetzen (fill, walls, cylinder, line, set, door), mit Block-für-Block-Vergleich des Rückbaus. Echte Bauten
  kommen so als Vorbilder ins Lehrset (`--vorbilder`, Auftrag je Datei in `vorbilder.json`).
- Minikarte für Bauwelten: `/bm karte` gibt eine Karte, die mitwandert und sich mit dem Blick dreht (oben ist, wohin
  man schaut; `/bm karte drehen aus` = Norden oben). Darauf: die Plotgrenze als roter Rahmen, Straßen des Stadt- und
  Weltbaus weiß, andere Spieler, die laufende Baustelle (rotes X mit Fortschritt), Baumeister und Helfer sowie die
  Reisepunkte (Städte, Gelände, eigene Orte).
  - Zoom mit der Karte in der Hand: Linksklick hinein, Rechtsklick hinaus, je Klick ×1,25 (mit Schleichen ×2), von
    1/16 Block je Kartenpunkt (ein Block 16 Pixel groß) bis 64 (rund 8 km quer); oder `/bm karte zoom 1,5`. Solange
    man sie hält, setzt und bricht man keine Blöcke.
  - Wegpunkte: `/bm karte punkt <Name> [x z]` · `punkte` · `weg <Name>` · `ziel <Name>` – das Ziel (Wegpunkt oder
    Reisepunkt) steht mit Entfernung auf der Karte, am Rand in seiner Richtung, wenn es weiter weg ist.
  - Die ganze Karte ist aufgedeckt: Ein Vorab-Scan liest die Regionsdateien aller Kartenwelten direkt von der Platte
    (eigener Thread, niedrige Priorität; der Server lädt dafür keinen Chunk) und füllt daraus die Übersicht – alles,
    was je erzeugt wurde, steht sofort auf der Karte. Danach alle 10 Minuten nur geänderte Regionsdateien. Dazu
    schreibt die Karte beim Laden und Entladen jedes Chunks mit; gespeichert unter `plugins/Baumeister/minikarte/<welt>/`.
  - Noch unbekannte Stellen sind ein dunkles Schachbrett statt durchsichtig – vorher schien das beige Kartenpapier
    durch und das Bild wirkte im Rahmen verschoben.
  Erlaubt mit `baumeister.bauen` oder `baumeister.reisen`; Einstellungen unter `karte.*` in der `config.yml`. Gelesen
  wird mit festem Zeitbudget je Tick, die TPS werden nie abgefragt – Ersatz für Cartographer2, das auf dev01 den
  Server-Thread auslastete. Für Admins schreibt `/bm kartenbild <welt> <x> <z> [zoom] [blick]` das Bild als PNG nach
  `plugins/Baumeister/minikarte/`.
- Der Baumeister bessert LLM-Pläne selbst nach, statt sie in eine Reparaturrunde zu schicken oder zu verwerfen
  (`PlanAutoFix`): Grundriss von Haus, Hochhaus, Burg und Garten in den gültigen Bereich, Vollklötze hohl, Pfeiler
  unter schwebenden Teilen (bis 32 Blöcke Höhe), knapp zu große Bauten (bis 30 % über `bau.max-ausdehnung`) gekürzt.
  Der Spieler liest im Chat, was nachgebessert wurde; die App bekommt es mit der Ergebnis-Meldung.
- Bauteile ohne erkanntes Maschinenwort werden nicht mehr verworfen: Besteht der Plan überwiegend aus Bauteilen
  (ein Zahlenschloss, eine Klingel), wird er gebaut; sind sie nur Verzierung eines Gebäudes, fallen sie weg.
- LLM-Anfragen werden bei Verbindungsabbruch, verweigerter Verbindung und HTTP 502/503/504 nach 3 s und 10 s
  wiederholt (nicht bei Zeitüberschreitung und 400).
- App: Der Reiter „Verlauf“ zeigt oben die Zählung (gebaut, davon selbst nachgebessert, verworfen, abgesagt), im
  Tooltip des Ergebnisses steht, was nachgebessert wurde und wie viele LLM-Antworten nötig waren. Die Client-Mod
  meldet dasselbe.
- Bausteine eines Prozessors in der Maschinenbibliothek, jeder im Spiel geprüft (MachineProbe, zwei Baurichtungen):
  `d_speicher` (getakteter D-Speicher über verriegelte Verstärker), `register_4bit` (vier davon, ein Takt),
  `alu_1bit` (Rechenwerk-Scheibe mit UND, ODER, XOR und Addition samt Übertrag, alle 32 Belegungen),
  `vergleicher_2bit` (A>B, A=B, A<B) und `addierer_2bit`.
- Verbundene Prozessor-Teile (Stufe 2), ebenfalls im Spiel geprüft: `addierer_4bit` (vier Volladdierer, der Übertrag
  läuft von Stufe zu Stufe) und `akkumulator_4bit` – jeder Takt addiert B zum gespeicherten Wert (Master-Slave-Speicher
  hinter dem Rechenwerk, Rückführung in dessen A-Eingänge). „Bau mir einen Prozessor/Computer aus Redstone“ baut ohne
  LLM eine Prozessor-Werkstatt mit dem Akkumulator in der Mitte, dazu Takt, Zähler und ALU-Scheibe.
- Baumeister-Client (`client/`): Fabric-Mod für Minecraft 1.21.11, die ohne Server-Plugin mit der eigenen Spielfigur
  baut – wie ein Spieler (Rechtsklick mit Schleichen, Blockzustand über die Item-Komponente `block_state`, Wegsuche zu
  einem Standplatz in Reichweite, Schicht für Schicht) oder per `/setblock`/`/fill` (OP). Jede eigene Eingabe hält den
  Bau im selben Tick an, `K` bzw. `/kbau weiter` macht weiter; Prüfdurchgang mit einmaligem Nachbessern, Rückgängig,
  Anzeige oben links, Ergebnis an die App. Plan-Logik aus dem Plugin (`PlanPrompt`, `LlmProtocol` neu in `plan`).
- Plot-Modus für PlotSquared: „Baumeister, bau das World Trade Center auf meinem Plot“ bebaut den ganzen Plot, auf
  dem der Spieler steht – Hauptbau (LLM, Recherche oder Schnellauftrag) mittig, dazu Rasen, Hecke mit Eingang, Weg mit
  Laternen zur Front, Blumenbeete und Azaleen. Die Recherche verkleinert echte Bauwerke so, dass sie auch in der Breite
  auf den Plot passen; ein zu großer Plan geht zur Nachbesserung, ein zu großer Schnellauftrag (Fort Knox auf 42 × 42)
  wird mit Maßen abgesagt. Fremde Plots sind tabu, was schon auf dem Plot steht, schützt der Überbau-Schutz
  („ersetzen“ hebt das auf).
- Ergebnis im Spiel an die App (`gui.ergebnis-melden`, Vorgabe an): gebaut (Blöcke, Plot), verworfen (mit Grund),
  abgesagt oder abgebrochen – die App zeigt es in Karte, Konsole und im neuen Reiter „Verlauf“.

### Entfernt
- Veras „Moment, ich denke noch nach …“ (hing an Ticks und kam mit `/tick rate 2000` bei fast jeder Frage).

### Geändert
- Vera führt ohne Rückfrage nur noch Harmloses für dich selbst aus: Zeit, Wetter, Chat, eigener Spielmodus, Fliegen,
  Heilen, Effekte, XP, Geben ohne Daten, eigener Teleport. Alles andere – auch jede Zeile mit Daten in `{…}` und jedes
  fremde Ziel – erst nach einem getippten „ja“.
- Drehen und Spiegeln nach den Regeln von Minecraft für jeden Zustand; ausdrücklich genannte Zustände bleiben, und was
  sich nicht umsetzen lässt, meldet der Baumeister, statt es still wegzulassen.
- Rechte gelten beim Setzen, nicht beim Auftrag – auch in Warteschlange, Vorschau und Fortsetzung.
- „Merk dir das Bauwerk“: nur mit Baurecht im ganzen Bereich; der Name gehört dem, der speichert; Daten nur von
  Admins, ältere Bauteile laden ohne Daten.
- Fallende Gegenstände unterdrückt der Bau nur noch direkt neben gerade gesetzten Blöcken, nicht mehr auf der ganzen
  Baustelle.
- Vera führt Befehle nach einer **gesprochenen** Bitte nur noch nach einem **getippten** „ja“ aus – auch harmlose
  wie „mach Tag“. Ein Hörfehler oder ein fremder Satz über die App löst so nie einen Befehl aus.
- dev01: Server unter `/srv/minecraft` (NVMe), Dienst, Start-Skript und Sicherung zeigen dorthin; ohne eingehängte
  Platte startet der Dienst nicht mehr (vorher hätte er eine leere Welt angelegt). Neuer Name in der Serverliste
  („✦ Baumeisterland ✦ CityBuild & Abenteuer / KI baut mit • Begleiterin Vera • 26.2“) und ein neues, flächiges Bild.
  Paper schneller bei Explosionen, Truhen und schnellem Fliegen, Chunks werden im Hintergrund geschrieben; Java 25 mit
  kompakten Objektköpfen (gemessen 8–9 % weniger Heap, 45 s bis 15 min nach dem Start). Ein Chunk speichert höchstens
  16 Pfeile und Erfahrungskugeln und je 8 Enderperlen, Feuer- und Schneebälle (vorher unbegrenzt) – Fallen und
  Farmen machen Chunks nicht mehr schwer.
- Nachbesserung großer Pläne: Die Korrekturrunde schickt nur noch Auftrag, Fakten, den letzten Plan und die
  Fehlerliste – vorher alles noch einmal plus jeden alten Plan. „XP-Farm“ kam so auf 8 028 Token bei 8 192 Kontext
  („Prompt zu lang“), und der Auftrag war verloren.
- Das Gelände-Datapack bekommt beim Start die Pflichtschlüssel neuerer Minecraft-Fassungen (ohne sie startete 26.2
  nicht), die Minikarte findet die Regionsdateien im neuen Weltordner von 26.x.
- Logik-Formeln dürfen 480 statt 160 Zeichen lang sein, auch im Bauplan des Modells (Schema und Host-Grammatik). Für
  das Modell gilt das erst mit der neuen Host-App auf dem Spiele-PC.
- Referenzhöhe (Recherche) ist im letzten Versuch kein Absagegrund mehr, solange der Plan mindestens 30 % der
  Vorbildhöhe erreicht – gebaut wird mit Hinweis.
- Schnellgang realistischer: Die Schätzung „Block für Block“ rechnet das Laufen der Helfer mit ein (gemessen Faktor
  ~3). Ein Bunker mit 2 Ebenen steht in 79 s statt 331 s; vorher liefen Bauten bis 5,5 min Block für Block, obwohl ab
  `bau.zieldauer-sekunden` (120) der Schnellgang gelten soll.
- Bunker und Fort Knox ohne LLM, unter UND über der Erde: „Baumeister, baue mir hier Fort Knox“ baut das Golddepot nach
  den echten Maßen (32 × 37 m, 13 m hoch, Wachposten an den Ecken, Zaun mit Torposten) samt Untergeschoss und Tresor
  über zwei Ebenen voller Gold; „bau mir einen (kleinen/großen) Bunker“ einen getarnten Eingang mit Panzertür und
  darunter 1–3 Ebenen mit Lager, Lüftung und Tresorraum. Innenräume werden ausgehöhlt, Leitern führen durch alle
  Decken, Eisentüren öffnen per Knopf.
- „Bau mir einen Taschenrechner (der rechnen kann)“: der im Spiel geprüfte 2-Bit-Addierer aus dem Logik-Compiler
  (A + B mit je 0–3), ohne LLM – auch mit Zusätzen wie „mit Redstone“ oder „schau im Internet nach einem Plan“.

### Geändert
- Bessere LLM-Pläne: Wortgleiche Schritte zählen nur einmal (an der Stelle des letzten Vorkommens) – kleine Modelle
  schrieben denselben Schritt bis zu 40-mal. Einzelne schwebende Blöcke (Gruppen bis 3, zusammen bis 8) und
  Glasscheiben außerhalb jeder Wand lässt der Baumeister selbst weg, statt den Plan in die Reparaturrunde und danach
  in die Absage zu schicken.
- Ein Bau, der bis an den Weltboden reichen würde, wird mit Begründung abgesagt; vorher wurden diese Zellen still
  übersprungen (in einer flachen Welt hätte ein Bunker das Grundgestein durch Luft ersetzt).
- Mehrere Helfer auch bei normalen Bauten: „bau mir eine Burg mit 6 Helfern“ (nur dieser Bau), `/bm helfer <0–16>`
  (gilt sofort für den laufenden eigenen Bau und für die nächsten, bis `/bm helfer auto` oder Neustart) und im Chat
  „mehr helfer“/„weniger helfer“ (je zwei). Im laufenden Bau verteilt der Baumeister den Rest des Abschnitts sofort
  neu; im Schnellgang steigt das Tempo anteilig mit. `/bm helfer` dürfen jetzt auch Spieler mit `baumeister.bauen`
  (für ihren eigenen Bau); den Stadtbau steuern weiter nur Admins. Ohne Wunsch gilt die Größenregel wie bisher.
- Recherche vor dem Planen: Nennt der Auftrag ein echtes Bauwerk („bau den Kölner Dom“), holt der Baumeister aus
  Wikipedia und Wikidata Höhe, Länge, Breite, Stockwerke, Art, Baustil, Material und drei Sätze Beschreibung und gibt
  sie dem LLM mit – 1:1 oder gleichmäßig auf `bau.max-ausdehnung` verkleinert. Der Plan-Prüfer schickt einen Plan
  zurück, dessen Höhe mehr als 20 % daneben liegt. Fail-open, 30 Tage Zwischenspeicher (`plugins/Baumeister/wissen/`),
  Config `llm.recherche`, `llm.recherche-kontakt` (Wikimedia verlangt eine Kontaktangabe). Abschaltbar auch in der
  Baumeister-App (Einstellungen → „Internet-Recherche erlauben“): Vor jeder Recherche fragt das Plugin die App
  (`GET /baumeister/v1/recherche`); was nachgeschlagen wurde, zeigt die App in Konsole und Karte.
- Zu einer Straße reisen: `/bm ort Eberdingen Keplerstraße`, `/bm ort 71735 Eberdingen kepplerstrasse 5` – Straße
  (tippfehlertolerant, ß/ss, „str“) und Hausnummer aus den Kartendaten der gebauten Stadt (Zwischenspeicher, kein
  Netz); mit Nummer geht es auf die Straße vor das Haus, Blick zum Haus. Dafür merkt sich jeder Stadtbau Mitte, Welt
  und Bauplatz in `plugins/Baumeister/stadt/staedte.json`.
- Maschinenhalle als Schnellauftrag ohne LLM: „bau mir eine (große/fette/kleine) Maschine“ stellt nützliche Anlagen
  aus der Bibliothek (Schmelzanlage, Sortierer, Sammelstelle, Zuckerrohrfarm, Wasser- und Abwärtsfahrstuhl) nach
  ihren echten Maßen mit 2 Blöcken Abstand in eine Halle mit Boden, hohlen Wänden, Tür, Fenstern, Dach und Licht –
  sofort statt nach Minuten. Klein = 2 Anlagen, ohne Zusatz 3, groß/fett/riesig alle 6.
- Städte an ihrer echten Stelle: `/bm stadt los echt` baut den geplanten Ort in der Stadtwelt dort, wo er auch in der
  Erdwelt liegt (dieselbe Projektion, dev01: airocean) – München und Nürnberg liegen dann 157 km auseinander statt
  nebeneinander. Ohne `echt` bleibt die Mitte unter dem Spieler.
- Postleitzahl statt Ortsname: `/bm stadt 71735`, `/bm stadt plz 71735 2000`, `/bm stadt 8001 ch` – strukturierte
  Nominatim-Suche nach der PLZ-Fläche (fünf Ziffern ohne Land: `stadt.plz-land`, Vorgabe `de`); der Ort heißt dann
  „71735 Eberdingen“. Gilt auch für Weltbau, Reise und Gelände.
- Stadtansicht im Baumeister-Host: Stadt- und Weltbau melden je Etappe eine Draufsicht (Kategorien Gebäude, Straße,
  Fußweg, Wasser, Grün, Baum, Gleis, Brücke) und einmal je Sekunde den Fortschritt an `/baumeister/v1/stadt`
  (`HostReporter`, `CityRaster`), asynchron und fail-open; Config `gui.stadt-anzeige`, `gui.url`.
- Weltbau im Host: Kachelübersicht der Erdwelt (fertig, gescheitert, wartend, laufend samt Phase, Automatik,
  Spieler) als Nachricht `welt`; frühere Kacheln bleiben auf der Karte stehen, statt von jeder neuen ersetzt zu werden.
- Ganze Karte vorab: Nach dem Planen legt der Stadtbau alle Kartenkacheln (1280 m) des Orts in Bau-Reihenfolge in den
  Zwischenspeicher, eine Abfrage zugleich; der Fortschritt zeigt „Karte 3/12“. Vorher stand der Bau bei jeder neuen
  Kachel bei „lädt Karte“ (dev01, Sindelfingen: 5,5 von 10 min). Der Weltbau legt die Karte der nächsten Kachel während
  des Baus in den Zwischenspeicher (gleiche Drossel, eine Abfrage zugleich).
- Stadtbau übersteht Pause und Neustart: Der Stand liegt unter `plugins/Baumeister/stadt/fortsetzen.json` (Ort mit
  Koordinaten, Welt, Mitte, erste unfertige Etappe, Pause). 10 s nach dem Serverstart geht es von selbst weiter –
  pausiert bleibt pausiert –, ohne Nominatim und mit der Karte aus dem Zwischenspeicher. `/bm weiter` setzt einen
  unterbrochenen Bau auch von Hand fort, `/bm stop` und das Bauende löschen den Stand. Config
  `stadt.fortsetzen-nach-neustart` (Vorgabe `true`).
- Lokaler Server: `server/windows/start.ps1` startet den von dev01 kopierten Server unter Windows (Java- und
  Datapack-Prüfung, Heap nach Arbeitsspeicher, G1 wie dev01); Anleitung `docs/lokaler-server.md`.
- Syntax-Reparatur der LLM-Antwort (`plan/JsonRepair`): Eine bei max_tokens abgeschnittene Antwort wird gebaut,
  soweit sie vollständig war (der halbe letzte Schritt fällt weg), statt verworfen zu werden und in der
  Reparaturrunde den Kontext zu sprengen. Dazu Markdown-Zäune, Vor-/Nachtext, Kommentare, fehlende und überzählige
  Kommas, einfache Anführungszeichen, Schlüssel ohne Anführungszeichen, `True/False/None`, Zeilenumbrüche in Texten und
  falsche Klammern. Der Spieler erfährt, was repariert wurde; eine nötige Reparaturrunde bekommt die kürzere,
  reparierte Fassung.
- Bauformen `castle` (Burg mit Mauerring, Zinnen, Wehrgang, Ecktürmen und Torhaus), `wall` (Mauerzug mit Zinnen und
  Wehrgang), `bridge` (Bogen- oder Balkenbrücke mit Geländer und Laternen), `garden` (Wege, Beete, Zaun mit Tor) und
  `tree` (Laub- oder Nadelbaum, 4–32 Blöcke); neue Planfelder `width` und `style`, Host-Grammatik nachgezogen. Das LLM
  nennt nur Ort, Maße und Material, die Geometrie rechnet das Plugin. Auch als Schnellauftrag ohne LLM („bau eine
  Burg“, „eine Brücke über 20 Blöcke“, „eine kleine Tanne“) mit Größe und Material („aus Sandstein“).
- Plan-Prüfer im Bauablauf: Tür/Fenster außerhalb der Wand, Angehängtes ohne Halt, eingemauertes Wasser, Vollklotz
  statt Hohlraum, schwebende und überlappende Teile gehen als kurze Rückmeldung in die Reparaturrunde; ein sauberer
  Plan kostet keinen zweiten LLM-Aufruf. Config `llm.plan-prüfer` (`streng` | `reparieren` | `aus`).
- Anbau mit fester Anschlusswand: Das Plugin wählt Bauwerk und Seite, gibt Wandebene, Bodenhöhe und freie Tiefe vor
  und rückt einen daneben, darauf oder hinein geratenen Plan an die Wand; die bestehende Wand wird geteilt statt ersetzt.
- Logik-Compiler mit bis zu 4 Ausgängen: Formeln mit `;` getrennt (`/bm logik S = A xor B xor C; U = A&B | C&(A xor B)`,
  im LLM-Plan im selben `expr`) teilen sich die Hebel, je Ausgang eine Lampe – Volladdierer, 2-Bit-Addierer,
  Vergleicher, Dekoder. Auf dem Testserver 16 Formeln × 4 Richtungen = 64/64.
- Maschinen `volladdierer`, `impulsverlaengerer` (Knopfdruck ~2,5 s länger), `schmelzanlage` (Ofen mit Trichtern) und
  `item_sortierer` (eine Sorte) – alle 28 Maschinen × 4 Richtungen = 112/112 auf dem Testserver.
- Stadt- und Weltbau: Straßenlaternen, Brücken aus OSM (gehobene Fahrbahn mit Rampe und Geländer, über Wasser mit
  Pfeilern), Gleise auf Schotter, Zäune/Hecken/Mauern mit Lücken an Einfahrten, Parkplätze mit Stellplatzlinien,
  Straßennamen-Schilder an Kreuzungen (beidseitig beschriftet, gewachst), Baumarten Eiche/Birke/Fichte.
- Erdwelt: Senken unter Meereshöhe ohne Verbindung zum Ozean bleiben trocken (Death Valley, Qattara), Seen unter 0 m
  bekommen ihre eigene Wasserfläche (Kaspisches Meer, Saltonsee), Polder bleiben trocken (`erde.senken`). Bei
  Netzausfall geschätzte Chunks werden neu gemalt, sobald die Höhendaten da sind, Spielerbauten bleiben
  (`erde/geschätzt.txt`, `erde.neu-malen`). Weltbau über der Datumsgrenze in zwei Overpass-Abfragen. `/bm wo` nennt
  Wasserfläche und trockene Senke.
- Komfort (Config `komfort:`): Fortschrittsbalken (BossBar) für Bau, Stadtbau und Weltbau; Auftrags-Warteschlange
  statt Absage (`/bm warteschlange`, `warteschlange abbrechen [platz|alle]`); Bauvorschau als Partikel-Umriss
  (`/bm vorschau <auftrag>`, „Baumeister, zeig mir …“, „ja“ baut); `/bm rückgängig` überlebt Neustart und `/bm neuladen`.
- Config-Migration: Fehlende Schlüssel kommen beim Start samt Kommentar in die bestehende Config, vorhandene Werte
  bleiben, vorher eine Sicherung unter `sicherung/`; eine kaputte Datei wird nie überschrieben. Die Prüfung beim Start
  und bei `/bm neuladen` meldet unbekannte Schlüssel (mit Vorschlag), falsche Typen und Werte außerhalb der Grenzen.
- `/bm leistung` (Admin): TPS, Tick-Abstand und Rechenzeit des Hauptthreads der letzten Minute, Heap, GC-Pausen,
  geladene hohe Chunks gegen das HeapGuard-Budget, laufende Aufträge und Warteschlangen. `/bm neuladen erzwingen`.
- `server/dev01/`: Startskript mit festem 5-GiB-Heap und begründeten G1-Optionen, systemd-Drop-in
  (`SuccessExitStatus=143`), dazu `docs/server.md` mit Empfehlungen und Rückweg.
- Config `stadt.gleiche-zellen-je-block` (Vorgabe 4, 1 = altes Tempo-Verhalten); `stadt.radius-max-ganz` steht jetzt
  in der Vorlage.
- Die ganze Erde 1:1 als eine Welt (Datapack-Dimension `baumeister:erde`, nach `/bm gelaende einrichten` und
  Neustart): Chunks entstehen beim Erkunden aus echten Höhendaten, Projektion Airocean (BuildTheEarth, MIT),
  Meereshöhe echt, Gebirge gleichmäßig abgesenkt. `/bm erde`, `/bm reise <Ort|lat,lon>`, `/bm wo`; Config `erde:`.
- Weltbau: `/bm weltbau <Ort> [radius]`, `weltbau auto an|aus`, `status`, `stop`, `rückgängig [tx tz]` baut
  OpenStreetMap kachelweise auf das echte Gelände der Erdwelt (Sockel am Hang, Straßen folgen dem Boden), schonend
  zu Overpass (eine Abfrage zugleich, 20 s Abstand). Eigenes Rückgängig je Kachel; Config `weltbau:`.
- Reisepunkte: `/bm orte` (anklickbar), `/bm ort <Name>`, `ort merken`/`löschen`; jede gebaute Stadt, jedes Gelände
  und jedes Reiseziel trägt sich selbst ein. Neues Recht `baumeister.reisen` (reicht allein für orte/ort).
- Logik-Compiler: `/bm logik <Formel>`, im Chat `Baumeister, logik: …` und im LLM-Plan `op: logic` bauen aus einer
  Formel (bis 5 Eingänge, deutsch/englisch/Symbole) eine minimierte, geprüfte Redstone-Schaltung mit Hebeln und Lampe.
  Auf dem Testserver 11 Formeln × 4 Richtungen bestanden.
- Gedächtnis: Der Baumeister merkt sich je Spieler den letzten Bau eine Stunde lang; Nachträge („Dach rot“, „ein
  Stockwerk mehr“) ändern genau diesen Bau (`mode: update`), Überflüssiges wird weggeräumt. „Baumeister, vergiss das“
  fängt neu an.
- Augen: Das LLM sieht den Bauplatz als Draufsicht und Vorderansicht in Zeichen statt nur als Liste.
- Gelände 1:1 aus echten Höhendaten: `/bm gelaende <Ort|lat,lon> [radius]`; mit `/bm gelaende einrichten` (Datapack,
  danach Neustart) in einer 4 064 Blöcke hohen Welt auch senkrecht 1:1 mit echter Meereshöhe. Höhen: Mapzen/AWS
  Terrain Tiles.
- Bauform `house`: Wohnhaus mit 1–4 Geschossen, Tür, Fenstern, Leiter, Satteldach und Einrichtung nach Größe.
- Schnellaufträge ohne LLM (Hochhaus mit N Stockwerken, Maschinen per Name); Auftragsfakten für das LLM mit Planabgleich und Rückfall.
- Maschinen `kombischloss`, `pfeilfalle`, `zaehler` (2 Bit), `zuckerrohrfarm` – je 4 Richtungen auf dem Testserver bestanden.
- Stadt: Innenhöfe (Multipolygone), Plätze als Fläche, keine Tunnel an der Oberfläche, Durchgänge; Overpass gzip, gepackter Kartenspeicher.
- Kisten und andere Behälter mit Inhalt werden nie überbaut.
- Steuerwörter im Chat (stopp, status, rückgängig …) gehen nie ans LLM, auch außerhalb des Stadtbaus.
- Tab-Vervollständigung nach Rechten, mit Aliasen und Vorschlagswerten.
- Ganzer Ort: Ohne Radius baut `/bm stadt <Ort>` den Ort so weit, wie Nominatim ihn umgrenzt (vorher fest 150 m).
- Kirchen und Design: Gebäudeteile (Kirchtürme, Turmhelme) mit eigener Höhe und Unterkante, spitze Helme, Farben und Baustoffe aus OSM für Fassade und Dach, Höhen bis 170 m.
- Zehn weitere geprüfte Maschinen: `nand_gatter`, `nor_gatter`, `xnor_gatter`, `t_flipflop` (Kupferbirne), `lampenreihe`, `nachtlicht`, `klingel`, `glocke`, `abwaerts_fahrstuhl`, `sammelstelle`. Die Funktionsprobe kann in Abläufen Befehle ausführen (Uhrzeit, Gegenstände) und Behälterinhalte prüfen.
- Neue geprüfte Maschinen: `halbaddierer` (Summe und Übertrag – erste Stufe eines Rechenwerks), `rs_speicher` (1-Bit-Speicher), `automatiktuer` (Eisentür mit Druckplatten), `wasserfahrstuhl` (Blasensäule). Die Funktionsprobe prüft jetzt auch Abläufe (Speicher) und Blockzustände (Tür offen, Blasensäule).
- Bauform `skyscraper` für Hochhäuser: Das LLM nennt Grundriss, Geschosse und Material, das Plugin baut Geschosse (4 Blöcke), Decken, Fensterbänder, Licht, Leiterschacht, Eingang und Dach. Bauteile setzt das LLM nur noch, wenn ausdrücklich eine Maschine verlangt ist.
- Schnellgang für große LLM-Bauten: Was Block für Block länger als `bau.zieldauer-sekunden` (120) bräuchte, setzt der Baumeister mit mehreren Blöcken je Tick.
- Großstädte in Etappen (256 m) mit Kartenkacheln (1280 m), Rückgängig auf der Platte ohne Obergrenze, Lastregelung gegen Server-Stillstand beim Erzeugen neuer Chunks, `/bm stadtwelt` für eine flache Bauwelt.
- Städte und Dörfer 1:1 aus OpenStreetMap: `/bm stadt <Ort|lat,lon> [radius]` plant Gebäude (Grundriss, Höhe, Etagen, Fenster, Eingang, Dach), Straßen, Wasser, Grünflächen und Bäume; `/bm stadt los` baut mit dem Baumeister und mehreren Helfern (gemessen rund 40 000–50 000 Blöcke/s). Kartendaten © OpenStreetMap-Mitwirkende, ODbL.
- Stadtbau im Lauf steuern: `/bm pause`, `weiter`, `tempo`, `helfer`, `fortschritt`, `komm` und Chat-Steuerwörter an den Baumeister („schneller“, „mehr helfer“, „stopp“, „komm her“ …) ohne Umweg über das LLM; „<Ort> nachbauen“ im Chat.
- Kartenantworten werden 30 Tage unter `plugins/Baumeister/karten/` zwischengespeichert.
- Eingebaute, auf dem Testserver geprüfte Maschinen (NICHT/ODER/UND/XOR-Gatter, Takt, Kolbentür) als Bauteile im Code; das LLM platziert sie mit `op: module`, Admins bauen sie direkt mit `/bm maschine`. Funktionsprobe `MachineProbe` per RCON.
- Bauplatz-Scan vor jedem Auftrag: bestehende Bauwerke (Box, Materialien, Türen, Grundriss, Anschlussstellen) gehen im Plan-Koordinatensystem an das LLM; Anbauten teilen eine Wand statt durchzubauen.
- Überbau-Schutz: Ein Plan, der mehr als `bau.max-überbauen` Blöcke eines Bauwerks verändert oder bei „an/anbauen/daneben“ nichts berührt, geht zur Nachbesserung zurück; sonst Absage. „umbauen/abreißen/ersetzen“ hebt den Schutz auf.
- Technik: `facing` up/down, Wandbefestigung, Redstone-Leitungen werden wie in Vanilla verbunden; Angehängtes (Fackeln, Hebel, Redstone, Schienen) entsteht erst nach seinem Halt.
- Bauteil-Bibliothek über WorldEdit: `/bm bauteil <name> <vorne> <beschreibung>` speichert die Auswahl, `/bm bauteile` listet, das LLM setzt Bauteile per `op: module` gedreht ein.
- Helfer: ab 300 Blöcken ein zweiter, ab 700 ein dritter NPC; Schichten werden nach Seiten geteilt, mit Sperre zwischen den Schichten.
- Konsole: je Bauschritt und alle 10 % eine Zeile, Dauer des Bauplatz-Scans.

### Behoben
- Vera kommt auch nach einem Serverneustart zurück (`begleiter-wiederkommen.json`). Vorher lebte die Liste nur im
  Speicher: Nach dem Update-Neustart um 22:37 fehlte Vera, und im Voice-Chat hörte dich niemand.
- „Ich höre zwei Stimmen“: Veras Sätze laufen im Voice-Chat nacheinander statt übereinander, in der Reihenfolge,
  in der sie fallen. Im Abenteuer verspricht sie nichts mehr, was danach abgelehnt wird – verbotene Aktionen der KI
  fallen vorher weg, und auf „wo finde ich Diamanten?“ nennt sie die Höhe statt einer Suche.
- Verhörtes „bau mir“ („bom mir“, „Bauch mir“), „Abendreuer“ und der Name am Satzende („Abenteuer starten, Vera.“)
  werden verstanden; „Kannst du mir helfen?“ gibt im Abenteuer den Tipp zur Etappe.
- Im Abenteuer baut der Baumeister auch auf direktem Weg nicht mehr („Baumeister, bau …“, `/bm bau`, Vorschau) –
  vorher sperrte nur Vera. Vera steht am Boden neben dir statt auf deiner Höhe zu schweben. „Wo bin ich gestorben?“
  und „wo liegen meine Sachen?“ beantwortet sie ohne KI. Schickst du sie weg, verschwindet die Abenteuer-Leiste, und
  das Abenteuer wartet, bis du sie wieder rufst. Fehlt eine Welt aus `begleiter.abenteuer.welten`, steht es im Log.
  `/bm` zeigt die Begleiter- und Abenteuerbefehle.
- Vera kommt nach einem Verbindungsabbruch von selbst zurück. Vorher war sie nach dem Wiederkommen weg, und mit
  Simple Voice Chat hörte dich dann niemand mehr: Das Plugin schneidet nur mit, wer eine Vera hat, und die
  Sprechtaste der App ruht im Voice-Chat. „Können wir ein Abenteuer machen?“ startet das Abenteuer, und „wo geht's
  lang?“ ohne Abenteuer teleportiert nicht mehr (die KI hatte `tp` erfunden).
- Der Installer duzt wie der Rest der Anwendung (64 Texte aus dem deutschen Sprachpaket von Inno Setup).
- Veras Befehle mit vertauschten Koordinaten laufen jetzt wie gemeint: „setblock ~ ~ 1 tnt“ setzt einen Block über
  dem Spieler statt auf Höhe 1, eine Zahl hinter dem Block („tnt 10“) fällt weg. Vera weiß, wie TNT gezündet wird.
- „bau mir fort, Max“ (verhört) ist wieder Fort Knox; „Elitren“ sind Elytren.
- Ist die App aus, schreibt das Plugin eine Zeile beim Ausfall, alle 15 Minuten eine Erinnerung und eine bei der
  Rückkehr – vorher zwei Zeilen je Minute. Die Minikarte scannt auch nach `/tick rate` nur alle 10 Minuten (vorher
  alle 6 s bei Tickrate 2000).
- Anbau an den letzten Bau („noch einen Pool zu dem Bunker“) räumt den alten Bau nicht mehr weg. Vorher lieferte
  das Modell bei "mode":"update" nur einen Teil des Plans, und der Baumeister riss 6 410 Bunkerblöcke ab. Jetzt bleibt
  der alte Bau stehen, solange der Auftrag nichts wegnehmen oder ersetzen will, und für reine Anbauten genügen dem
  Modell die neuen Schritte.
- Scheitert die Korrekturrunde (etwa „Prompt zu lang“ bei vollem Kontext), baut der Baumeister den letzten Plan,
  statt den Auftrag ganz zu verlieren.
- Frosteis wird als Packeis gebaut – es schmolz sonst nach Sekunden weg.
- Stadtansicht im Host: Startet die App mitten in einer Kachel neu, schickt das Plugin nach der ersten gelungenen
  Sendung den Auftrag samt bisheriger Etappen und die Kachelübersicht erneut; die Übersicht geht außerdem spätestens
  jede Minute noch einmal raus. Vorher blieb die Karte bis zur nächsten Kachel leer.
- Überbau-Schutz: Wörter wie „dreißig“, „Geländer“, „Länder“ oder „Rändern“ schalteten ihn ab (Teilwort-Treffer auf
  „reiß“/„änder“) – „bau ein Hochhaus mit dreißig Stockwerken“ durfte quer durchs Bestehende bauen. Als Umbauwunsch
  zählen jetzt nur Wörter, die mit umbau/abreiß/ersetz/überbau/renovier/(ver)änder/reiß/einreiß/niederreiß beginnen,
  oder „neu gestalten“.
- Plan-Prüfer meldet auch einen `fill` quer durch eine Logik-Schaltung und übersetzt jede Formel nur noch einmal je
  Schritt statt je Zelle.
- Stadtbau: Nach Stopp oder Neuplanung fragte eine laufende Kartenabfrage öffentliche Overpass-Dienste bis zu ~9-mal
  weiter ab; jetzt ist nach dem Schließen Schluss (auch das Rauschen „karte_vorab_fehlgeschlagen“ fällt weg).
- `stadt.overpass-url` (eigene Einzelinstanz) wirkt wieder – vorher gewann immer die mitgelieferte Liste.
- `/bm ort <Stadt> <Straße>` hält nur noch passende Straßen im Speicher statt aller Kacheln der Stadt.
- Host-App: Spielergebnisse zu Aufträgen über 160 Zeichen (oder mit vielen Umlauten) landeten als eigene Zeile; ältere
  Nachbesserungsrunden zeigen „nachgebessert“ statt dauerhaft „Noch keine Meldung“.
- Client-Mod: Bau und Rückgängig brechen beim Welt- oder Dimensionswechsel ab statt in der fremden Welt weiterzubauen;
  `/kbau stop` wirkt auch während der Planung; zurückgestellte Stellen zählen je Durchgang; Bau- und Restzeit ohne
  Pausen; Einstellungsdatei wird beim Laden geprüft (Tempo 0 hängte den Bau still).
- Redstone-Auffrischen nach dem Bau lief erst, nachdem die Baustelle ihre Chunk-Tickets freigegeben hatte – ohne
  Spieler in der Nähe las es dann in schon entlassenen Chunks. Jetzt hält die Baustelle die Tickets bis danach.
- Nach einer bestätigten Vorschau meldete die App „ohne Nachbesserung“, auch wenn der Plan nachgebessert war.
- `fill` mit `hollow:true` baut jetzt die Hülle wie `hollow` – vorher massiv, obwohl der Plan-Prüfer den Schritt als
  hohl durchließ (`fill air` räumt weiter ganz aus).
- Ein normaler Bauauftrag (auch `logik …`) startet nicht mehr, solange ein Stadt- oder Weltbau läuft – beide hielten
  Chunk-Tickets und gaben sie sich beim Stoppen gegenseitig frei.
- Kaputte `config.yml` beim Start: Das Plugin bleibt aus und fasst die Datei nicht an (Meldung `konfig | kaputt` mit
  Zeile und Spalte). Vorher lief es mit den JAR-Vorgaben weiter, und das nächste Speichern überschrieb die Datei.
- Minikarte gab es in der Erd- und Geländewelt nicht („In dieser Welt gibt es keine Minikarte“): Ohne `karte.welten`
  galt nur Environment NORMAL, die beiden Bauwelten sind aber eigene Dimensionen (CUSTOM). Jetzt jede Welt außer
  Nether und End.
- Weltbau blieb nach dem ersten Vorausladen stehen: Das Vorausladen der nächsten Kachel gab die Drossel des
  Kartendienstes nie frei – nach seiner ersten Abfrage wählte die Automatik nichts mehr („auto an“ in München tat
  nichts), und `/bm stadt` hätte bis zum Neustart „Der Weltbau lädt gerade Kartendaten“ gemeldet. Die Drossel gibt
  sich jetzt nach jeder Antwort selbst frei.
- Weltbau-Automatik baut, wo die Spieler sind: Eine selbst gewählte Kachel, an der noch nicht gearbeitet wird, fällt
  weg, wenn die Automatik ausgeschaltet wird oder kein Spieler mehr in ihrer Nähe ist – vorher stand z. B. die
  Grand-Canyon-Kachel noch an, als der Spieler längst in München war. Laufende Abrufe, Planungen und Bauten bleiben.
- Seelaternen und Kürbislaternen gelten nicht mehr als angehängte Blöcke: Die Planprüfung ließ frei stehende
  Seelaternen als „ohne Halt“ weg, und eine Fackel darauf galt als haltlos.
- „Bau mir eine Fabrik“ und „bau mir einen Computer“ zählen als Maschinenwunsch: Vorher entfernte die Planprüfung
  die Anlagen solcher Pläne als Verzierung.
- Unter Paper startete der Baumeister nicht: Die Log-Weiterleitung hing an sich selbst (Paper liefert für
  `getLogger()` denselben Logger), StackOverflowError beim Aktivieren. Jetzt nur unter Spigot.
- Unter Paper scheiterte jeder NPC-Spawn (NoSuchMethodError `Mannequin.setDescription(String)`). Gegen die Paper-API
  kompiliert waren es genau 5 Stellen (Beschriftung, Skin); `MannequinCompat` wählt jetzt zur Laufzeit den Spigot- oder
  Paper-Weg – ein JAR für beide Server.
- `/bm ort löschen <Ort>` räumt auch das Städte-Verzeichnis: Nach dem Zurücksetzen der Stadtwelt führte
  `/bm ort Eberdingen <Straße>` sonst weiter zum verschwundenen alten Bau statt zu „71735 Eberdingen“.
- Reisepunkt einer Stadt im Acker: `/bm ort <Stadt>` führte zur Mitte laut Nominatim. Für eine Gemeinde aus mehreren
  Dörfern ist das der Schwerpunkt der Gemeindefläche (Eberdingen auf dev01: am Reisepunkt nur Felder, die Dörfer
  1,4–1,8 km entfernt). Jetzt wandert der Reisepunkt beim Bau zur Etappe mit den meisten Gebäuden, in den Schwerpunkt
  ihrer Gebäude; der Bestwert übersteht Pause und Neustart (`reise_gebäude` in `stadt/fortsetzen.json`).
- Absturz auf dev01 beim Stadtbau (2026-10-30, Watchdog nach 60 s): Ein Rückgängig über 4,5 Mio. Blöcke lief neben
  einem neuen Stadtbau und lud jeden entladenen Chunk synchron. PlotSquared ruft in jedem ChunkLoadEvent – in jeder
  Welt – `getEntities()` auf, das auf Spigot einen noch nicht geladenen Chunk verschachtelt nachlädt; daraus wurde eine
  Rekursion bis zum StackOverflowError (895 MB Log). Jetzt:
  - der Baumeister hängt sich vor genau diesen PlotSquared-Handler und reicht das Ereignis erst weiter, wenn der Chunk
    als geladen gilt (sonst einen Tick später),
  - Rückgängig lädt Chunks wie der Stadtbau nur gedrosselt über Tickets (`stadt.neue-chunks-pro-tick`, `stadt.lag-ms`)
    und sieht alle 64 Blöcke auf die Uhr,
  - es läuft immer nur ein Rückgängig; weitere warten, und solange aufgeräumt wird, starten weder Stadtbau noch
    Weltbau noch Warteschlange (`/bm status` zeigt „räumt auf“). Weltbau-Rückgängig wartet, bis keine Kachel läuft.
- Stadtansicht großer Orte: Ab etwa Etappe 244 lehnte der Host jede Etappe mit 400 ab (Grenze 16 Mio. Zellen;
  Eberdingen, 2449 Etappen ≈ 160 Mio. Zellen bei 1 Block je Zelle), die Karte blieb ab dort leer. Die Zellgröße richtet
  sich jetzt nach der Ortsgröße (Eberdingen: 5 Blöcke je Zelle ≈ 6,4 Mio. Zellen).
- Weltbau und Städte auf Gelände: Seit der Stadtansicht (79be30b) warf die Draufsicht am Sockel unter Häusern am Hang
  (Materialnummer −1), jede Etappe blieb bei 0 Blöcken und wurde übersprungen. Das Raster kennt den Sockel jetzt, und
  ein Fehler in der Draufsicht hält den Bau nie mehr auf (Etappe ohne Karte).
- Bau ohne Spieler in der Nähe (`bauenbei` von der Konsole, Auftrag aus der Warteschlange, dessen Spieler weitergegangen
  ist) blieb still bei 0 stehen: Der NPC stand in einem entladenen Chunk. Jetzt hält der Bau Plugin-Chunk-Tickets über
  die Baustelle plus 1 Chunk Rand, vom Start bis zum Ende.
- Blöcke mehr als ~3 unter dem Boden (Brückenbogen, Fundament) waren nie in Reichweite – eine Brücke hing 15 min bei
  0/444. Jetzt setzt der NPC sie vom Standplatz aus, sobald er angekommen ist (live danach 444/444 in 58 s).
- Straßenschilder ohne Text, wenn eine Etappe im Hintergrund vorbereitet wurde; außerdem konnten die zuletzt gebauten
  Schilder leer bleiben, weil die Chunks beim Bauende sofort freigegeben wurden.
- `/bm neuladen` leerte bei jeder Ausführung Rückgängig-Stapel und Gedächtnis, meldete bei kaputter `config.yml`
  „Konfiguration neu geladen.“ und galt danach mit den Vorlagenwerten; es hielt den Server bis zu 15 s an, wenn im
  Hintergrund noch Rückgängig-Daten liefen (gemessen 15 028 ms).
- Rückgängig: Eine Windows-Junction unter `rückgängig/` hätte beim Start den Inhalt ihres Ziels gelöscht; eine
  präparierte Datei konnte den Speicher sprengen (Teile werden jetzt schon beim Entpacken begrenzt); ein unbekannter
  Blockzustand warf im Timer bei jedem Tick; ein kaputter Teil bricht mit Meldung ab statt mit einer Ausnahme im Tick;
  Einträge in Welten mit Umlaut oder Leerzeichen im Namen wurden beim nächsten Start still gelöscht (jetzt gar nicht
  erst geschrieben, mit Logzeile).
- Stadtbau mit Helfern: An Wänden, die sich zwei Gebäude teilen, hing das Material vom Takt ab (4 457 Blöcke
  Abweichung vom Bau nacheinander), Turmhelme konnten vom Kirchenschiff überschrieben werden. Jetzt gilt die
  Reihenfolge des Plans.
- Stadt: Waldbäume an Wegen hingen in der Luft; Wehre und Dämme wurden zu Wasserlinien quer über den Fluss,
  `waterway=riverbank` zum schmalen Rand; Innenstädte mit vielen Gebäudeteilen brauchten je Etappe Sekunden bis Minuten
  zum Planen; separat kartierte Gehwege verhinderten die Laternen ganzer Straßenzüge; `layer>0` ohne Querung wurde als
  Brücke gehoben; eine Fläche mit Zaun auf demselben Way verlor ihre Fläche.
- Erdwelt: Offenes Meer ohne Tiefendaten (Mittelmeer, Biskaya, Schwarzes Meer) war eine Sandebene auf Meereshöhe;
  Senken im Landesinneren liefen bis Meereshöhe voll (Badwater: 78 Blöcke Wasser); kaputte Pixelzeilen standen als
  Wasserwand über dem Kaspischen Meer; SRTM-Land am Kaspischen Meer war voller Pfützen; kaputte Höhenpixel rissen
  trockene Gruben in das IJsselmeer.
- Logik: Ausgangsnamen mit „ß“ („Größer = A & !B“) wurden abgelehnt; eine Formel ohne Namen mit Eingang Q („P und Q“)
  ebenso – der Vorgabename weicht jetzt auf Y aus. Funktionsproben `nachtlicht` (Regen) und `schmelzanlage` (zu
  knapper Puffer) scheiterten unabhängig von der Maschine.
- Anbau: „bau rechts eine Werkstatt an“ (ein „an“ am Satzende) galt nicht als Anbau; eine Tür in der gemeinsamen Wand
  galt dem Linter als „nicht in der Wand“.
- Bauformen: Ein `wall` mit verschiedenen y (Tippfehler für `walls`) wird abgelehnt, statt eine Wehrmauer durch das
  Haus zu bauen; „Kindergarten“, „Biergarten“, „Schlagbaum“ und „ein Tisch aus Birke“ gelten nicht als Bauform;
  „Holzbrücke 12 Blöcke lang“ baut 12 statt 14 Blöcke; „ein Baum aus Stein“ geht ans LLM statt still eine Eiche zu
  bauen; ein eigenes Bauteil „baum“ oder „mauer“ wird nicht mehr von der Bauform überdeckt.
- „ja“ zu einer Vorschau während eines Baus verlor die Vorschau, wenn die Warteschlange aus oder voll war.
- Höhenkacheln: höchstens 256 im Speicher (vorher unbegrenzt), verschiedene Kacheln laden parallel statt hinter
  einem Schloss, eine kaputte Antwort landet nie mehr im Zwischenspeicher, eine tote Kachel wird je Chunk einmal statt
  972-mal angefragt.
- Gelände: steile Säulen unter dem Meeresspiegel bekommen Wasser (vorher Luftschacht im Meer).
- Rechte: `baumeister.reisen` wirkt allein (Bukkit wies `/bm` vorher ohne `baumeister.bauen` ab).
- Redstone, das der Baumeister setzt, startet jetzt im richtigen Zustand: Verstärker werden nach dem Bau einmal
  angestoßen (vorher blieb z. B. im XOR mit 4 Eingängen ein Verstärker aus, die Lampe falsch).
- Stadtbau auf langsamen Servern: Die Lastregelung bremste schon ab 75 ms je Tick und halbierte jedes Mal; auf dev01 wuchs die Stadt nur noch im geladenen Bereich um den Spieler. Jetzt ab 150 ms (`stadt.lag-ms`), sanfter, mit Untergrenze. Fortschritt jede Minute statt nur alle 10 %, keine Unsinns-Schätzung mehr in den ersten Sekunden.
- Stadtbau: Ist ein Kartendienst überlastet (HTTP 429/502/503/504) oder nicht erreichbar, fragt der Baumeister sofort die nächste öffentliche Overpass-Instanz (`stadt.overpass-urls`); gespeicherte Karten aus der Zeit vor den Etappen werden wieder genutzt.

### Geändert
- Plan-Prüfer: Fackeln, Laternen und anderes Angehängte ohne Halt lässt der Baumeister selbst weg, statt dafür eine
  ganze Reparaturrunde des LLM abzuwarten (dev01: 61 s, danach trotzdem verworfen). Neue Regel „Modul überbaut“:
  Ein späterer Schritt, der durch eine Maschine füllt oder schneidet, geht zur Nachbesserung. Die Rückmeldung nennt
  zuerst jede Fehlerart einmal, statt dreimal dieselbe.
- System-Prompt: Eine allgemeine „Maschine“ heißt nützliche Anlagen statt Logikgatter; Hallenregeln (Boden eine
  Schicht unter den Modulen, Wände 2 Blöcke Abstand, nie durch ein Modul füllen).
- Stadt- und Weltbau schneller: Schon passende Blöcke zählen nur ein Viertel aufs Tempo (`/bm tempo` meint gesetzte
  Blöcke), jede Etappe wird im Hintergrund nach Chunks geordnet – auch die erste, die vorher beim Start den Server
  anhielt. 400 m Bad Kreuznach in 41 s statt 55 s (Testserver); die Zeitgrenze je Tick (`stadt.ms-pro-tick`) bleibt.
- Rechteprüfung vor dem ersten Block nach Zeit (10 ms je Tick) statt fest 300 Aktionen: Ein Hochhaus beginnt nach
  0,7 s statt 5,2 s. Ende-Log von Bau und Stadtbau mit Dauer, Blöcken/s, längstem Tick, Lücken und Prüfdauer.
- Rückgängig: Teile zu 50 000 Einträgen mit schnellerem Leser (je Teil 2–4 ms statt 21–43 ms im Tick). Der Ordner
  `rückgängig/` wird beim Start nicht mehr ganz gelöscht, nur verwaiste Einträge.
- `/bm neuladen` geht auch während eines Baus, Stadtbaus oder Weltbaus und sagt, was sofort, nach dem laufenden
  Auftrag oder erst nach einem Neustart gilt; der Baumeister wird nur neu angelegt, wenn sich seine Einstellungen
  ändern. Es läuft nur noch über die neue Prüfung, der alte Weg ist entfernt.
- Logik-Compiler: höchstens 16 Terme für die ganze Schaltung statt 5; Verstärker setzt er nur, wo die Signalstärke
  nicht reicht – Schaltungen bis 5 Terme bleiben Block für Block gleich. Funktionsproben richten Abstand, Räumfläche
  und Wartezeit nach der Maschinengröße.
- Zeichenansichten nur noch um die Bauwerke am Platz (Haus 9 × 11: 1 181 statt 2 695 Zeichen im Prompt); die drei
  Anschlussstellen je Bauwerk entfallen, beim Anbau steht genau eine festgelegte Wand im Prompt.
- Bauform-Maße außerhalb ihrer Grenzen (aber im Schema) werden mit Warnung gekappt statt eine Reparaturrunde
  auszulösen.
- Overpass-Abfrage holt zusätzlich Gleise, Begrenzungen und Parkplätze; der Name im Zwischenspeicher richtet sich nach
  dem Abfrageinhalt, jede Kachel wird einmal neu geholt. Wald steht locker statt in Schrägreihen; Kirchen am Hang
  stehen auf gemeinsamer Basis.
- Erdwelt-Chunks entstehen etwa doppelt so schnell (Testserver unter Last: 36–40 → 11–22 ms je Chunk), Logzeile
  `erde | chunks | ms_je_chunk` alle 1 024 Chunks.
- Bauplan: Feld `mode` (`new`/`update`, im Schema Pflicht) und neue op `logic` mit `expr`. Das Plugin liest Pläne
  ohne `mode` weiter als Neubau; Nachträge und `logic` über das LLM gibt es aber erst mit dem neuen Baumeister-Host,
  denn seine feste Grammatik lässt nur bekannte Felder zu.
- Grenzen für LLM-Bauten: 150 000 Blöcke und 192 je Richtung statt 6000 und 48; Koordinaten im Plan bis 200.
- `stadt.radius-max` 5000 m statt 800 m; `stadt.max-blöcke` und `stadt.rückgängig-max` entfallen (Etappen, Rückgängig auf der Platte).
- `/bm rückgängig` setzt große Bauten schneller zurück (bis 20 000 Blöcke je Tick statt fest 400) und stoppt vorher einen laufenden Stadtbau.
- Mit Nachbarbauten wird der Plan nicht mehr mittig vor den Spieler geschoben (Scan- und Plan-Koordinaten gleich).
- Zwei Dächer über demselben Grundriss lehnt der Compiler ab.
- LLM-Timeout 900 s statt 360 s (Anbau-Pläne auf der Laptop-CPU brauchten länger).

## [0.1.0] – 2026-10-28

### Neu
- Baumeister-NPC (Mannequin) nimmt Bauaufträge im Chat an („Baumeister, bau …“) und baut Block für Block: fliegt in Reichweite, schaut hin, schwingt den Arm, Platzier- und Abbaugeräusche.
- Bauplan vom lokalen LLM (llama-server, JSON-Schema als Grammatik) mit Grundformen inkl. Sattel-, Walm- und Flachdach, Zylinder, Kugel/Kuppel, Türen.
- Baureihenfolge wie von Hand: Schritt für Schritt, Schicht von unten, immer zum nächsten Block; Abriss von oben.
- Treppenecken und Zaun-/Scheiben-/Mauerverbindungen wie beim Setzen durch einen Spieler.
- Rechteprüfung im Namen des Spielers vor dem ersten Block, Sperrliste, Größenlimits.
- `/bm stop`, `/bm rückgängig`, `/bm status`, `/bm spawn`, `/bm bauenbei` (Konsole/RCON).
- `llm-host/start-llm.ps1`: llama-server plus SSH-Rückwärtstunnel zu dev01.
