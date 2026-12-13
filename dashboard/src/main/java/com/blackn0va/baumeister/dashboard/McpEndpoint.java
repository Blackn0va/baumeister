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
 * JSON-RPC 2.0: initialize, notifications/initialized, ping, tools/list, tools/call. Antwort immer application/json.
 * Threads: zustandslos bis auf die Netzbremse (Netzwerk). Fehler: JSON-RPC-Fehler (Protokoll, Umfang) oder
 * Werkzeugfehler mit isError=true (fachlich).
 */
final class McpEndpoint {

    static final String PROTOCOL = "2025-06-18";
    static final List<String> SCOPES = List.of("lesen", "verwalten", "voll");
    private static final Logger LOG = Logger.getLogger("dashboard");

    private final Dashboard dash;
    private final Workshop shop;
    private final Netzwerk netz = new Netzwerk(Clock.systemUTC());
    private volatile Leitstand leitstand;
    private volatile TestCenter tests;
    private volatile Automatik automatik;

    McpEndpoint(Dashboard dash) {
        this(dash, null);
    }

    McpEndpoint(Dashboard dash, Workshop shop) {
        this.dash = dash;
        this.shop = shop;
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

    // ---------------------------------------------------------------- Register

    /** Aufrufkontext: wer, von wo, eigene Adresse (für Links). */
    record Ctx(String who, String origin) {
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
                + "Fehler, Aktionen im Dashboard.", schema("anzahl?", "integer", "1–200, Vorgabe 50"), 0, 'L',
                (a, c) -> ls().ereignisse.since(0, (int) Math.max(1, Math.min(200, a.n("anzahl", 50))))));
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
                + "Todesursachen.", schema("name", "string", "Spielername"), 0, 'L', (a, c) -> {
                    String name = a.s("name");
                    for (Map<String, Object> p : ls().buch.all()) {
                        if (String.valueOf(p.get("name")).equalsIgnoreCase(name)) {
                            return ls().buch.detail((String) p.get("uuid"));
                        }
                    }
                    throw new Dashboard.UserError(404, "Spieler „" + name + "“ unbekannt.");
                }));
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
        t.add(new Tool("notizen_suchen", "Notizen durchsuchen", "Volltextsuche über alle Notizen.", schema("suche",
                "string", "mindestens 2 Zeichen"), 0, 'L', (a, c) -> shop().werkstatt().search(a.s("suche"))));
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
                "hoch, normal, niedrig"), 1, 'S', (a, c) -> shop().werkstatt().addTask(a.s("projekt"), a.s("titel"),
                a.s("text"), a.s("prio"))));
        t.add(new Tool("aufgabe_aendern", "Aufgabe ändern", "Status (offen, läuft, erledigt), Titel, Text oder Priorität"
                + " ändern.", schema("id", "integer", "Kennung", "status?", "string", "offen, läuft, erledigt", "titel?",
                "string", "Titel", "text?", "string", "Beschreibung", "prio?", "string", "hoch, normal, niedrig"), 1, 'S',
                (a, c) -> shop().werkstatt().updateTask(a.n("id", -1), a.s("status"), a.s("titel"), a.s("text"),
                        a.s("prio"))));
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
        return List.copyOf(t);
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
                            Map.of("listChanged", false), "prompts", Map.of("listChanged", false)));
                    r.put("serverInfo", Map.of("name", "baumeister-dashboard", "title", "dev01 – Server-Werkzeuge",
                            "version", "0.3.0"));
                    r.put("instructions", "Werkzeuge für den Server dev01 (Debian), den Minecraft-Server mit dem "
                            + "Baumeister-Plugin, das Projektgedächtnis (Notizen, Aufgaben, Ablage) für StreamWizard und "
                            + "andere Projekte, Netzprüfungen und KI. Stufe dieses Zugangs: " + SCOPES.get(level)
                            + ". Vor zerstörerischen Werkzeugen (destructiveHint) den Nutzer fragen. Gegen streamwizard.de"
                            + " sparsam prüfen (fail2ban).");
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
                case "tools/call" -> call(req, level, new Ctx(who, origin));
                case "resources/list" -> Map.of("resources", resources());
                case "resources/read" -> readResource(req);
                case "prompts/list" -> Map.of("prompts", PROMPTS.stream().map(p -> Map.of("name", p[0], "description",
                        p[1])).toList());
                case "prompts/get" -> prompt(req);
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

    // ---------------------------------------------------------------- Ressourcen und Prompts

    /**
     * Ressourcen (Wunsch 2026-12-06: das Projektgedächtnis direkt als Kontext in Claude): jede Notiz als
     * notiz://projekt/name, dazu dev01://status, dev01://ereignisse und dev01://bericht (heute). Nur lesen.
     */
    private List<Object> resources() throws RpcError {
        List<Object> out = new ArrayList<>();
        out.add(Map.of("uri", "dev01://status", "name", "Serverzustand", "mimeType", "application/json"));
        out.add(Map.of("uri", "dev01://ereignisse", "name", "Letzte Ereignisse", "mimeType", "application/json"));
        out.add(Map.of("uri", "dev01://bericht", "name", "Tagesbericht heute", "mimeType", "text/markdown"));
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

    private Object readResource(Json.Obj req) throws RpcError {
        String uri = req.get("params") instanceof Json.Obj p && p.get("uri") instanceof Json.Str u ? u.value() : "";
        try {
            String text;
            String mime = "application/json";
            if (uri.equals("dev01://status")) {
                text = Json.write(dash.overview());
            } else if (uri.equals("dev01://ereignisse")) {
                text = Json.write(ls().ereignisse.since(0, 100));
            } else if (uri.equals("dev01://bericht")) {
                text = ls().bericht(java.time.LocalDate.now());
                mime = "text/markdown";
            } else if (uri.startsWith("notiz://") && uri.indexOf('/', 8) > 8) {
                int slash = uri.indexOf('/', 8);
                String projekt = uri.substring(8, slash);
                String name = java.net.URLDecoder.decode(uri.substring(slash + 1), java.nio.charset.StandardCharsets.UTF_8);
                text = shop().werkstatt().readNote(projekt, name);
                mime = "text/markdown";
            } else {
                throw new RpcError(-32002, "Ressource unbekannt: " + uri);
            }
            return Map.of("contents", List.of(Map.of("uri", uri, "mimeType", mime, "text", text)));
        } catch (Dashboard.UserError | IOException e) {
            throw new RpcError(-32002, e.getMessage());
        }
    }

    private static final List<String[]> PROMPTS = List.of(
            new String[] {"server_ueberblick", "Kurzer Lagebericht zu dev01 und dem Minecraft-Server."},
            new String[] {"fehler_analysieren", "Fehler und Lags der letzten Tage aus den Logs auswerten."},
            new String[] {"release_vorbereiten", "Release eines Projekts vorbereiten (Notizen, Aufgaben, Ablage)."});

    private Object prompt(Json.Obj req) throws RpcError {
        String name = req.get("params") instanceof Json.Obj p && p.get("name") instanceof Json.Str s ? s.value() : "";
        String projekt = req.get("params") instanceof Json.Obj p && p.get("arguments") instanceof Json.Obj a
                && a.get("projekt") instanceof Json.Str s ? s.value() : "streamwizard";
        String text = switch (name) {
            case "server_ueberblick" -> "Gib mir einen kurzen Lagebericht zu dev01: Nutze server_status, ereignisse und "
                    + "verlauf (1440 Minuten). Nenne Auffälligkeiten (Lags, Fehler, Platte, RAM, ausgefallene Dienste, "
                    + "ausstehende Updates) und schlage konkrete nächste Schritte vor. Kurz, auf Deutsch.";
            case "fehler_analysieren" -> "Suche mit log_suchen nach \"ERROR\" und \"Can't keep up\" (7 Tage) und mit "
                    + "ereignisse nach Fehlern. Fasse die Ursachen zusammen, gruppiert nach Plugin/Bereich, mit Häufigkeit "
                    + "und erstem/letztem Auftreten. Schlage Abhilfe vor. Auf Deutsch.";
            case "release_vorbereiten" -> "Bereite ein Release von „" + projekt + "“ vor: Lies die Notizen des Projekts "
                    + "(notizen_liste, notiz_lesen), die offenen Aufgaben (aufgaben_liste) und die Ablage (ablage_liste). "
                    + "Erstelle eine Checkliste (Bau, Tests, Signatur, Changelog, Upload) und markiere, was fehlt. "
                    + "Schreibe die Checkliste als Notiz „Release-Checkliste“ (notiz_schreiben), wenn ich zustimme.";
            default -> throw new RpcError(-32602, "Prompt unbekannt: " + name);
        };
        return Map.of("description", name, "messages", List.of(Map.of("role", "user", "content",
                Map.of("type", "text", "text", text))));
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
        LOG.info("dashboard | mcp_werkzeug | zugang=" + ctx.who() + " werkzeug=" + tool.name);
        Leitstand l = leitstand;
        if (l != null && tool.level > 0) {
            l.ereignisse.add("aktion", "MCP " + ctx.who() + ": " + tool.name, "aktion");
        }
        try {
            Object r = tool.handler.call(new Args(args), ctx);
            String text = r instanceof String s ? s : Json.write(r instanceof Boolean || r instanceof Number
                    ? Map.of("ergebnis", r) : r);
            return Map.of("content", List.of(Map.of("type", "text", "text", text)), "isError", false);
        } catch (Dashboard.UserError | IOException e) {
            return Map.of("content", List.of(Map.of("type", "text", "text", e.getMessage() == null ? "Fehler"
                    : e.getMessage())), "isError", true);
        } catch (RuntimeException e) {
            // Werkzeuggrenze: ein Fehler in einem Werkzeug darf den MCP-Zugang nicht abreißen.
            LOG.warning("dashboard | mcp_werkzeug_fehler | werkzeug=" + tool.name + " grund=" + e);
            return Map.of("content", List.of(Map.of("type", "text", "text", "Interner Fehler: "
                    + e.getClass().getSimpleName())), "isError", true);
        }
    }
}
