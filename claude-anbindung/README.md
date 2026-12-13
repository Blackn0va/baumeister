# Claude-Anbindung

**Die Claude API für das Server-Dashboard – mit festem Monatsbudget, nur auf localhost.**

Ein kleiner Java-Dienst (offizielles Anthropic-Java-SDK 3.8.0) auf dem Server. Er hält den API-Schlüssel und rechnet
jede Anfrage vorab gegen das Monatsbudget. Das Dashboard spricht ihn über `127.0.0.1:18090` mit einem eigenen
Zugangszeichen an und kennt den Schlüssel selbst nie. Seit 2026-12-08 rechnet er auch **Baupläne für das
Baumeister-Plugin** (`POST /v1/plan`, eigenes Zeichen `plugin.token`, nur Pläne – keine freien Fragen): Ersatz, wenn
kein lokales Modell läuft, oder für sehr große Bauten (`claude.*` in der config.yml des Plugins).

| | |
|---|---|
| Modelle | Claude Opus 5.5 (Vorgabe), Sonnet 5.5, Haiku 5.5 |
| Budget | `budget.monat.eur` (Vorgabe 90 € bei 100 € Guthaben), Monat in UTC |
| Vorab | geschätzte Eingabe (Zeichen ÷ 3) + volle `max_tokens` (16 000) als Ausgabe – passt das nicht, geht nichts raus |
| Danach | echte Kosten aus `usage`, nach dem Modell, das geantwortet hat |
| Kurs | `kurs.usd.eur` (Vorgabe 1,0 – rechnet eher zu viel) |
| Ablehnungen | serverseitige Ausweichmodelle an (`fallbacks: default`) |
| Baupläne | `/v1/plan`: gestreamt, bis 64 000 Token Ausgabe, Antwort als JSON nach dem Schema des Plugins (Structured Outputs; Zahlen- und Längengrenzen fallen aus dem Schema, das Plugin prüft sie selbst; lehnt die API das Schema ab, einmal mit dem Schema im System-Prompt) |
| Zeichen | Dashboard: alles · Plugin (`/etc/baumeister-claude/plugin.token`): nur `/v1/stand` und `/v1/plan` |
| Ausbau | `/v1/ausbau…` (nur Dashboard, seit 2026-12-13): Wunsch → Managed-Agents-Session in Anthropics Cloud (Repo von GitHub geklont, JDK 21 und Maven per apt, Netz nur Paketquellen, Maven Central und die Quellen von `lib/holen.sh`, ohne Websuche; Dashboard und seit 2026-12-13 auch das Plugin) → Zweig `ausbau/<id>` → Pull Request. Je Lauf harte Obergrenze 1–50 USD (`budget` der Session), vorher im Monatsbudget reserviert, danach durch `usage.list_cost` ersetzt. Ein Lauf zur Zeit. Wächter: Ändert sich `main` während des Laufs, steht eine Warnung im Lauf. Gemergt wird von Hand. `/v1/ausbau/fassung` und `/v1/ausbau/holen` liefern die neueste grüne Fassung von main aus dem Workflow „Prüfen“: Artefakt nur von Läufen auf main, Download über GitHubs Umleitung nur zu `*.blob.core.windows.net` und ohne Zeichen, ZIP gegen den `digest` von GitHub, JAR gegen die `.sha256` im Artefakt. `/v1/ausbau/plugin/fassung` und `/v1/ausbau/plugin/holen` tun dasselbe fürs Plugin (Workflow „Plugin“, Artefakt `baumeister-plugin-<sha>`, JAR-Name `Baumeister-<version>.jar`). `/v1/ausbau/mergen` mergt den PR eines fertigen Laufs – nur offen, eigener Zweig, mergebar, alle Prüfläufe grün, genau der geprüfte Kopf (Squash) |

## Einrichten

Nach dem Dashboard (es legt das Zugangszeichen an):

```bash
mvn -f claude-anbindung/pom.xml package
# auf den Server: target/baumeister-claude.jar, target/lib/, einrichten.sh, deploy/ – dann als root:
bash einrichten.sh
```

Den API-Schlüssel hinterlegst du selbst: im Dashboard unter **KI → API-Schlüssel** (er geht über den root-Helfer nach
`/etc/baumeister-claude/api.key`, 0600, und kommt nie zurück). Ohne Schlüssel lehnt der Dienst jede Frage ab.

Für den **Ausbau** braucht es zusätzlich ein GitHub-Zeichen: fein granuliert, nur für `Blackn0va/baumeister`, *Contents*
und *Pull requests* auf „Read and write“. Hinterlegen im Dashboard unter **MCP & KI → Ausbau** (Helfer →
`/etc/baumeister-claude/github.token`, 0600). Die Datei muss existieren (`LoadCredential`), leer heißt Ausbau aus –
`einrichten.sh` legt sie leer an. Agent und Umgebung legt die Anbindung beim ersten Lauf selbst an und merkt sich die
Kennungen in `/var/lib/baumeister-claude/ausbau-ids.properties`.

## Stand

- ✅ Budget, Ablehnung vor dem Aufruf, Monatswechsel, Zugangszeichen getestet (5 Tests)
- ✅ Auf dem Server eingerichtet, Stand über das Dashboard abgefragt
- ✅ Bauplan-Weg: Schema-Bereinigung, Plugin-Zeichen nur für Pläne, Streaming-Pfad (8 Tests, Gegenproben je Schutz)
- ⏳ Rückfall „Schema im Prompt“ bei einer echten 400 der API nicht ausgelöst (nur im Code)
- ✅ Ausbau: Budget-Reservierung und Abrechnung, ein Lauf zur Zeit, PR nach dem Ende, main-Wächter, GitHub-REST ohne
  Weiterleitungen (7 Tests, Gegenproben je Schutz); live: Endpunkt meldet ohne GitHub-Zeichen „aus“, Plugin-Zeichen 404
- ⏳ Ausbau mit echter Cloud-Session noch nicht gelaufen (GitHub-Zeichen fehlt; ob das Konto Managed Agents (Beta)
  nutzen darf, zeigt erst der erste Lauf). Einspielen nach dem Merge noch von Hand
