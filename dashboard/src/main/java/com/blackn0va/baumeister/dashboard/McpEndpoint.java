package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Logger;

/**
 * MCP-Server des Dashboards (Model Context Protocol, „Streamable HTTP“ ohne Ereignisstrom): dev01 als Werkzeugkasten
 * für Claude – Server, Minecraft, Plugin, Werkstatt, Netz und KI.
 *
 * Zugang nur mit einem Zeichen aus „MCP &amp; KI → MCP-Zugänge“ (Authorization: Bearer). Drei Stufen, jede schließt die
 * vorige ein:
 * - lesen: alles ansehen, Netzprüfungen, lokale KI
 * - verwalten: Konsole, Spieler, Nachricht, Notizen/Aufgaben/Ablage schreiben, Sicherung, Knoten, Claude API
 * - voll: Neustart/Stopp von Minecraft (mit Ansage), Relay neu starten, Plugin-Einstellungen, Pakete, Rechner-Neustart
 * Vorher (bis 2026-12-06) gab es nur lesen/verwalten und keine Neustarts über MCP; der Nutzer will den Server
 * vollständig aus Claude bedienen. Deshalb die eigene Stufe „voll“ – ein Zeichen nur zum Lesen bleibt harmlos.
 *
 * Jedes Werkzeug trägt MCP-Hinweise (readOnlyHint, destructiveHint, idempotentHint, openWorldHint), damit der Client
 * vor zerstörerischen Aufrufen nachfragt. Namen nur [a-z_] – so verlangt es MCP für Werkzeugnamen (umlaut-ok).
 *
 * JSON-RPC 2.0: initialize, notifications/initialized, ping, tools/list, tools/call, resources/list,
 * resources/templates/list, resources/read, prompts/list, prompts/get, completion/complete. Antwort immer
 * application/json; Werkzeugergebnisse als Text und – bei Objekten und Listen – als structuredContent.
 * Schreibende Werkzeuge gebremst und jeder Aufruf protokolliert (McpProtokoll).
 * Threads: zustandslos bis auf die Netzbremse (Netzwerk). Fehler: JSON-RPC-Fehler (Protokoll, Umfang) oder
 * Werkzeugfehler mit isError=true (fachlich).
 */
final class McpEndpoint {

    static final String PROTOCOL = "2025-06-18";
    static final List<String> SCOPES = List.of("lesen", "verwalten", "voll");
    private static final Logger LOG = Logger.getLogger("dashboard");

    private final Dashboard dash;
    private final Workshop shop;
    private final Clock clock;
    private final Netzwerk netz;
    private final McpProtokoll protokoll;
    private volatile Leitstand leitstand;
    private volatile TestCenter tests;
    private volatile Automatik automatik;
    /** Logbuch der Eingriffe (2026-12-16); null in Tests und altem Aufbau. */
    private volatile Logbuch logbuch;

    McpEndpoint(Dashboard dash) {
        this(dash, null);
    }

    McpEndpoint(Dashboard dash, Workshop shop) {
        this(dash, shop, Clock.systemUTC());
    }

    /** Mit eigener Uhr für Tests (Schreibbremse, Protokoll, Zeiträume). */
    McpEndpoint(Dashboard dash, Workshop shop, Clock clock) {
        this.dash = dash;
        this.shop = shop;
        this.clock = clock;
        this.netz = new Netzwerk(clock);
        this.protokoll = new McpProtokoll(clock);
    }

    McpProtokoll protokoll() {
        return protokoll;
    }

    void leitstand(Leitstand l) {
        this.leitstand = l;
    }

    void automatik(Automatik a) {
        this.automatik = a;
    }

    void tests(TestCenter t) {
        this.tests = t;
    }

    void logbuch(Logbuch l) {
        this.logbuch = l;
    }

    // ---------------------------------------------------------------- Register

    /** Aufrufkontext: wer, eigene Adresse (für Links), Stufe des Zugangs (für werkzeuge_suchen). */
    record Ctx(String who, String origin, int level) {
        String by() {
            return "mcp:" + who;
        }
    }

    /** Argumente eines Aufrufs. */
    record Args(Json.Obj o) {
        String s(String k) {
            return o.get(k) instanceof Json.Str v ? v.value() : null;
        }

        long n(String k, long def) {
            return o.get(k) instanceof Json.Num v ? v.exactLong().orElse(def) : def;
        }

        boolean b(String k) {
            return o.get(k) instanceof Json.Bool v && v.value();
        }
    }

    interface Handler {
        Object call(Args a, Ctx c) throws Dashboard.UserError, IOException;
    }

    /** level: 0 lesen, 1 verwalten, 2 voll. Art: L lesen, S schreiben, D zerstörerisch, N Netz (offene Welt). */
    record Tool(String name, String title, String description, Map<String, Object> schema, int level, char kind,
            Handler handler) {
        Map<String, Object> describe() {
            Map<String, Object> ann = new LinkedHashMap<>();
            ann.put("title", title);
            ann.put("readOnlyHint", kind == 'L' || kind == 'N');
            ann.put("destructiveHint", kind == 'D');
            ann.put("idempotentHint", kind == 'L' || kind == 'N');
            ann.put("openWorldHint", kind == 'N');
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", name);
            m.put("title", title);
            m.put("description", description + " [Stufe: " + SCOPES.get(level) + "]");
            m.put("inputSchema", schema);
            m.put("annotations", ann);
            return m;
        }
    }

    /** Schema aus Tripeln (name, typ, beschreibung); Name mit „?“ am Ende = optional. */
    static Map<String, Object> schema(Object... props) {
        Map<String, Object> p = new LinkedHashMap<>();
        List<Object> required = new ArrayList<>();
        for (int i = 0; i < props.length; i += 3) {
            String name = (String) props[i];
            boolean optional = name.endsWith("?");
            String key = optional ? name.substring(0, name.length() - 1) : name;
            p.put(key, Map.of("type", props[i + 1], "description", props[i + 2]));
            if (!optional) {
                required.add(key);
            }
        }
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("type", "object");
        s.put("properties", p);
        s.put("required", required);
        s.put("additionalProperties", false);
        return s;
    }

    private Workshop shop() throws Dashboard.UserError {
        if (shop == null) {
            throw new Dashboard.UserError(503, "Werkstatt nicht geladen.");
        }
        return shop;
    }

    private Automatik auto() throws Dashboard.UserError {
        Automatik a = automatik;
        if (a == null) {
            throw new Dashboard.UserError(503, "Automatik nicht geladen.");
        }
        return a;
    }

    private Leitstand ls() throws Dashboard.UserError {
        Leitstand l = leitstand;
        if (l == null) {
            throw new Dashboard.UserError(503, "Leitstand nicht geladen.");
        }
        return l;
    }

    private Logbuch lb() throws Dashboard.UserError {
        Logbuch l = logbuch;
        if (l == null) {
            throw new Dashboard.UserError(503, "Logbuch nicht geladen.");
        }
        return l;
    }

    private TestCenter tc() throws Dashboard.UserError {
        TestCenter t = tests;
        if (t == null) {
            throw new Dashboard.UserError(503, "Test-Center nicht geladen.");
        }
        return t;
    }

    private final List<Tool> tools = build();

    private List<Tool> build() {
        List<Tool> t = new ArrayList<>();
        // ------------------------------------------------ System (lesen)
        t.add(new Tool("server_status", "Serverzustand", "CPU, RAM, Platten, Temperatur, Dienste, Minecraft (Spieler, TPS),"
                + " Relay und geplante Neustarts auf einen Blick.", schema(), 0, 'L', (a, c) -> dash.overview()));
        t.add(new Tool("dienste", "Dienste", "systemd-Dienste mit Zustand, Laufzeit, Speicher und Neustarts.", schema(), 0,
                'L', (a, c) -> dash.overview().get("dienste")));
        t.add(new Tool("journal", "Protokoll eines Dienstes", "Letzte Zeilen aus journalctl für einen der angezeigten "
                + "Dienste.", schema("dienst", "string", "z. B. minecraft.service, baumeister-relay.service", "zeilen?",
                "integer", "10–1000, Vorgabe 200"), 0, 'L',
                (a, c) -> dash.journal(a.s("dienst"), (int) a.n("zeilen", 200))));
        t.add(new Tool("verlauf", "Verlauf", "CPU %, RAM %, Spieler, TPS je Minute bis 7 Tage zurück (verdichtet).",
                schema("minuten?", "integer", "Zeitraum in Minuten, Vorgabe 1440"), 0, 'L',
                (a, c) -> ls().metriken.query(System.currentTimeMillis(), (int) Math.max(10, Math.min(Metriken.KEEP,
                        a.n("minuten", 1440))))));
        t.add(new Tool("pakete_liste", "Updates", "Pakete, für die es Updates gibt (apt).", schema(), 0, 'L',
                (a, c) -> dash.packages(false)));
        t.add(new Tool("sicherungen_liste", "Sicherungen", "Nächtliche Sicherungen der Welt mit Größe und Zeit.", schema(),
                0, 'L', (a, c) -> dash.backups()));
        t.add(new Tool("firewall_regeln", "Firewall", "Geladene Eingangsregeln der Firewall (nur lesen).", schema(), 0,
                'L', (a, c) -> dash.helper().call("firewall zeigen").output()));
        t.add(new Tool("sicherheit_pruefen", "Sicherheitsprüfung", "Selbstprüfung: TLS, Rechte, Helfer, Firewall, RCON, "
                + "Sitzungen.", schema(), 0, 'L', (a, c) -> tc().security()));
        t.add(new Tool("bericht_heute", "Tagesbericht", "Tagesbericht von heute (oder einem Datum) als Markdown: "
                + "Spieler, Leistung, Ereignisse, Zustand.", schema("datum?", "string", "JJJJ-MM-TT, Vorgabe heute"), 0,
                'L', (a, c) -> ls().bericht(datum(a.s("datum")))));
        t.add(new Tool("automatik", "Automatik", "Einstellungen und aktive Alarme der Automatik.", schema(), 0, 'L',
                (a, c) -> {
                    Automatik au = automatik;
                    if (au == null) {
                        throw new Dashboard.UserError(503, "Automatik nicht geladen.");
                    }
                    Map<String, Object> m = new LinkedHashMap<>(au.settings());
                    m.remove("webhook_url"); // Webhook-Adressen enthalten oft ein Geheimnis (Discord-Token)
                    return m;
                }));
        t.add(new Tool("datenbanken_pruefen", "Datenbanken", "Plugin-Datenbanken (SQLite, H2): Kopf, Größe, Alter.",
                schema(), 0, 'L', (a, c) -> tc().databases()));
        // ------------------------------------------------ Minecraft (lesen)
        t.add(new Tool("minecraft_status", "Minecraft", "Erreichbar, Fassung, Spieler online, TPS, RCON.", schema(), 0,
                'L', (a, c) -> dash.minecraftNow()));
        t.add(new Tool("server_log", "Server-Log", "Die letzten Zeilen aus logs/latest.log.", schema("zeilen?", "integer",
                "10–400, Vorgabe 100"), 0, 'L', (a, c) -> {
                    @SuppressWarnings("unchecked")
                    List<String> all = (List<String>) dash.log(-1).get("zeilen");
                    int n = (int) Math.max(10, Math.min(400, a.n("zeilen", 100)));
                    return String.join("\n", all.subList(Math.max(0, all.size() - n), all.size()));
                }));
        t.add(new Tool("log_suchen", "Logs durchsuchen", "Text in latest.log und den gepackten Logs der letzten Tage "
                + "suchen (ohne Groß/Klein, kein Regex).", schema("text", "string", "Suchtext, 3–200 Zeichen", "tage?",
                "integer", "wie viele Tage zurück (0–90, Vorgabe 7)"), 0, 'L',
                (a, c) -> LogSuche.search(dash.minecraftDir().resolve("logs"), a.s("text"), (int) a.n("tage", 7))));
        t.add(new Tool("ereignisse", "Ereignisse", "Letzte Ereignisse: Betreten, Verlassen, Chat, Start/Stopp, Lags, "
                + "Fehler, Aktionen im Dashboard. Mit ab nur Neueres (id aus dem letzten Aufruf), mit art gefiltert.",
                schema("anzahl?", "integer", "1–200, Vorgabe 50", "ab?", "integer", "nur Ereignisse mit größerer id",
                        "art?", "string", "z. B. betreten, verlassen, chat, lag, fehler, alarm, aktion"), 0, 'L',
                (a, c) -> {
                    // Gefiltert wird über den ganzen Ring, gekappt erst danach – sonst fände „art=fehler“ nur Fehler
                    // unter den letzten 50 Ereignissen, nicht die letzten 50 Fehler.
                    String art = a.s("art");
                    int max = (int) Math.max(1, Math.min(200, a.n("anzahl", 50)));
                    List<Map<String, Object>> all = ls().ereignisse.since(Math.max(0, a.n("ab", 0)), Ereignisse.KEEP);
                    List<Map<String, Object>> out = art == null || art.isBlank() ? all
                            : all.stream().filter(e -> art.strip().equals(e.get("art"))).toList();
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("ereignisse", out.size() > max ? out.subList(out.size() - max, out.size()) : out);
                    m.put("letzte_id", ls().ereignisse.lastId());
                    return m;
                }));
        t.add(new Tool("spieler_positionen", "Spieler auf der Karte", "Wer ist online und wo (Welt, x, y, z).", schema(),
                0, 'L', (a, c) -> ls().positions()));
        t.add(new Tool("spieler_spur", "Bewegungsspur", "Wo war ein Spieler in den letzten Stunden: Punkte [zeit, welt, "
                + "x, y, z] (alle 15 s, nur bei Bewegung) und Strecke in Blöcken.", schema("name", "string",
                "Spielername", "stunden?", "integer", "1–24, Vorgabe 2"), 0, 'L',
                (a, c) -> ls().spuren.query(a.s("name"), System.currentTimeMillis(),
                        Math.max(1, Math.min(24, a.n("stunden", 2))) * 3_600_000L)));
        t.add(new Tool("spielerbuch", "Spielerbuch", "Alle Spieler, die je da waren: Spielzeit, zuletzt online, Tode, "
                + "Kills, Strecke, Abbau, Fortschritte, Geld, letzter Ort.", schema(), 0, 'L', (a, c) -> ls().buch.all()));
        t.add(new Tool("spieler_profil", "Spielerprofil", "Profil eines Spielers mit meistabgebauten Blöcken, Gegnern, "
                + "Todesursachen.", schema("name", "string", "Spielername"), 0, 'L',
                (a, c) -> ls().buch.detail(uuidVon(a.s("name")))));
        t.add(new Tool("welten", "Welten", "Welten mit Kartendaten.", schema(), 0, 'L', (a, c) -> ls().karte.worlds()));
        // ------------------------------------------------ Plugin (lesen)
        t.add(new Tool("plugin_einstellungen", "Plugin-Einstellungen", "Einfache Werte aus config.yml des Baumeister-"
                + "Plugins mit Erklärung, optional gefiltert.", schema("filter?", "string",
                "Teil von Pfad oder Erklärung, z. B. stadtleben"), 0, 'L', (a, c) -> {
                    String f = a.s("filter") == null ? "" : a.s("filter").toLowerCase(java.util.Locale.ROOT);
                    List<Object> out = new ArrayList<>();
                    for (Object o : (List<?>) dash.plugin().settings().get("einträge")) {
                        Map<?, ?> e = (Map<?, ?>) o;
                        if (f.isEmpty() || String.valueOf(e.get("pfad")).toLowerCase(java.util.Locale.ROOT).contains(f)
                                || String.valueOf(e.get("hilfe")).toLowerCase(java.util.Locale.ROOT).contains(f)) {
                            out.add(e);
                        }
                    }
                    return out.size() > 150 ? out.subList(0, 150) : out;
                }));
        t.add(new Tool("plugins_liste", "Plugins", "Alle Plugins des Minecraft-Servers: Name, Version, Datei, Größe, "
                + "SHA-256, geladen ja/nein.", schema(), 0, 'L', (a, c) -> dash.plugins().list()));
        t.add(new Tool("knoten", "Rechenknoten", "Eigene Rechner und Mitspieler-Knoten am Relay, Freigaben, Anmeldungen,"
                + " Statistik, Summe der Leistung.", schema(), 0, 'L', (a, c) -> dash.plugin().nodes()));
        t.add(new Tool("mods", "Modpaket", "Mods im Modpaket, Dateien, Download-Einstellung.", schema(), 0, 'L',
                (a, c) -> dash.plugin().mods()));
        // ------------------------------------------------ Werkstatt (lesen)
        t.add(new Tool("notizen_liste", "Notizen", "Alle Notizen im Projektgedächtnis (Projekt, Name, Größe, Stand).",
                schema(), 0, 'L', (a, c) -> shop().werkstatt().noteList()));
        t.add(new Tool("notiz_lesen", "Notiz lesen", "Eine Notiz lesen (Markdown).", schema("projekt", "string",
                "z. B. streamwizard", "name", "string", "Name der Notiz"), 0, 'L',
                (a, c) -> shop().werkstatt().readNote(a.s("projekt"), a.s("name"))));
        t.add(new Tool("notizen_suchen", "Notizen durchsuchen", "Volltextsuche über alle Notizen, mehrere Wörter = alle "
                + "müssen vorkommen.", schema("suche", "string", "mindestens 2 Zeichen", "projekt?", "string",
                "nur in diesem Projekt"), 0, 'L', (a, c) -> shop().werkstatt().search(a.s("suche"), a.s("projekt"))));
        t.add(new Tool("aufgaben_liste", "Aufgaben", "Aufgaben (offen, läuft, erledigt), optional eines Projekts.",
                schema("projekt?", "string", "Projekt"), 0, 'L', (a, c) -> shop().werkstatt().tasks(a.s("projekt"))));
        t.add(new Tool("ablage_liste", "Ablage", "Dateien in der Ablage (Builds, Releases) mit Version und SHA-256.",
                schema(), 0, 'L', (a, c) -> shop().ablage().list()));
        t.add(new Tool("ablage_link", "Download-Link", "Link für eine Datei der Ablage (1 h gültig, nur im Heimnetz).",
                schema("id", "string", "Kennung aus ablage_liste"), 0, 'L',
                (a, c) -> c.origin() + "/ablage/datei/" + shop().ablage().downloadToken(a.s("id"))));
        t.add(new Tool("erreichbarkeit", "Erreichbarkeit", "Eingetragene Dienste: Status, ms, TLS-Resttage, Verlauf.",
                schema(), 0, 'L', (a, c) -> shop().erreichbarkeit().status()));
        // ------------------------------------------------ Netz (lesen, offene Welt)
        t.add(new Tool("dns_aufloesen", "DNS", "Rechnernamen von dev01 aus auflösen (A, AAAA).", schema("name", "string",
                "z. B. streamwizard.de"), 0, 'N', (a, c) -> netz.dns(a.s("name"))));
        t.add(new Tool("tls_pruefen", "TLS-Zertifikat", "Zertifikat eines Dienstes: gültig?, Kette, Namen, Resttage, "
                + "Protokoll. Höchstens alle 5 s je Ziel.", schema("host", "string", "Rechnername", "port?", "integer",
                "Vorgabe 443"), 0, 'N', (a, c) -> netz.tls(a.s("host"), (int) a.n("port", 443))));
        t.add(new Tool("http_pruefen", "HTTP-Prüfung", "Eine Adresse abrufen (ohne Weiterleitung): Status, ms, Größe, "
                + "Sicherheitsköpfe vorhanden/fehlend. Einzelabruf, gebremst (fail2ban).", schema("url", "string",
                "http(s)://…"), 0, 'N', (a, c) -> netz.http(a.s("url"))));
        t.add(new Tool("port_pruefen", "Port-Prüfung", "TCP-Verbindung zu host:port von dev01 aus (offen/zu, ms).",
                schema("host", "string", "Rechnername oder IP", "port", "integer", "1–65535"), 0, 'N',
                (a, c) -> netz.port(a.s("host"), (int) a.n("port", 0))));
        // ------------------------------------------------ KI
        t.add(new Tool("ki_lokal", "Eigene KI", "Frage an die eigenen Rechner (lokales Modell über das Relay), kostet "
                + "nichts.", schema("frage", "string", "Frage"), 0, 'L', (a, c) -> String.valueOf(dash.ki().askNodes(
                List.of(new KiLink.Turn("user", nz(a.s("frage")))), c.by()).get("text"))));
        t.add(new Tool("ki_claude", "Claude API", "Frage an die Claude API über die Anbindung (Monatsbudget).",
                schema("frage", "string", "Frage", "modell?", "string",
                        "claude-opus-5-5, claude-sonnet-5-5 oder claude-haiku-5-5"), 1, 'S',
                (a, c) -> String.valueOf(dash.ki().askClaude(a.s("modell"), "medium", List.of(new KiLink.Turn("user",
                        nz(a.s("frage")))), c.by()).get("text"))));
        // ------------------------------------------------ Pflege (lesen, 2026-12-08)
        t.add(new Tool("speicher", "Speicherbelegung", "Minecraft-Ordner: Bereiche (Welt, Logs, Plugins, "
                + "Plugin-Sicherungen …), Dimensionen der Welt, die 15 größten Dateien, freier Platz und was das "
                + "Aufräumen freigäbe.", schema("neu?", "boolean", "true = neu messen statt Zwischenspeicher (10 min)"),
                0, 'L', (a, c) -> dash.speicher().scan(a.b("neu"))));
        t.add(new Tool("absturzberichte", "Absturzberichte", "Absturzberichte des Minecraft-Servers (crash-reports) mit "
                + "Zeit, Beschreibung und Ausnahme, neueste zuerst.", schema(), 0, 'L',
                (a, c) -> dash.fehlerbild().reports()));
        t.add(new Tool("absturzbericht_lesen", "Absturzbericht lesen", "Einen Absturzbericht lesen (höchstens 256 KiB).",
                schema("name", "string", "Dateiname aus absturzberichte"), 0, 'L',
                (a, c) -> dash.fehlerbild().report(a.s("name"))));
        t.add(new Tool("log_fehlerbild", "Fehlerbild", "Warnungen und Fehler aus dem Server-Log zu Mustern gebündelt "
                + "(Zahlen, UUIDs, Namen als Platzhalter) mit Anzahl, erstem und letztem Auftreten.", schema("tage?",
                "integer", "gepackte Logs so viele Tage zurück (0–7, Vorgabe 1)"), 0, 'L',
                (a, c) -> dash.fehlerbild().patterns((int) a.n("tage", 1), java.time.LocalDate.now())));
        t.add(new Tool("aktivitaet", "Aktivität", "Spieler je Wochentag und Stunde der letzten 7 Tage: [wochentag "  // umlaut-ok: MCP-Namen nur [a-z_]
                + "1=Mo, stunde, minuten, minuten_mit_spielern, spieler_mittel, spitze, tps_mittel] – z. B. für die "
                + "ruhigste Zeit für einen Neustart.", schema(), 0, 'L',
                (a, c) -> ls().metriken.heatmap(java.time.ZoneId.systemDefault())));
        t.add(new Tool("wochenbilanz", "Wochenbilanz", "Die letzten 7 Tage als Markdown: Spielerstunden, Spitze, aktive "
                + "und neue Spieler, Antwortquote und TPS, schlechteste Stunde, ruhigste Stunde für Neustarts, Bauten, "
                + "Auszeichnungen.", schema(), 0, 'L',
                (a, c) -> Wochenbilanz.markdown(ls().wochenbilanz(), java.time.ZoneId.systemDefault())));
        t.add(new Tool("server_eigenschaften", "server.properties", "Einträge aus server.properties; Geheimnisse ohne "
                + "Wert, änderbare mit Typ, Grenzen und Erklärung.", schema(), 0, 'L',
                (a, c) -> dash.eigenschaften().read()));
        t.add(new Tool("server_heute", "Heute auf dev01", "Spieler heute, Bauten (davon mit Claude), Claude-Kosten "
                + "im Monat, aktive Alarme, Erreichbarkeit von außen (Portfreigabe, DDNS), Vergleich mit gestern und "
                + "der Vorwoche bis zur selben Uhrzeit.", schema(), 0, 'L',
                (a, c) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("aussen", dash.aussen().status(false));
                    m.put("verlauf", ls().metriken.today(System.currentTimeMillis(), java.time.ZoneId.systemDefault()));
                    m.put("vergleich", ls().metriken.vergleich(System.currentTimeMillis(),
                            java.time.ZoneId.systemDefault()));
                    m.put("baumeister", dash.baumeister().status());
                    return m;
                }));
        t.add(new Tool("welt_regeln", "Spielregeln", "Spielregeln (gamerule) mit aktuellem Wert – nur die, die der "
                + "Server kennt.", schema(), 0, 'L', (a, c) -> dash.welt().rules()));
        t.add(new Tool("baumeister_status", "Baumeister und Vera", "Aus Sicht des Plugins: wo Vera steht (je Spieler, "
                + "Welt und Koordinaten, was sie tut), laufender Bau mit Fortschritt, ob der Baumeister nachdenkt, "
                + "Claude-Stand (Modus, Aufträge, letzter Fehler).", schema(), 0, 'L',
                (a, c) -> dash.baumeister().status()));
        t.add(new Tool("server_leistung", "Leistung", "Aus Sicht des Plugins: TPS, Rechenzeit je Tick (MSPT, Mittel/95 %/"
                + "max), Lücken, Heap, GC, je Welt Chunks/Objekte/Spieler, die Chunks mit den meisten Objekten und die "
                + "häufigsten Objektarten; dazu der Verlauf der letzten Stunde.", schema(), 0, 'L',
                (a, c) -> dash.leistung().status()));
        t.add(new Tool("schutz_protokoll", "Grief-Wache", "Letzte Auswertung von CoreProtect: je Spieler abgebaut, "
                + "gesetzt, benutzt, aus Kisten genommen/hineingelegt, zuletzt aktiv und die Orte mit den meisten "
                + "Änderungen. Neu auswerten mit schutz_auswerten.", schema(), 0, 'L', (a, c) -> dash.schutz().status()));
        // ------------------------------------------------ verwalten
        t.add(new Tool("schutz_auswerten", "Grief-Wache auswerten", "CoreProtect für die letzten N Stunden auswerten "
                + "(1–720); das Ergebnis steht nach etwa einer Sekunde in schutz_protokoll.", schema("stunden",
                "integer", "Zeitraum in Stunden"), 1, 'S', (a, c) -> dash.schutz().evaluate(num(a, "stunden"),
                c.by())));
        t.add(new Tool("vera_steuern", "Vera steuern", "Vera eines Spielers: komm (zum Spieler), warte, folge, sag "
                + "(Text im Chat), geh (an einen Ort und dort warten). Der Spieler muss online sein.",
                schema("spieler", "string", "Spielername (Besitzer)", "aktion", "string", "komm, warte, folge, sag, geh",
                        "text?", "string", "bei sag", "welt?", "string", "bei geh", "x?", "integer", "bei geh",
                        "y?", "string", "bei geh: Zahl oder boden", "z?", "integer", "bei geh"), 1, 'S',
                (a, c) -> dash.baumeister().vera(a.s("spieler"), a.s("aktion"), a.s("text"), a.s("welt"),
                        num(a, "x"), a.s("y"), num(a, "z"), c.by())));
        t.add(new Tool("baumeister_bauen", "Bauauftrag an einem Ort", "Bauauftrag an Koordinaten – mit Vera eines "
                + "Spielers (läuft in seinem Namen) oder ohne Spieler über den Baumeister. Mit Claude (claude.modus) "
                + "gehen auch sehr große Bauten.", schema("welt", "string", "Weltname wie auf der Karte", "x", "integer",
                "x", "y?", "string", "Zahl oder boden (Vorgabe)", "z", "integer", "z", "richtung", "string",
                "Blickrichtung der Vorderseite: n, o, s, w", "auftrag", "string", "was gebaut werden soll",
                "spieler?", "string", "Vera dieses Spielers baut (sonst der Baumeister)"), 1, 'S',
                (a, c) -> dash.baumeister().build(a.s("spieler"), a.s("welt"), num(a, "x"), a.s("y"), num(a, "z"),
                        a.s("richtung"), a.s("auftrag"), c.by())));
        t.add(new Tool("schutz_zuruecksetzen", "Änderungen eines Spielers zurücksetzen", "CoreProtect: alle Block- "
                + "und Kistenänderungen eines Spielers der letzten N Stunden weltweit zurücksetzen (rollback) oder "
                + "ein Zurücksetzen rückgängig machen (restore).", schema("aktion", "string", "rollback oder restore",
                "spieler", "string", "Spielername", "stunden", "integer", "Zeitraum 1–720"), 2, 'D',
                (a, c) -> dash.schutz().revert(a.s("aktion"), a.s("spieler"), num(a, "stunden"), c.by())));
        t.add(new Tool("welt_vorgenerieren", "Welt vorab erzeugen", "Chunks einer Welt im Hintergrund erzeugen, damit "
                + "Spieler später ohne Nachlader laufen (Spirale um die Mitte, nur ohne Spieler online, außer "
                + "mitspielern). aktion start (welt, radius in Blöcken 16–10000, x/z optional = Weltspawn), stopp, "
                + "weiter. Fortschritt in server_leistung unter vorgenerierung.", schema("aktion", "string",
                "start, stopp oder weiter", "welt?", "string", "bei start", "radius?", "integer", "bei start: Blöcke",
                "x?", "integer", "Mitte x", "z?", "integer", "Mitte z", "mitspielern?", "boolean",
                "auch laufen, wenn jemand online ist"), 1, 'S',
                (a, c) -> dash.leistung().pregen(a.s("aktion"), a.s("welt"), num(a, "radius"), num(a, "x"),
                        num(a, "z"), a.b("mitspielern"), c.by())));
        t.add(new Tool("welt_steuern", "Welt steuern", "Tageszeit (morgen, mittag, abend, mitternacht), Wetter "
                + "(klar, regen, gewitter) oder eine freigegebene Spielregel setzen.", schema("art", "string",
                "zeit, wetter oder regel", "wert", "string", "z. B. mittag, klar, true, 50", "regel?", "string",
                "bei art=regel: Name wie keep_inventory"), 1, 'S', (a, c) -> switch (nz(a.s("art"))) {
                    case "zeit" -> dash.welt().time(a.s("wert"), c.by());
                    case "wetter" -> dash.welt().weather(a.s("wert"), c.by());
                    case "regel" -> dash.welt().setRule(a.s("regel"), a.s("wert"), c.by());
                    default -> throw new Dashboard.UserError(400, "art: zeit, wetter oder regel.");
                }));
        t.add(new Tool("zeitplan_setzen", "Zeitplan-Eintrag", "Ansage oder Konsolenbefehl täglich zu einer Uhrzeit oder "
                + "alle N Minuten. Ohne nr neu anlegen, mit nr ändern. stop/restart/reload sind gesperrt.",
                schema("nr?", "string", "Nummer eines bestehenden Eintrags", "art?", "string", "ansage oder befehl",
                        "text?", "string", "Ansagetext oder Befehl ohne /", "modus?", "string", "täglich oder alle",
                        "zeit?", "string", "HH:MM bei täglich", "alle_min?", "integer", "5–1440 bei alle", "an?", "string",
                        "ja oder nein", "nur_mit_spielern?", "string", "ja oder nein"), 1, 'D', (a, c) -> {
                    Map<String, String> f = new LinkedHashMap<>();
                    for (String k : List.of("nr", "art", "text", "modus", "zeit", "an", "nur_mit_spielern")) {
                        if (a.s(k) != null) {
                            f.put(k, a.s(k));
                        }
                    }
                    long every = a.n("alle_min", -1);
                    if (every >= 0) {
                        f.put("alle_min", String.valueOf(every));
                    }
                    return auto().zeitplanSetzen(f);
                }));
        t.add(new Tool("zeitplan_entfernen", "Zeitplan-Eintrag löschen", "Eintrag des Zeitplans entfernen.",
                schema("nr", "string", "Nummer des Eintrags"), 1, 'D',
                (a, c) -> Map.of("entfernt", auto().zeitplanEntfernen(nz(a.s("nr"))))));
        t.add(new Tool("konsole", "Konsole", "Befehl in der Minecraft-Konsole über RCON (ohne /).", schema("befehl",
                "string", "z. B. list, time set day, say Hallo"), 1, 'D', (a, c) -> dash.console(a.s("befehl"), c.by())));
        t.add(new Tool("nachricht", "Nachricht an alle", "Nachricht an alle Spieler im Chat.", schema("text", "string",
                "höchstens 200 Zeichen"), 1, 'S', (a, c) -> dash.broadcast(a.s("text"), c.by())));
        t.add(new Tool("spieler_aktion", "Spieler verwalten", "kick, ban, pardon, op, deop, whitelist-add, "
                + "whitelist-remove für einen Spieler.", schema("aktion", "string", "eine der Aktionen", "name", "string",
                "Spielername"), 1, 'D', (a, c) -> dash.playerAction(a.s("aktion"), a.s("name"), c.by())));
        t.add(new Tool("plugin_aktion", "Plugin-Aktion", "status, leistung, knoten, module, neuladen, stadtleben-an, "
                + "stadtleben-aus.", schema("aktion", "string", "eine der Aktionen"), 1, 'S',
                (a, c) -> dash.plugin().quick(a.s("aktion"), c.by())));
        t.add(new Tool("knoten_aktion", "Knoten freigeben/entziehen", "Rechenknoten eines Mitspielers freigeben oder "
                + "entziehen.", schema("aktion", "string", "freigeben oder entziehen", "name", "string",
                "Knotenname"), 1, 'D', (a, c) -> dash.plugin().nodeAction(a.s("aktion"), a.s("name"), c.by())));
        t.add(new Tool("mods_link", "Mod-Link", "Download-Link fürs Modpaket für einen Spieler (24 h).", schema("name",
                "string", "Spielername"), 1, 'S', (a, c) -> dash.plugin().modLink(a.s("name"), c.by())));
        t.add(new Tool("bericht_speichern", "Tagesbericht speichern", "Tagesbericht als Notiz dev01/Bericht JJJJ-MM-TT"
                + " ins Projektgedächtnis schreiben.", schema("datum?", "string", "JJJJ-MM-TT, Vorgabe heute"), 1, 'S',
                (a, c) -> {
                    java.time.LocalDate tag = datum(a.s("datum"));
                    return shop().werkstatt().writeNote("dev01", "Bericht " + tag, ls().bericht(tag), false);
                }));
        t.add(new Tool("sicherung_starten", "Sicherung jetzt", "Sicherung der Welt sofort starten.", schema(), 1, 'S',
                (a, c) -> dash.startBackup(c.by())));
        t.add(new Tool("minecraft_starten", "Minecraft starten", "Den gestoppten Minecraft-Server starten.", schema(), 1,
                'S', (a, c) -> dash.serviceAction("minecraft", "start", c.by())));
        t.add(new Tool("plan_abbrechen", "Neustart abbrechen", "Einen geplanten Neustart/Stopp abbrechen.", schema(), 1,
                'S', (a, c) -> dash.planner().cancel(c.by()) ? "abgebrochen" : "nichts geplant"));
        t.add(new Tool("notiz_schreiben", "Notiz schreiben", "Notiz anlegen, ersetzen oder ergänzen; die alte Fassung "
                + "bleibt als Sicherung.", schema("projekt", "string", "Projekt (a-z, 0-9, -)", "name", "string",
                "Name", "text", "string", "Inhalt (Markdown)", "anhaengen?", "boolean", "true = unten anfügen"), 1, 'S',
                (a, c) -> shop().werkstatt().writeNote(a.s("projekt"), a.s("name"), a.s("text"), a.b("anhaengen"))));
        t.add(new Tool("notiz_loeschen", "Notiz löschen", "Notiz löschen (bleibt als Sicherung auf dem Server).",
                schema("projekt", "string", "Projekt", "name", "string", "Name"), 1, 'D',
                (a, c) -> shop().werkstatt().deleteNote(a.s("projekt"), a.s("name"))));
        t.add(new Tool("aufgabe_anlegen", "Aufgabe anlegen", "Neue Aufgabe.", schema("projekt", "string", "Projekt",
                "titel", "string", "kurzer Titel", "text?", "string", "Beschreibung", "prio?", "string",
                "hoch, normal, niedrig", "faellig?", "string", "Fälligkeit JJJJ-MM-TT"), 1, 'S',  // umlaut-ok: MCP-Namen nur [a-z_]
                (a, c) -> shop().werkstatt().addTask(a.s("projekt"), a.s("titel"), a.s("text"), a.s("prio"),
                        a.s("faellig"))));  // umlaut-ok: MCP-Namen nur [a-z_]
        t.add(new Tool("aufgabe_aendern", "Aufgabe ändern", "Status (offen, läuft, erledigt), Titel, Text, Priorität"
                + " oder Fälligkeit ändern.", schema("id", "integer", "Kennung", "status?", "string",
                "offen, läuft, erledigt", "titel?", "string", "Titel", "text?", "string", "Beschreibung", "prio?",
                "string", "hoch, normal, niedrig", "faellig?", "string",  // umlaut-ok: MCP-Namen nur [a-z_]
                "JJJJ-MM-TT, leer = Fälligkeit entfernen"), 1, 'S',
                (a, c) -> shop().werkstatt().updateTask(a.n("id", -1), a.s("status"), a.s("titel"), a.s("text"),
                        a.s("prio"), a.s("faellig"))));  // umlaut-ok: MCP-Namen nur [a-z_]
        t.add(new Tool("aufgabe_loeschen", "Aufgabe löschen", "Aufgabe löschen.", schema("id", "integer", "Kennung"), 1,
                'D', (a, c) -> shop().werkstatt().deleteTask(a.n("id", -1))));
        t.add(new Tool("ablage_hochladen", "In die Ablage hochladen", "Upload vorbereiten: liefert einen curl-Befehl "
                + "(15 min, einmal).", schema("projekt", "string", "Projekt", "name", "string", "Dateiname ohne Pfad",
                "version?", "string", "Version", "notiz?", "string", "Notiz"), 1, 'S', (a, c) -> {
                    String token = shop().ablage().prepare(a.s("projekt"), a.s("name"), a.s("version"), a.s("notiz"));
                    return "Hochladen (15 min, einmal; -k wegen des eigenen Zertifikats):\ncurl -k -T \"" + a.s("name")
                            + "\" " + c.origin() + "/ablage/hochladen/" + token;
                }));
        t.add(new Tool("ablage_loeschen", "Aus der Ablage löschen", "Datei aus der Ablage löschen (endgültig).",
                schema("id", "string", "Kennung"), 1, 'D', (a, c) -> shop().ablage().delete(a.s("id"))));
        t.add(new Tool("erreichbarkeit_ziel", "Erreichbarkeits-Ziel", "Dienst zur Erreichbarkeitsprüfung hinzufügen.",
                schema("name", "string", "Name", "url", "string", "http(s)://…", "minuten?", "integer",
                        "Abstand, mindestens 5 (Vorgabe 15)"), 1, 'S', (a, c) -> {
                    shop().erreichbarkeit().add(a.s("name"), a.s("url"), (int) a.n("minuten", 15));
                    return "eingetragen";
                }));
        t.add(new Tool("erreichbarkeit_entfernen", "Erreichbarkeits-Ziel entfernen", "Ziel entfernen.", schema("name",
                "string", "Name"), 1, 'D', (a, c) -> shop().erreichbarkeit().remove(a.s("name"))));
        // ------------------------------------------------ voll
        t.add(new Tool("minecraft_neustart", "Minecraft neu starten", "Neustart oder Stopp mit Ansage im Spiel "
                + "(abbrechbar mit plan_abbrechen).", schema("vorlauf_s", "integer", "Vorlauf in Sekunden (0–3600)",
                "stopp?", "boolean", "true = nur stoppen"), 2, 'D', (a, c) -> dash.plan("minecraft", a.b("stopp")
                ? "stopp" : "neustart", (int) a.n("vorlauf_s", 60), c.by())));
        t.add(new Tool("rechner_neustart", "dev01 neu starten", "Den ganzen Server neu starten, mit Ansage.",
                schema("vorlauf_s", "integer", "Vorlauf in Sekunden (0–3600)"), 2, 'D',
                (a, c) -> dash.plan("rechner", "neustart", (int) a.n("vorlauf_s", 300), c.by())));
        t.add(new Tool("relay_neustart", "Relay neu starten", "Baumeister-Relay neu starten (Apps verbinden sich neu).",
                schema(), 2, 'D', (a, c) -> dash.serviceAction("baumeister-relay", "restart", c.by())));
        t.add(new Tool("plugin_einstellung_setzen", "Plugin-Einstellung setzen", "Einen Wert in config.yml ändern; "
                + "Sicherung, Neuladen, Rückrollen bei Ablehnung.", schema("pfad", "string",
                "z. B. stadtleben.an", "wert", "string", "neuer Wert (Typ wie bisher)"), 2, 'D', (a, c) -> {
                    String base = (String) dash.plugin().settings().get("stand");
                    Map<String, String> ch = new TreeMap<>();
                    ch.put(nz(a.s("pfad")), nz(a.s("wert")));
                    return dash.plugin().saveSettings(base, ch, c.by());
                }));
        t.add(new Tool("plugin_einspielen", "Plugin einspielen", "Ein Plugin-JAR aus der Ablage auf dem "
                + "Minecraft-Server einspielen (prüft plugin.yml, sichert die alte Fassung) und optional mit Ansage neu "
                + "starten. Ablauf aus Claude Code: ablage_hochladen → curl → plugin_einspielen.", schema("ablage_id",
                "string", "Kennung aus ablage_liste", "vorlauf_s?", "integer",
                "Neustart nach so vielen Sekunden (0–3600); fehlt oder -1 = erst beim nächsten Neustart"), 2, 'D',
                (a, c) -> {
                    var hit = shop().ablage().byId(nz(a.s("ablage_id")))
                            .orElseThrow(() -> new Dashboard.UserError(404, "Datei nicht in der Ablage."));
                    return dash.plugins().deploy(hit.getValue(), hit.getKey().name(), (int) a.n("vorlauf_s", -1),
                            c.by());
                }));
        t.add(new Tool("plugin_vorige_fassung", "Plugin zurücksetzen", "Die zuletzt gesicherte Fassung eines "
                + "Plugin-JARs zurückholen (die aktuelle wird dabei selbst gesichert).", schema("datei", "string",
                "Dateiname, z. B. Baumeister-0.2.0.jar", "vorlauf_s?", "integer", "Neustart nach so vielen Sekunden; "
                + "fehlt = ohne"), 2, 'D', (a, c) -> dash.plugins().rollback(a.s("datei"), (int) a.n("vorlauf_s", -1),
                c.by())));
        t.add(new Tool("server_eigenschaft_setzen", "server.properties ändern", "Einen der freigegebenen Werte in "
                + "server.properties ändern (Sicherung durch den Server; wirkt nach dem nächsten Neustart). RCON, Ports "
                + "und online-mode sind gesperrt.", schema("schluessel", "string", "z. B. motd, max-players, "  // umlaut-ok: MCP-Namen nur [a-z_]
                + "view-distance", "wert", "string", "neuer Wert"), 2, 'D', (a, c) -> {
                    String base = (String) dash.eigenschaften().read().get("stand");
                    Map<String, String> ch = new TreeMap<>();
                    ch.put(nz(a.s("schluessel")), nz(a.s("wert")));  // umlaut-ok: MCP-Namen nur [a-z_]
                    return dash.eigenschaften().save(base, ch, c.by());
                }));
        t.add(new Tool("aufraeumen", "Aufräumen", "Alte Logs (*.log.gz, absturz-*.log) oder alte Plugin-Sicherungen "  // umlaut-ok: MCP-Namen nur [a-z_]
                + "(plugins-backup-JJJJ-MM-TT, die neueste bleibt) endgültig löschen. Vorher mit speicher ansehen.",
                schema("art", "string", "logs oder plugin-sicherungen", "tage", "integer",
                        "Mindestalter in Tagen (7–365)"), 2, 'D',
                (a, c) -> dash.speicher().cleanup(a.s("art"), (int) a.n("tage", -1), c.by())));
        t.add(new Tool("pakete_aktualisieren", "Paketlisten holen", "apt-get update im Hintergrund.", schema(), 2, 'S',
                (a, c) -> dash.packageAction("aktualisieren", c.by())));
        t.add(new Tool("pakete_einspielen", "Updates einspielen", "apt-get upgrade im Hintergrund (ohne Entfernen).",
                schema(), 2, 'D', (a, c) -> dash.packageAction("einspielen", c.by())));
        ausbau(t);
        return List.copyOf(t);
    }

    /**
     * Ausbau 2026-12-16 (Wunsch: den MCP „so weit ausbauen wie es nur geht“): alles, was die Seite kann und MCP noch
     * nicht, soweit es sich mit festen, geprüften Aufrufen machen lässt – dazu ein Lagebild als Einstieg, die Suche
     * im Werkzeugkasten und das Aufrufprotokoll. Stufen wie auf der Seite: Was dort eine frische Bestätigung verlangt
     * (WebServer.needsConfirmation), ist hier „voll“.
     *
     * Bewusst NICHT über MCP: Webhook-Adresse der Automatik (dev01 schickte dann Meldungen an eine beliebige Adresse),
     * Link-Downloader starten (lädt beliebige Adressen aus dem Netz), Ausbau-Läufe starten und mergen (kosten Geld,
     * ändern das Repo), Schlüssel, Passwort und MCP-Zugänge selbst – ein Agent soll sich keine Rechte verschaffen.
     */
    private void ausbau(List<Tool> t) {
        // ------------------------------------------------ Einstieg und Überblick (lesen)
        t.add(new Tool("lagebild", "Lagebild", "Der Einstieg: Gesamtampel und Ampeln je Bereich (Minecraft, Takt, "
                + "Rechner, Platten, Alarme, von außen), aktive Alarme, geplanter Neustart, Leistungshinweise, neue "
                + "Fehler im Log, Absturzberichte der letzten 7 Tage, Grief-Verdacht – und welche Werkzeuge als Nächstes "
                + "helfen. Teile, die nicht lesbar sind, stehen unter fehler, der Rest kommt trotzdem.", schema(), 0,
                'L', (a, c) -> lagebild()));
        t.add(new Tool("werkzeuge_suchen", "Werkzeug finden", "Im Werkzeugkasten suchen (Name, Titel, Beschreibung; "
                + "mehrere Wörter = alle müssen passen). Zeigt auch Werkzeuge, die dieser Zugang nicht aufrufen darf.",
                schema("suche", "string", "z. B. spieler, neustart, log"), 0, 'L', (a, c) -> suchen(a.s("suche"),
                c.level())));
        t.add(new Tool("mcp_protokoll", "MCP-Aufrufe", "Die letzten MCP-Aufrufe (Zeit, Zugang, Werkzeug, Dauer, "
                + "Ergebnis; ohne Argumente) und je Werkzeug Aufrufe, Fehler und mittlere Dauer seit dem Start.",
                schema("anzahl?", "integer", "1–300, Vorgabe 50", "zugang?", "string", "nur dieser Zugang"), 0, 'L',
                (a, c) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("aufrufe", protokoll.letzte((int) Math.max(1, Math.min(McpProtokoll.KEEP, a.n("anzahl", 50))),
                            a.s("zugang")));
                    m.put("statistik", protokoll.statistik());
                    return m;
                }));
        t.add(new Tool("alarmverlauf", "Alarmverlauf", "Alarme der Automatik mit Beginn, Ende und Dauer (übersteht "
                + "Neustarts) und die Statistik der letzten 7 Tage je Alarm.", schema("anzahl?", "integer",
                "1–" + Alarmverlauf.MAX + ", Vorgabe 50"), 0, 'L',
                (a, c) -> auto().verlauf((int) Math.max(1, Math.min(Alarmverlauf.MAX, a.n("anzahl", 50))))));
        t.add(new Tool("ki_status", "KI-Stand", "Claude-Anbindung (eingerichtet, erreichbar, Monatsbudget und Kosten) "
                + "und die gesammelte Leistung der eigenen Rechenknoten.", schema(), 0, 'L', (a, c) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("claude", dash.ki().claudeStatus());
                    try {
                        m.put("knoten", dash.plugin().nodes().get("summe"));
                    } catch (IOException e) {
                        // Ohne Knotendatei des Plugins bleibt wenigstens der Claude-Stand sichtbar.
                        m.put("knoten_fehler", e.getMessage());
                    }
                    return m;
                }));
        t.add(new Tool("aussen_pruefen", "Von außen erreichbar?", "Öffentliche IPv4 von der FRITZ!Box (UPnP), Ping "
                + "durch die Portfreigabe, passt der DDNS-Name. Ohne neu höchstens 10 min alt.", schema("neu?",
                "boolean", "true = jetzt neu messen"), 0, 'N', (a, c) -> dash.aussen().status(a.b("neu"))));
        t.add(new Tool("downloads_liste", "Link-Downloader", "Aufträge des Link-Downloaders mit Zustand, Fortschritt "
                + "und Dateien, Belegung und Aufbewahrung. Starten nur im Dashboard.", schema(), 0, 'L',
                (a, c) -> dash.downloads().overview()));
        t.add(new Tool("dashboard_fassung", "Fassung des Dashboards", "Laufende Prüfsumme des Dashboards, ob es aus "
                + "GitHub eingespielt wurde (Commit) und die neueste gebaute Fassung auf main.", schema(), 0, 'L',
                (a, c) -> dash.fassung()));
        t.add(new Tool("ausbau_laeufe", "Ausbau-Läufe", "Läufe von „Dashboard ausbauen mit Claude“: Wunsch, Zustand, "  // umlaut-ok: MCP-Namen nur [a-z_]
                + "Kosten, Pull Request. Starten und Mergen nur im Dashboard.", schema(), 0, 'L',
                (a, c) -> dash.ki().ausbau()));
        // ------------------------------------------------ Logbuch und Wartung (2026-12-16)
        t.add(new Tool("logbuch", "Logbuch", "Wer hat wann was am Server getan – Aktionen im Dashboard, schreibende "
                + "MCP-Aufrufe, Anmeldungen und die Automatik, mit Ergebnis (ok, abgelehnt, störung, fehler); übersteht "
                + "Neustarts. pruefen=true rechnet zusätzlich die Hash-Kette der Dateien nach (auffällig = jemand hat "  // umlaut-ok: MCP-Namen nur [a-z_]
                + "sie verändert).", schema("anzahl?", "integer", "1–200, Vorgabe 50", "suche?", "string",
                "Wörter, die in wer, Aktion, Einzelheiten oder Meldung stehen müssen", "weg?", "string",
                "web, mcp, automatik oder system", "nur_auffaellig?", "boolean", "nur Abgelehntes, Störungen und Fehler",  // umlaut-ok: MCP-Namen nur [a-z_]
                "pruefen?", "boolean", "Kette nachrechnen"), 0, 'L', (a, c) -> {  // umlaut-ok: MCP-Namen nur [a-z_]
                    Map<String, Object> m = new LinkedHashMap<>(lb().liste((int) Math.max(1, Math.min(200,
                            a.n("anzahl", 50))), a.s("suche"), a.s("weg"), a.b("nur_auffaellig")));  // umlaut-ok
                    if (a.b("pruefen")) {  // umlaut-ok: MCP-Namen nur [a-z_]
                        m.put("kette", lb().prüfen());
                    }
                    return m;
                }));
        t.add(new Tool("wartung_status", "Wartungsmodus", "Ist der Minecraft-Server für Spieler geschlossen "
                + "(Wartungsmodus des Baumeister-Plugins)? Grund, seit wann, von wem, wer trotzdem hinein darf, wie "
                + "viele Verbindungen abgewiesen wurden.", schema(), 0, 'L', (a, c) -> dash.wartung().status()));
        t.add(new Tool("wartung_setzen", "Wartungsmodus schalten", "Minecraft-Server für Spieler schließen, ohne ihn "
                + "zu stoppen (an: trennt sofort alle ohne Zugang, weist neue Verbindungen mit dem Grund ab, übersteht "
                + "einen Neustart) oder wieder öffnen (aus). erlauben/verbieten pflegt die Liste der Spieler, die "
                + "während einer Wartung hinein dürfen (Operatoren immer).", schema("aktion", "string",
                "an, aus, erlauben oder verbieten", "grund?", "string", "bei an: kurzer Grund, höchstens "
                + Wartung.MAX_GRUND + " Zeichen", "name?", "string", "bei erlauben/verbieten: Spielername"), 1, 'D',
                (a, c) -> dash.wartung().set(a.s("aktion"), a.s("grund"), a.s("name"), c.by())));
        // ------------------------------------------------ Spieler (lesen)
        t.add(new Tool("spieler_vergleich", "Zwei Spieler vergleichen", "Zwei Spieler aus dem Spielerbuch "
                + "nebeneinander: je Kennzahl beide Werte und wer vorn liegt, dazu Spielertyp und Ränge.",
                schema("a", "string", "erster Spielername", "b", "string", "zweiter Spielername"), 0, 'L',
                (a, c) -> ls().buch.vergleiche(uuidVon(a.s("a")), uuidVon(a.s("b")))));
        t.add(new Tool("ranglisten", "Ranglisten", "Die besten 5 je Kategorie (Spielzeit, Abbau, Strecke, Kills, Tode "
                + "…) – für immer und für diese Woche.", schema(), 0, 'L', (a, c) -> {
                    List<Map<String, Object>> alle = ls().buch.all();
                    Map<String, Object> w = ls().woche(alle);
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("gesamt", Spielerbuch.ranglisten(alle, 5));
                    m.put("woche", w != null && Boolean.TRUE.equals(w.get("vorhanden"))
                            ? Wochenbilanz.wochenRanglisten(w, 5) : Map.of());
                    return m;
                }));
        t.add(new Tool("karte_heatmap", "Wo wird gespielt?", "Aufenthalt der Spieler in einer Welt: Felder von 16×16 "
                + "Blöcken [feld_x, feld_z, anzahl] aus den Bewegungsspuren (nur Bewegung, kein AFK).",
                schema("welt", "string", "Weltname wie in welten", "stunden?", "integer", "1–24, Vorgabe 24"), 0, 'L',
                (a, c) -> ls().spuren.heat(nz(a.s("welt")), clock.millis(), Math.max(1, Math.min(24,
                        a.n("stunden", 24))) * 3_600_000L, 16)));
        t.add(new Tool("schutz_einstufung", "Grief-Einstufung", "Letzte CoreProtect-Auswertung mit Einstufung je "
                + "Spieler (verdächtig, beobachten, unauffällig, vertraut), Gründen und Vorschlag – dieselben Regeln wie "
                + "der Grief-Alarm – und der Verlauf der Auswertungen.", schema(), 0, 'L', (a, c) -> {
                    Automatik au = automatik;
                    return dash.schutz().einstufung(au == null ? Automatik.defaults() : au.settings(), dash.opsNames());
                }));
        // ------------------------------------------------ verwalten
        t.add(new Tool("fehlerbild_quittieren", "Fehlermuster quittieren", "Ein bekanntes Muster aus log_fehlerbild "
                + "ausblenden, bis es danach wieder auftritt (an=false nimmt die Quittung zurück).",
                schema("schluessel", "string", "schlüssel des Musters aus log_fehlerbild", "muster?", "string",  // umlaut-ok: MCP-Namen nur [a-z_]
                        "Mustertext zur Erinnerung", "an?", "boolean", "Vorgabe true"), 1, 'S',
                (a, c) -> Map.of("geändert", dash.fehlerbild().ack(a.s("schluessel"), a.s("muster"),  // umlaut-ok: MCP-Namen nur [a-z_]
                        !(a.o().get("an") instanceof Json.Bool b) || b.value(), java.time.LocalDateTime.now(clock)))));
        t.add(new Tool("erreichbarkeit_jetzt", "Ziel jetzt prüfen", "Ein eingetragenes Erreichbarkeits-Ziel sofort "
                + "prüfen (Ergebnis nach einigen Sekunden in erreichbarkeit).", schema("name", "string",
                "Name des Ziels"), 1, 'S', (a, c) -> {
                    String n = nz(a.s("name"));
                    if (shop().erreichbarkeit().status().stream().noneMatch(z -> n.equals(z.get("name")))) {
                        throw new Dashboard.UserError(404, "Kein Ziel „" + n + "“.");
                    }
                    shop().erreichbarkeit().checkNow(n);
                    return "wird geprüft";
                }));
        t.add(new Tool("zeitplan_jetzt", "Zeitplan-Eintrag jetzt", "Einen Eintrag des Zeitplans sofort ausführen "
                + "(Ansage oder Konsolenbefehl, wie eingetragen).", schema("nr", "string", "Nummer des Eintrags"), 1,
                'D', (a, c) -> auto().zeitplanJetzt(nz(a.s("nr")))));
        t.add(new Tool("wochenbilanz_speichern", "Wochenbilanz speichern", "Die Wochenbilanz als Notiz „dev01/"
                + "Wochenbilanz JJJJ-MM-TT“ ins Projektgedächtnis schreiben.", schema(), 1, 'S', (a, c) -> {
                    Map<String, Object> w = ls().wochenbilanz();
                    return shop().werkstatt().writeNote("dev01", "Wochenbilanz " + w.get("bis"),
                            Wochenbilanz.markdown(w, java.time.ZoneId.systemDefault()), false);
                }));
        // ------------------------------------------------ voll
        t.add(new Tool("gegenstaende_entfernen", "Gegenstände im Chunk entfernen", "Alle liegenden Gegenstände "  // umlaut-ok: MCP-Namen nur [a-z_]
                + "(nur minecraft:item) in einem Chunk endgültig entfernen – gegen Lag an einem Hotspot aus "
                + "server_leistung.", schema("welt", "string", "Weltname", "cx", "integer", "Chunk x", "cz", "integer",
                "Chunk z"), 2, 'D', (a, c) -> dash.leistung().clearItems(a.s("welt"), num(a, "cx"), num(a, "cz"),
                c.by())));
        t.add(new Tool("automatik_setzen", "Automatik einstellen", "Täglicher Neustart und Bericht, Alarme und "
                + "Grief-Wache einstellen. Nur die angegebenen Felder ändern sich. Die Webhook-Adresse gibt es nur im "
                + "Dashboard.", schema("neustart_an?", "boolean", "täglicher Minecraft-Neustart", "neustart_zeit?",
                "string", "HH:MM", "neustart_vorlauf_s?", "integer", "0–3600", "bericht_an?", "boolean",
                "täglicher Tagesbericht", "bericht_zeit?", "string", "HH:MM", "alarme_an?", "boolean", "Alarme",
                "tps_unter?", "integer", "1–20", "platte_ueber?", "integer", "50–99 %", "ram_ueber?", "integer",  // umlaut-ok: MCP-Namen nur [a-z_]
                "50–99 %", "mspt_ueber?", "integer", "10–500 ms", "sicherung_max_h?", "integer", "6–336",  // umlaut-ok: MCP-Namen nur [a-z_]
                "grief_an?", "boolean", "Grief-Alarm", "grief_grenze?", "integer", "Blöcke je Stunde, 50–100000",
                "grief_takt_min?", "integer", "5–240", "grief_ausnahmen?", "string", "Spielernamen, durch Komma"),
                2, 'D', (a, c) -> {
                    Map<String, String> f = automatikFelder(a.o());
                    if (f.isEmpty()) {
                        throw new Dashboard.UserError(400, "Kein Feld angegeben.");
                    }
                    auto().update(f);
                    LOG.info("dashboard | automatik_mcp | von=" + c.by() + " felder=" + f.keySet());
                    Map<String, Object> m = new LinkedHashMap<>(auto().settings());
                    m.remove("webhook_url");
                    return m;
                }));
    }

    /**
     * MCP-Argumente → Formularfelder der Automatik. Feste Zuordnung statt Durchreichen: Nur diese Felder kommen an,
     * webhook_url und webhook_art nie (siehe {@link #ausbau}). Zahlen und Wahrheitswerte als Text, wie das Formular
     * sie schickt; Automatik.update prüft Grenzen und Format selbst. Rein, testbar.
     */
    static Map<String, String> automatikFelder(Json.Obj o) throws Dashboard.UserError {
        Map<String, String> namen = new LinkedHashMap<>();
        for (String k : List.of("neustart_an", "neustart_zeit", "neustart_vorlauf_s", "bericht_an", "bericht_zeit",
                "alarme_an", "tps_unter", "sicherung_max_h", "grief_an", "grief_grenze", "grief_takt_min",
                "grief_ausnahmen")) {
            namen.put(k, k);
        }
        namen.put("mspt_ueber", "mspt_über");  // umlaut-ok: MCP-Namen nur [a-z_]
        namen.put("platte_ueber", "platte_über");  // umlaut-ok: MCP-Namen nur [a-z_]
        namen.put("ram_ueber", "ram_über");  // umlaut-ok: MCP-Namen nur [a-z_]
        Map<String, String> f = new LinkedHashMap<>();
        for (Map.Entry<String, Json.Value> e : o.fields().entrySet()) {
            String ziel = namen.get(e.getKey());
            if (ziel == null) {
                throw new Dashboard.UserError(400, "Unbekanntes Feld: " + e.getKey());
            }
            f.put(ziel, switch (e.getValue()) {
                case Json.Bool b -> b.value() ? "ja" : "nein";
                case Json.Num n -> {
                    java.util.OptionalLong v = n.exactLong();
                    if (v.isEmpty()) {
                        throw new Dashboard.UserError(400, e.getKey() + ": ganze Zahl.");
                    }
                    yield Long.toString(v.getAsLong());
                }
                case Json.Str s -> s.value();
                default -> throw new Dashboard.UserError(400, e.getKey() + ": Text, Zahl oder true/false.");
            });
        }
        return f;
    }

    /** Spielername → UUID aus dem Spielerbuch (ohne Groß/Klein). */
    private String uuidVon(String name) throws Dashboard.UserError {
        for (Map<String, Object> p : ls().buch.all()) {
            if (String.valueOf(p.get("name")).equalsIgnoreCase(nz(name).strip())) {
                return (String) p.get("uuid");
            }
        }
        throw new Dashboard.UserError(404, "Spieler „" + name + "“ unbekannt.");
    }

    /** Ein Teil des Lagebilds; darf scheitern, ohne die anderen mitzureißen. */
    private interface Teil {
        Object get() throws Exception;
    }

    private static Object teil(Map<String, Object> fehler, String name, Teil t) {
        try {
            return t.get();
        } catch (Exception e) {
            fehler.put(name, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    /**
     * Lagebild (2026-12-16): Vorher brauchte Claude für „wie geht es dem Server?“ fünf bis acht Aufrufe (server_status,
     * minecraft_status, server_leistung, automatik, log_fehlerbild, schutz_protokoll …) und musste die Schwellen selbst
     * kennen. Jetzt ein Aufruf mit denselben Ampeln wie „Heute“ auf der Seite (Ampel, Schwellen der Automatik) und
     * dem Hinweis, wo man weiterliest. Jeder Teil einzeln abgesichert: Hängt RCON oder fehlt die Leistungsdatei, kommt
     * der Rest trotzdem.
     */
    private Map<String, Object> lagebild() {
        Map<String, Object> fehler = new LinkedHashMap<>();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("zeit_ms", clock.millis());
        Automatik au = automatik;
        Map<String, Object> autoCfg = au == null ? Map.of() : au.settings();
        List<?> alarme = autoCfg.get("alarme_aktiv") instanceof List<?> l ? l : List.of();
        Map<String, Object> rechner = map(teil(fehler, "rechner", () -> dash.stats().snapshot()));
        Map<String, Object> mc = map(teil(fehler, "minecraft", () -> dash.minecraftNow()));
        Map<String, Object> lg = map(teil(fehler, "leistung", () -> dash.leistung().status()));
        Map<String, Object> aussen = map(teil(fehler, "aussen", () -> dash.aussen().status(false)));
        List<Map<String, Object>> ampeln = Ampel.bewerten(rechner, mc, lg, alarme, aussen, autoCfg);
        // Wartungsmodus (2026-12-16): als eigene Ampel, solange er an ist – ein Agent soll nicht „alles grün“ melden,
        // während kein Spieler auf den Server kommt.
        Map<String, Object> wartung = map(teil(fehler, "wartung", () -> dash.wartung().status()));
        Map<String, Object> wartungAmpel = Ampel.wartung(wartung, clock.millis());
        if (wartungAmpel != null) {
            ampeln.add(wartungAmpel);
            m.put("wartung", wartung);
        }
        m.put("gesamt", Ampel.gesamt(ampeln));
        m.put("ampeln", ampeln);
        m.put("alarme", alarme.stream().map(k -> Ampel.alarmName(String.valueOf(k))).toList());
        m.put("minecraft", mc);
        m.put("geplant", teil(fehler, "geplant", () -> dash.planner().describe()));
        if (lg.containsKey("hinweise")) {
            m.put("leistung_hinweise", lg.get("hinweise"));
        }
        // Nur offene Muster aus latest.log: quittierte und bekannte kennt der Betreiber schon.
        List<Map<String, Object>> neu = new ArrayList<>();
        Object fb = teil(fehler, "fehlerbild", () -> dash.fehlerbild().patterns(0, java.time.LocalDate.now(clock)));
        if (map(fb).get("muster") instanceof List<?> muster) {
            for (Object o : muster) {
                Map<String, Object> g = map(o);
                if (!Boolean.TRUE.equals(g.get("quittiert")) && neu.size() < 5) {
                    Map<String, Object> k = new LinkedHashMap<>();
                    for (String f : List.of("stufe", "quelle", "muster", "anzahl", "letztes", "schlüssel")) {
                        k.put(f, g.get(f));
                    }
                    neu.add(k);
                }
            }
        }
        m.put("fehler_neu", neu);
        long woche = clock.millis() - 7 * 86_400_000L;
        Object ab = teil(fehler, "abstürze", () -> dash.fehlerbild().reports());
        List<Object> abstürze = new ArrayList<>();
        if (ab instanceof List<?> rs) {
            for (Object o : rs) {
                if (map(o).get("zeit_ms") instanceof Number z && z.longValue() >= woche) {
                    abstürze.add(Map.of("name", String.valueOf(map(o).get("name")), "beschreibung",
                            String.valueOf(map(o).getOrDefault("beschreibung", ""))));
                }
            }
        }
        m.put("abstürze_7_tage", abstürze);
        Map<String, Object> schutz = map(teil(fehler, "schutz", () -> dash.schutz().einstufung(au == null
                ? Automatik.defaults() : autoCfg, dash.opsNames())));
        Map<String, Object> zähler = map(schutz.get("zusammenfassung"));
        long verdacht = zähler.get("verdächtig") instanceof Number n ? n.longValue() : 0;
        m.put("grief_verdacht", verdacht);
        m.put("weiter_mit", weiterMit(ampeln, verdacht, neu.size(), abstürze.size(), fehler.keySet()));
        if (!fehler.isEmpty()) {
            m.put("fehler", fehler);
            // Fehlende Teile ergeben graue oder gar keine Ampeln – die Gesamtampel stünde sonst auf Grün, obwohl man
            // über diese Teile nichts weiß.
            if (Ampel.GUT.equals(map(m.get("gesamt")).get("stufe")) || Ampel.GRAU.equals(map(m.get("gesamt"))
                    .get("stufe"))) {
                m.put("gesamt", Map.of("stufe", Ampel.WARN, "text", "Nicht lesbar: " + String.join(", ",
                        fehler.keySet())));
            }
        }
        return m;
    }

    /** Ampel-Bereich → Werkzeuge, mit denen man ihm nachgeht. */
    private static final Map<String, String> WERKZEUG_JE_BEREICH = Map.of(
            "minecraft", "minecraft_status, server_log, absturzberichte",
            "takt", "server_leistung (Hotspots, Hinweise)",
            "rechner", "server_status, verlauf",
            "platte", "speicher, dann aufraeumen",  // umlaut-ok: MCP-Namen nur [a-z_]
            "alarme", "alarmverlauf, automatik",
            "wartung", "wartung_status; beenden mit wartung_setzen aktion=aus (nach Rückfrage)",
            "aussen", "aussen_pruefen mit neu=true");

    /**
     * Was als Nächstes? Je Ampel, die nicht gut (und nicht grau) ist, die passenden Werkzeuge; dazu Grief-Verdacht,
     * neue Fehler und Abstürze. Ohne Befund ein Satz, damit Claude nicht weitersucht – aber nur, wenn alle Teile
     * lesbar waren: Graue Ampeln aus fehlenden Daten sind kein „alles gut“. Rein, testbar.
     */
    static List<String> weiterMit(List<Map<String, Object>> ampeln, long verdacht, int neueFehler, int abstürze,
            java.util.Collection<String> nichtLesbar) {
        List<String> out = new ArrayList<>();
        if (!nichtLesbar.isEmpty()) {
            out.add("Nicht lesbar: " + String.join(", ", nichtLesbar) + " – einzeln nachsehen (server_status, "
                    + "minecraft_status, server_leistung, log_fehlerbild)");
        }
        for (Map<String, Object> a : ampeln) {
            String st = String.valueOf(a.get("stufe"));
            if ((Ampel.WARN.equals(st) || Ampel.SCHLECHT.equals(st)) && WERKZEUG_JE_BEREICH.containsKey(
                    String.valueOf(a.get("id")))) {
                out.add(a.get("bereich") + " (" + a.get("text") + "): " + WERKZEUG_JE_BEREICH.get(String.valueOf(
                        a.get("id"))));
            }
        }
        if (verdacht > 0) {
            out.add(verdacht + " Spieler unter Grief-Verdacht: schutz_einstufung, dann spieler_spur; zurücksetzen nur "
                    + "nach Rückfrage (schutz_zuruecksetzen)");  // umlaut-ok: MCP-Namen nur [a-z_]
        }
        if (neueFehler > 0) {
            out.add(neueFehler + " offene Fehlermuster im Log: log_fehlerbild, bekannte mit fehlerbild_quittieren "
                    + "ausblenden");
        }
        if (abstürze > 0) {
            out.add(abstürze + " Absturzbericht(e) in 7 Tagen: absturzbericht_lesen");
        }
        if (out.isEmpty()) {
            out.add("Nichts zu tun – alles im grünen Bereich.");
        }
        return out;
    }

    /** Werkzeugsuche: jedes Wort muss in Name, Titel oder Beschreibung stehen. Höchstens 40 Treffer. */
    List<Map<String, Object>> suchen(String suche, int level) throws Dashboard.UserError {
        String q = nz(suche).strip().toLowerCase(java.util.Locale.ROOT);
        if (q.length() < 2 || q.length() > 100) {
            throw new Dashboard.UserError(400, "Suche 2 bis 100 Zeichen.");
        }
        String[] wörter = q.split("\\s+");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Tool x : tools) {
            String text = (x.name + " " + x.title + " " + x.description).toLowerCase(java.util.Locale.ROOT);
            if (java.util.Arrays.stream(wörter).allMatch(text::contains) && out.size() < 40) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", x.name);
                m.put("titel", x.title);
                m.put("beschreibung", x.description);
                m.put("stufe", SCOPES.get(x.level));
                m.put("erlaubt", x.level <= level);
                out.add(m);
            }
        }
        return out;
    }

    static java.time.LocalDate datum(String s) throws Dashboard.UserError {
        if (s == null || s.isBlank()) {
            return java.time.LocalDate.now();
        }
        try {
            return java.time.LocalDate.parse(s.strip());
        } catch (java.time.format.DateTimeParseException e) {
            throw new Dashboard.UserError(400, "Datum als JJJJ-MM-TT.");
        }
    }

    /** Ganzzahl-Argument als Text (für die gemeinsame Prüfung in BaumeisterLink); fehlt = null. */
    private static String num(Args a, String k) {
        long v = a.n(k, Long.MIN_VALUE);
        return v == Long.MIN_VALUE ? a.s(k) : Long.toString(v);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    List<Tool> tools() {
        return tools;
    }

    // ---------------------------------------------------------------- Protokoll

    Map<String, Object> handle(Json.Obj req, String scope, String who) {
        return handle(req, scope, who, "https://<server>:8443");
    }

    /** {@code origin}: eigene Adresse aus Sicht des Aufrufers (für curl-Befehle und Links). */
    Map<String, Object> handle(Json.Obj req, String scope, String who, String origin) {
        Object id = req.get("id") == null ? null : KiLink.plain(req.get("id"));
        String method = req.get("method") instanceof Json.Str s ? s.value() : "";
        if (req.get("id") == null) {
            return null; // Benachrichtigung (notifications/initialized u. a.)
        }
        int level = Math.max(0, SCOPES.indexOf(scope));
        try {
            Object result = switch (method) {
                case "initialize" -> {
                    String asked = req.get("params") instanceof Json.Obj p && p.get("protocolVersion")
                            instanceof Json.Str v ? v.value() : PROTOCOL;
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("protocolVersion", asked.compareTo("2025-03-26") >= 0 ? asked : PROTOCOL);
                    r.put("capabilities", Map.of("tools", Map.of("listChanged", false), "resources",
                            Map.of("listChanged", false), "prompts", Map.of("listChanged", false), "completions",
                            Map.of()));
                    r.put("serverInfo", Map.of("name", "baumeister-dashboard", "title", "dev01 – Server-Werkzeuge",
                            "version", "0.4.0"));
                    r.put("instructions", "Werkzeuge für den Server dev01 (Debian), den Minecraft-Server mit dem "
                            + "Baumeister-Plugin, das Projektgedächtnis (Notizen, Aufgaben, Ablage) für StreamWizard und "
                            + "andere Projekte, Netzprüfungen und KI. Stufe dieses Zugangs: " + SCOPES.get(level)
                            + ". Einstieg: lagebild (ein Aufruf, sagt auch, womit es weitergeht); ein passendes Werkzeug "
                            + "findet werkzeuge_suchen. Vor zerstörerischen Werkzeugen (destructiveHint) den Nutzer "
                            + "fragen. Schreibende Werkzeuge sind auf " + McpProtokoll.SCHREIBEN_JE_MINUTE
                            + " Aufrufe je Minute gebremst. Gegen streamwizard.de sparsam prüfen (fail2ban).");
                    yield r;
                }
                case "ping" -> Map.of();
                case "tools/list" -> {
                    List<Object> list = new ArrayList<>();
                    for (Tool t : tools) {
                        if (t.level <= level) {
                            list.add(t.describe());
                        }
                    }
                    yield Map.of("tools", list);
                }
                case "tools/call" -> call(req, level, new Ctx(who, origin, level));
                case "resources/list" -> Map.of("resources", resources());
                case "resources/templates/list" -> Map.of("resourceTemplates", VORLAGEN.stream().map(v -> Map.of(
                        "uriTemplate", v[0], "name", v[1], "description", v[2], "mimeType", v[3])).toList());
                case "resources/read" -> readResource(req);
                case "prompts/list" -> Map.of("prompts", PROMPTS.stream().map(Prompt::describe).toList());
                case "prompts/get" -> prompt(req);
                case "completion/complete" -> complete(req);
                default -> throw new RpcError(-32601, "Methode unbekannt: " + method);
            };
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("jsonrpc", "2.0");
            out.put("id", id);
            out.put("result", result);
            return out;
        } catch (RpcError e) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("jsonrpc", "2.0");
            out.put("id", id);
            out.put("error", Map.of("code", e.code, "message", e.getMessage()));
            return out;
        }
    }

    // ---------------------------------------------------------------- Ressourcen, Vorlagen, Prompts, Ergänzung

    /**
     * Ressourcen (Wunsch 2026-12-06: das Projektgedächtnis direkt als Kontext in Claude): jede Notiz als
     * notiz://projekt/name, dazu feste dev01://…-Adressen. Seit 2026-12-16 auch Lagebild, Leistung, Wochenbilanz und
     * Baumeister – Dinge, die man gern als Kontext an ein Gespräch hängt, ohne ein Werkzeug aufzurufen. Nur lesen.
     */
    private static final List<String[]> FESTE = List.of(
            new String[] {"dev01://status", "Serverzustand", "application/json"},
            new String[] {"dev01://lagebild", "Lagebild mit Ampeln und nächsten Schritten", "application/json"},
            new String[] {"dev01://ereignisse", "Letzte Ereignisse", "application/json"},
            new String[] {"dev01://bericht", "Tagesbericht heute", "text/markdown"},
            new String[] {"dev01://wochenbilanz", "Wochenbilanz", "text/markdown"},
            new String[] {"dev01://leistung", "Leistung aus Sicht des Plugins", "application/json"},
            new String[] {"dev01://baumeister", "Baumeister und Vera", "application/json"});

    /**
     * Ressourcen-Vorlagen (2026-12-16): Spielerprofile, Tagesberichte, Absturzberichte und Journale gibt es zu viele
     * oder sie entstehen laufend – als Liste wären sie unhandlich, als Vorlage mit Ergänzung (completion/complete)
     * findet der Client sie trotzdem. Jede Adresse geht durch dieselben Prüfungen wie die Werkzeuge.
     */
    private static final List<String[]> VORLAGEN = List.of(
            new String[] {"notiz://{projekt}/{name}", "Notiz", "Notiz im Projektgedächtnis", "text/markdown"},
            new String[] {"spieler://{name}", "Spielerprofil", "Profil eines Spielers aus dem Spielerbuch",
                "application/json"},
            new String[] {"bericht://{datum}", "Tagesbericht", "Tagesbericht eines Tages (JJJJ-MM-TT)", "text/markdown"},
            new String[] {"absturz://{name}", "Absturzbericht", "Absturzbericht des Minecraft-Servers", "text/plain"},
            new String[] {"journal://{dienst}", "Journal", "Letzte 200 Zeilen eines Dienstes", "application/json"});

    private List<Object> resources() throws RpcError {
        List<Object> out = new ArrayList<>();
        for (String[] f : FESTE) {
            out.add(Map.of("uri", f[0], "name", f[1], "mimeType", f[2]));
        }
        if (shop != null) {
            try {
                for (Map<String, Object> n : shop.werkstatt().noteList()) {
                    String uri = "notiz://" + n.get("projekt") + "/" + java.net.URLEncoder.encode(
                            String.valueOf(n.get("name")), java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20");
                    out.add(Map.of("uri", uri, "name", n.get("projekt") + "/" + n.get("name"), "mimeType",
                            "text/markdown", "description", "Notiz im Projektgedächtnis"));
                }
            } catch (IOException e) {
                throw new RpcError(-32603, "Notizen nicht lesbar.");
            }
        }
        return out;
    }

    private static String decode(String s) {
        return java.net.URLDecoder.decode(s, java.nio.charset.StandardCharsets.UTF_8);
    }

    private Object readResource(Json.Obj req) throws RpcError {
        String uri = req.get("params") instanceof Json.Obj p && p.get("uri") instanceof Json.Str u ? u.value() : "";
        if (uri.length() > 400) {
            throw new RpcError(-32602, "Adresse zu lang.");
        }
        try {
            String text;
            String mime = "application/json";
            if (uri.equals("dev01://status")) {
                text = Json.write(dash.overview());
            } else if (uri.equals("dev01://lagebild")) {
                text = Json.write(lagebild());
            } else if (uri.equals("dev01://ereignisse")) {
                text = Json.write(ls().ereignisse.since(0, 100));
            } else if (uri.equals("dev01://bericht")) {
                text = ls().bericht(java.time.LocalDate.now());
                mime = "text/markdown";
            } else if (uri.equals("dev01://wochenbilanz")) {
                text = Wochenbilanz.markdown(ls().wochenbilanz(), java.time.ZoneId.systemDefault());
                mime = "text/markdown";
            } else if (uri.equals("dev01://leistung")) {
                text = Json.write(dash.leistung().status());
            } else if (uri.equals("dev01://baumeister")) {
                text = Json.write(dash.baumeister().status());
            } else if (uri.startsWith("notiz://") && uri.indexOf('/', 8) > 8) {
                int slash = uri.indexOf('/', 8);
                text = shop().werkstatt().readNote(uri.substring(8, slash), decode(uri.substring(slash + 1)));
                mime = "text/markdown";
            } else if (uri.startsWith("spieler://")) {
                text = Json.write(ls().buch.detail(uuidVon(decode(uri.substring(10)))));
            } else if (uri.startsWith("bericht://")) {
                text = ls().bericht(datum(decode(uri.substring(10))));
                mime = "text/markdown";
            } else if (uri.startsWith("absturz://")) {
                text = dash.fehlerbild().report(decode(uri.substring(10)));
                mime = "text/plain";
            } else if (uri.startsWith("journal://")) {
                text = Json.write(dash.journal(decode(uri.substring(10)), 200));
            } else {
                throw new RpcError(-32002, "Ressource unbekannt: " + uri);
            }
            return Map.of("contents", List.of(Map.of("uri", uri, "mimeType", mime, "text", text)));
        } catch (Dashboard.UserError | IOException | IllegalArgumentException e) {
            // IllegalArgumentException: kaputte %-Folge in der Adresse (URLDecoder).
            throw new RpcError(-32002, e.getMessage() == null ? "Ressource nicht lesbar." : e.getMessage());
        } catch (RuntimeException e) {
            LOG.warning("dashboard | mcp_ressource_fehler | grund=" + e);
            throw new RpcError(-32603, "Interner Fehler: " + e.getClass().getSimpleName());
        }
    }

    /** Prompt mit Argumenten [name, beschreibung, pflicht ja/nein]. */
    record Prompt(String name, String description, List<String[]> args) {
        Map<String, Object> describe() {
            List<Object> a = new ArrayList<>();
            for (String[] x : args) {
                a.add(Map.of("name", x[0], "description", x[1], "required", "ja".equals(x[2])));
            }
            return Map.of("name", name, "description", description, "arguments", a);
        }
    }

    private static final List<Prompt> PROMPTS = List.of(
            new Prompt("server_ueberblick", "Kurzer Lagebericht zu dev01 und dem Minecraft-Server.", List.of()),
            new Prompt("fehler_analysieren", "Fehler und Lags der letzten Tage aus den Logs auswerten.",
                    List.<String[]>of(new String[] {"tage", "Tage zurück (1–30, Vorgabe 7)", "nein"})),
            new Prompt("release_vorbereiten", "Release eines Projekts vorbereiten (Notizen, Aufgaben, Ablage).",
                    List.<String[]>of(new String[] {"projekt", "Projekt, Vorgabe streamwizard", "nein"})),
            new Prompt("spieler_pruefen", "Einen Spieler auf Grief prüfen: Profil, Spur, Einstufung, Ereignisse.",
                    List.<String[]>of(new String[] {"spieler", "Spielername", "ja"})),
            new Prompt("leistung_analysieren", "Lag-Ursachen finden und konkrete Abhilfe vorschlagen.", List.of()),
            new Prompt("neustart_planen", "Die ruhigste Zeit für den täglichen Neustart finden und einrichten.",
                    List.of()),
            new Prompt("woche_zusammenfassen", "Die Woche auf dev01 zusammenfassen und als Notiz ablegen.",
                    List.of()));

    /** Argument eines Prompts: gekürzt und ohne Steuerzeichen, damit es den Prompttext nicht zerlegt. */
    private static String promptArg(Json.Obj args, String name) {
        if (args == null || !(args.get(name) instanceof Json.Str s)) {
            return "";
        }
        String v = s.value().replaceAll("[\\p{Cntrl}„“\"]", " ").strip();
        return v.length() > 64 ? v.substring(0, 64) : v;
    }

    private Object prompt(Json.Obj req) throws RpcError {
        Json.Obj params = req.get("params") instanceof Json.Obj p ? p : null;
        String name = params != null && params.get("name") instanceof Json.Str s ? s.value() : "";
        Json.Obj args = params != null && params.get("arguments") instanceof Json.Obj a ? a : null;
        Prompt def = PROMPTS.stream().filter(p -> p.name().equals(name)).findFirst()
                .orElseThrow(() -> new RpcError(-32602, "Prompt unbekannt: " + name));
        for (String[] x : def.args()) {
            if ("ja".equals(x[2]) && promptArg(args, x[0]).isEmpty()) {
                throw new RpcError(-32602, "Argument fehlt: " + x[0]);
            }
        }
        String projekt = promptArg(args, "projekt").isEmpty() ? "streamwizard" : promptArg(args, "projekt");
        String tage = promptArg(args, "tage").matches("\\d{1,2}") ? promptArg(args, "tage") : "7";
        String text = switch (name) {
            case "server_ueberblick" -> "Gib mir einen kurzen Lagebericht zu dev01: Rufe zuerst lagebild auf, dann "
                    + "verlauf (1440 Minuten) und die Werkzeuge, die lagebild unter weiter_mit nennt. Nenne "
                    + "Auffälligkeiten (Lags, Fehler, Platte, RAM, ausgefallene Dienste, ausstehende Updates mit "
                    + "pakete_liste) und schlage konkrete nächste Schritte vor. Kurz, auf Deutsch.";
            case "fehler_analysieren" -> "Werte die Fehler der letzten " + tage + " Tage aus: log_fehlerbild (tage "
                    + Math.min(7, Integer.parseInt(tage)) + "), log_suchen nach \"Can't keep up\" (" + tage + " Tage), "
                    + "ereignisse mit art=fehler und absturzberichte. Fasse die Ursachen zusammen, gruppiert nach "
                    + "Plugin/Bereich, mit Häufigkeit und erstem/letztem Auftreten. Schlage Abhilfe vor. Muster, die "
                    + "harmlos sind, darf ich mit fehlerbild_quittieren ausblenden – frag vorher. Auf Deutsch.";
            case "release_vorbereiten" -> "Bereite ein Release von „" + projekt + "“ vor: Lies die Notizen des Projekts "
                    + "(notizen_liste, notiz_lesen), die offenen Aufgaben (aufgaben_liste) und die Ablage (ablage_liste). "
                    + "Erstelle eine Checkliste (Bau, Tests, Signatur, Changelog, Upload) und markiere, was fehlt. "
                    + "Schreibe die Checkliste als Notiz „Release-Checkliste“ (notiz_schreiben), wenn ich zustimme.";
            case "spieler_pruefen" -> "Prüfe den Spieler „" + promptArg(args, "spieler") + "“ auf Grief: "
                    + "spieler_profil, spieler_spur (24 Stunden), schutz_einstufung (vorher schutz_auswerten mit 24 "
                    + "Stunden, wenn die letzte Auswertung älter als eine Stunde ist) und ereignisse mit seinem Namen. "
                    + "Sag, ob es nach Grief aussieht, mit Begründung aus den Zahlen und Orten. Eingriffe "
                    + "(schutz_zuruecksetzen, spieler_aktion kick/ban) nur nach meiner ausdrücklichen Zustimmung.";  // umlaut-ok: MCP-Namen nur [a-z_]
            case "leistung_analysieren" -> "Finde die Ursache von Lags: lagebild, server_leistung (MSPT, Hotspots, "
                    + "Hinweise), verlauf (60 Minuten) und aktivitaet. Ordne Hotspots nach Objekten und sag, was dort "
                    + "steht. Schlage konkrete Schritte vor (gegenstaende_entfernen für einen Chunk, welt_vorgenerieren "  // umlaut-ok: MCP-Namen nur [a-z_]
                    + "in einer ruhigen Stunde, Spielregeln) – ausführen erst, wenn ich zustimme.";
            case "neustart_planen" -> "Finde die ruhigste Stunde für den täglichen Neustart: aktivitaet (Wochentag × "
                    + "Stunde) und wochenbilanz. Zeig die drei ruhigsten Stunden mit Spielern im Mittel. Lies mit "
                    + "automatik, was eingestellt ist. Schlage eine Uhrzeit und einen Vorlauf vor und richte sie mit "
                    + "automatik_setzen (neustart_an, neustart_zeit, neustart_vorlauf_s) erst nach meiner Zustimmung ein.";
            case "woche_zusammenfassen" -> "Fasse die Woche auf dev01 zusammen: wochenbilanz, ranglisten, alarmverlauf "
                    + "und mcp_protokoll (was Claude diese Woche getan hat). Höhepunkte, Probleme, wer am meisten "
                    + "gespielt hat, und was nächste Woche zu tun ist. Wenn ich zustimme, mit wochenbilanz_speichern "
                    + "und notiz_schreiben (Projekt dev01) ablegen.";
            default -> throw new RpcError(-32602, "Prompt unbekannt: " + name);
        };
        return Map.of("description", def.description(), "messages", List.of(Map.of("role", "user", "content",
                Map.of("type", "text", "text", text))));
    }

    /**
     * Ergänzung (completion/complete, 2026-12-16): Vorschläge für Prompt-Argumente und Platzhalter der Vorlagen –
     * Spielernamen, Projekte, Notizen, Absturzberichte, Dienste, Tage. Ohne sie musste man Namen auswendig wissen
     * oder erst ein Werkzeug aufrufen. Beginnt mit dem Getippten (ohne Groß/Klein), höchstens 100. Eine Quelle, die
     * gerade nicht lesbar ist, liefert nichts statt eines Fehlers – Ergänzen ist Komfort.
     */
    private Object complete(Json.Obj req) throws RpcError {
        if (!(req.get("params") instanceof Json.Obj p) || !(p.get("ref") instanceof Json.Obj ref)
                || !(p.get("argument") instanceof Json.Obj arg) || !(arg.get("name") instanceof Json.Str an)) {
            throw new RpcError(-32602, "params.ref und params.argument.name fehlen");
        }
        String wert = arg.get("value") instanceof Json.Str v ? v.value() : "";
        String uri = ref.get("uri") instanceof Json.Str u ? u.value() : "";
        Json.Obj kontext = p.get("context") instanceof Json.Obj c && c.get("arguments") instanceof Json.Obj a ? a : null;
        List<String> alle;
        try {
            alle = switch (an.value()) {
                case "projekt" -> projekte();
                case "spieler" -> spielernamen();
                case "datum" -> {
                    List<String> d = new ArrayList<>();
                    java.time.LocalDate heute = java.time.LocalDate.now(clock);
                    for (int i = 0; i < 14; i++) {
                        d.add(heute.minusDays(i).toString());
                    }
                    yield d;
                }
                case "dienst" -> dienste();
                case "tage" -> List.of("1", "3", "7", "14", "30");
                case "name" -> uri.startsWith("notiz://") ? notizen(promptArg(kontext, "projekt"))
                        : uri.startsWith("spieler://") ? spielernamen()
                        : uri.startsWith("absturz://") ? dash.fehlerbild().reports().stream()
                                .map(r -> String.valueOf(r.get("name"))).toList()
                        : List.of();
                default -> List.of();
            };
        } catch (Dashboard.UserError | IOException | RuntimeException e) {
            alle = List.of();
        }
        return Map.of("completion", vorschläge(alle, wert));
    }

    /** Filtern und kappen; rein, testbar. */
    static Map<String, Object> vorschläge(List<String> alle, String wert) {
        String w = wert == null ? "" : wert.toLowerCase(java.util.Locale.ROOT);
        List<String> treffer = alle.stream().filter(x -> x.toLowerCase(java.util.Locale.ROOT).startsWith(w))
                .distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("values", treffer.size() > 100 ? treffer.subList(0, 100) : treffer);
        m.put("total", treffer.size());
        m.put("hasMore", treffer.size() > 100);
        return m;
    }

    private List<String> spielernamen() throws Dashboard.UserError {
        return ls().buch.all().stream().map(x -> String.valueOf(x.get("name"))).toList();
    }

    private List<String> projekte() throws Dashboard.UserError, IOException {
        List<String> out = new ArrayList<>();
        shop().werkstatt().noteList().forEach(n -> out.add(String.valueOf(n.get("projekt"))));
        shop().werkstatt().tasks(null).forEach(n -> out.add(String.valueOf(n.get("projekt"))));
        return out;
    }

    private List<String> notizen(String projekt) throws Dashboard.UserError, IOException {
        return shop().werkstatt().noteList().stream().filter(n -> projekt.isEmpty() || projekt.equals(n.get("projekt")))
                .map(n -> String.valueOf(n.get("name"))).toList();
    }

    private List<String> dienste() {
        List<String> out = new ArrayList<>();
        if (dash.overview().get("dienste") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> d && d.get("Id") instanceof String id) {
                    out.add(id);
                }
            }
        }
        return out;
    }

    static final class RpcError extends Exception {
        private static final long serialVersionUID = 1L;
        final int code;

        RpcError(int code, String message) {
            super(message, null, false, false);
            this.code = code;
        }
    }

    private Object call(Json.Obj req, int level, Ctx ctx) throws RpcError {
        if (!(req.get("params") instanceof Json.Obj p) || !(p.get("name") instanceof Json.Str n)) {
            throw new RpcError(-32602, "params.name fehlt");
        }
        Json.Obj args = p.get("arguments") instanceof Json.Obj a ? a : new Json.Obj(Map.of());
        Tool tool = tools.stream().filter(t -> t.name.equals(n.value())).findFirst()
                .orElseThrow(() -> new RpcError(-32602, "Werkzeug unbekannt: " + n.value()));
        if (tool.level > level) {
            throw new RpcError(-32602, "Werkzeug " + tool.name + " braucht den Umfang " + SCOPES.get(tool.level) + ".");
        }
        String stufe = SCOPES.get(tool.level);
        if (tool.level > 0 && !protokoll.schreibenErlaubt(ctx.who())) {
            // Werkzeugfehler statt JSON-RPC-Fehler: Claude liest den Text und wartet, statt den Zugang für kaputt zu
            // halten. Nicht ins Ereignisprotokoll – eine Schleife soll den Live-Feed nicht fluten.
            protokoll.merke(ctx.who(), tool.name, stufe, 0, false, "gebremst");
            LOG.warning("dashboard | mcp_gebremst | zugang=" + ctx.who() + " werkzeug=" + tool.name);
            return fehler("Gebremst: höchstens " + McpProtokoll.SCHREIBEN_JE_MINUTE + " schreibende Aufrufe je Minute "
                    + "und Zugang – in " + protokoll.wartenS(ctx.who()) + " s wieder.");
        }
        LOG.info("dashboard | mcp_werkzeug | zugang=" + ctx.who() + " werkzeug=" + tool.name);
        Leitstand l = leitstand;
        if (l != null && tool.level > 0) {
            l.ereignisse.add("aktion", "MCP " + ctx.who() + ": " + tool.name, "aktion");
        }
        long t0 = System.nanoTime();
        // Schreibende Aufrufe zusätzlich ins Logbuch (2026-12-16): Das Aufrufprotokoll oben lebt nur im Speicher.
        Logbuch lb = tool.level > 0 ? logbuch : null;
        try {
            Object r = tool.handler.call(new Args(args), ctx);
            protokoll.merke(ctx.who(), tool.name, stufe, (System.nanoTime() - t0) / 1_000_000, true, null);
            if (lb != null) {
                lb.mcp(ctx.who(), tool.name, args, true, "", (System.nanoTime() - t0) / 1_000_000);
            }
            Object structured = r instanceof Map<?, ?> ? r : r instanceof List<?> ? Map.of("einträge", r)
                    : r instanceof Boolean || r instanceof Number ? Map.of("ergebnis", r) : null;
            String text = r instanceof String s ? s : Json.write(r instanceof Boolean || r instanceof Number
                    ? Map.of("ergebnis", r) : r);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("content", List.of(Map.of("type", "text", "text", text)));
            // structuredContent (MCP 2025-06-18): Der Client bekommt das Ergebnis als Objekt und muss den Text nicht
            // erneut parsen. Der Text bleibt daneben – ältere Clients lesen nur ihn.
            if (structured != null) {
                out.put("structuredContent", structured);
            }
            out.put("isError", false);
            return out;
        } catch (Dashboard.UserError | IOException e) {
            protokoll.merke(ctx.who(), tool.name, stufe, (System.nanoTime() - t0) / 1_000_000, false, e.getMessage());
            if (lb != null) {
                lb.mcp(ctx.who(), tool.name, args, false, e.getMessage(), (System.nanoTime() - t0) / 1_000_000);
            }
            return fehler(e.getMessage() == null ? "Fehler" : e.getMessage());
        } catch (RuntimeException e) {
            // Werkzeuggrenze: ein Fehler in einem Werkzeug darf den MCP-Zugang nicht abreißen.
            LOG.warning("dashboard | mcp_werkzeug_fehler | werkzeug=" + tool.name + " grund=" + e);
            String text = "Interner Fehler: " + e.getClass().getSimpleName();
            protokoll.merke(ctx.who(), tool.name, stufe, (System.nanoTime() - t0) / 1_000_000, false, text);
            if (lb != null) {
                lb.mcp(ctx.who(), tool.name, args, false, text, (System.nanoTime() - t0) / 1_000_000);
            }
            return fehler(text);
        }
    }

    private static Map<String, Object> fehler(String text) {
        return Map.of("content", List.of(Map.of("type", "text", "text", text)), "isError", true);
    }
}
