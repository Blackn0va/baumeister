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

## Einrichten

Nach dem Dashboard (es legt das Zugangszeichen an):

```bash
mvn -f claude-anbindung/pom.xml package
# auf den Server: target/baumeister-claude.jar, target/lib/, einrichten.sh, deploy/ – dann als root:
bash einrichten.sh
```

Den API-Schlüssel hinterlegst du selbst: im Dashboard unter **KI → API-Schlüssel** (er geht über den root-Helfer nach
`/etc/baumeister-claude/api.key`, 0600, und kommt nie zurück). Ohne Schlüssel lehnt der Dienst jede Frage ab.

## Stand

- ✅ Budget, Ablehnung vor dem Aufruf, Monatswechsel, Zugangszeichen getestet (5 Tests)
- ✅ Auf dem Server eingerichtet, Stand über das Dashboard abgefragt
- ✅ Bauplan-Weg: Schema-Bereinigung, Plugin-Zeichen nur für Pläne, Streaming-Pfad (8 Tests, Gegenproben je Schutz)
- ⏳ Rückfall „Schema im Prompt“ bei einer echten 400 der API nicht ausgelöst (nur im Code)
