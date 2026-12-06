package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * MCP-Server des Dashboards (Model Context Protocol, „Streamable HTTP“ ohne Ereignisstrom): Claude Code oder eine
 * andere KI-Anwendung im Heimnetz kann damit den Server abfragen und – mit Umfang „verwalten“ – Befehle geben.
 *
 * Zugang nur mit einem Zeichen aus „Konto → MCP-Zugänge“ (Authorization: Bearer). Zwei Umfänge:
 * - lesen: Status, Spieler, Knoten, Dienste, Ende des Server-Logs
 * - verwalten: zusätzlich Konsolenbefehl (RCON) und Nachricht an alle
 * Neustarts, Pakete und Einstellungen gibt es über MCP bewusst NICHT: Eine KI, die ein Werkzeug falsch versteht,
 * soll den Server nicht abschalten können. Das bleibt der Seite mit Bestätigung vorbehalten.
 *
 * JSON-RPC 2.0: initialize, notifications/initialized, ping, tools/list, tools/call. Antwort immer als
 * application/json (kein SSE). Threads: zustandslos. Fehler: als JSON-RPC-Fehler oder Werkzeugfehler (isError).
 */
final class McpEndpoint {

    static final String PROTOCOL = "2025-06-18";
    private static final Logger LOG = Logger.getLogger("dashboard");

    private final Dashboard dash;
    private final Workshop shop;
    private volatile Leitstand leitstand;

    McpEndpoint(Dashboard dash) {
        this(dash, null);
    }

    McpEndpoint(Dashboard dash, Workshop shop) {
        this.dash = dash;
        this.shop = shop;
    }

    private record Tool(String name, String description, Map<String, Object> schema, boolean admin) {
    }

    private static Map<String, Object> schema(Object... props) {
        Map<String, Object> p = new LinkedHashMap<>();
        List<Object> required = new ArrayList<>();
        for (int i = 0; i < props.length; i += 3) {
            // Name mit „?“ am Ende = optional.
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

    void leitstand(Leitstand l) {
        this.leitstand = l;
    }

    private Workshop shop() throws Dashboard.UserError {
        if (shop == null) {
            throw new Dashboard.UserError(503, "Werkstatt nicht geladen.");
        }
        return shop;
    }

    private static final List<Tool> TOOLS = List.of(
            new Tool("server_status", "Zustand des Servers: CPU, RAM, Platten, Minecraft (Spieler, TPS), Dienste.",
                    schema(), false),
            new Tool("knoten", "Rechenknoten und eigene Rechner am Relay: verbunden, freigegeben, Statistik, Summe.",
                    schema(), false),
            new Tool("server_log", "Die letzten Zeilen aus logs/latest.log des Minecraft-Servers.",
                    schema("zeilen", "integer", "Anzahl Zeilen (10–400)"), false),
            new Tool("konsole", "Befehl in der Minecraft-Konsole über RCON ausführen (ohne /). Nur Umfang verwalten.",
                    schema("befehl", "string", "Konsolenbefehl, z. B. list oder say Hallo"), true),
            new Tool("nachricht", "Nachricht an alle Spieler im Chat. Nur Umfang verwalten.",
                    schema("text", "string", "Text, höchstens 200 Zeichen"), true),
            // ------------------------------------------------ Werkstatt (2026-12-06): Projektgedächtnis, Aufgaben,
            // Ablage für Builds, Erreichbarkeit, KI. Namen nur ASCII, so verlangt es MCP für Werkzeugnamen.
            new Tool("notizen_liste", "Alle Notizen im Projektgedächtnis auf dev01 (Projekt, Name, Größe, Stand).",
                    schema(), false),
            new Tool("notiz_lesen", "Eine Notiz lesen (Markdown).", schema("projekt", "string",
                    "Projekt, z. B. streamwizard", "name", "string", "Name der Notiz"), false),
            new Tool("notizen_suchen", "Volltextsuche über alle Notizen.", schema("suche", "string",
                    "Suchbegriff (mindestens 2 Zeichen)"), false),
            new Tool("notiz_schreiben", "Notiz anlegen, ersetzen oder ergänzen. Die alte Fassung bleibt als Sicherung."
                    + " Nur Umfang verwalten.", schema("projekt", "string", "Projekt (a-z, 0-9, -)", "name", "string",
                    "Name der Notiz", "text", "string", "Inhalt (Markdown)", "anhaengen?", "boolean",
                    "true = unten anfügen statt ersetzen"), true),
            new Tool("aufgaben_liste", "Aufgaben (offen, läuft, erledigt), optional nur eines Projekts.",
                    schema("projekt?", "string", "Projekt"), false),
            new Tool("aufgabe_anlegen", "Neue Aufgabe. Nur Umfang verwalten.", schema("projekt", "string", "Projekt",
                    "titel", "string", "Kurzer Titel", "text?", "string", "Beschreibung", "prio?", "string",
                    "hoch, normal oder niedrig"), true),
            new Tool("aufgabe_aendern", "Aufgabe ändern, z. B. status erledigt. Nur Umfang verwalten.",
                    schema("id", "integer", "Kennung der Aufgabe", "status?", "string", "offen, läuft, erledigt",
                            "titel?", "string", "neuer Titel", "text?", "string", "neue Beschreibung", "prio?",
                            "string", "hoch, normal, niedrig"), true),
            new Tool("ablage_liste", "Dateien in der Ablage (Builds, Releases) mit Version und SHA-256.",
                    schema(), false),
            new Tool("ablage_hochladen", "Upload in die Ablage vorbereiten: liefert einen curl-Befehl (15 min gültig,"
                    + " einmal), mit dem die Datei hochgeladen wird. Nur Umfang verwalten.", schema("projekt",
                    "string", "Projekt", "name", "string", "Dateiname ohne Pfad", "version?", "string", "Version",
                    "notiz?", "string", "Notiz zur Datei"), true),
            new Tool("ablage_link", "Download-Link für eine Datei der Ablage (1 h gültig).", schema("id", "string",
                    "Kennung aus ablage_liste"), false),
            new Tool("ereignisse", "Letzte Ereignisse des Servers: Betreten, Verlassen, Chat, Start/Stopp, Fehler,"
                    + " Aktionen im Dashboard.", schema("anzahl?", "integer", "wie viele (1-200, Vorgabe 50)"), false),
            new Tool("spielerbuch", "Alle Spieler, die je auf dem Server waren: Spielzeit, zuletzt online, Tode, Kills,"
                    + " Strecke, Abbau, Fortschritte, OP/Whitelist/Bann. Nach Spielzeit sortiert.", schema(), false),
            new Tool("spieler_positionen", "Wer ist online und wo (Welt, x, y, z).", schema(), false),
            new Tool("erreichbarkeit", "Erreichbarkeit der vom Admin eingetragenen Dienste (Status, ms, TLS-Tage).",
                    schema(), false),
            new Tool("ki_lokal", "Frage an die eigenen Rechner (lokales Modell über das Relay) – kostet nichts, gut"
                    + " für einfache Zusammenfassungen und Entwürfe.", schema("frage", "string", "Frage"), false),
            new Tool("ki_claude", "Frage an die Claude API über die Anbindung auf dev01 (Monatsbudget). Nur Umfang"
                    + " verwalten.", schema("frage", "string", "Frage", "modell?", "string",
                    "claude-opus-5-5, claude-sonnet-5-5 oder claude-haiku-5-5"), true));

    /** Eine JSON-RPC-Nachricht beantworten; null = keine Antwort (Benachrichtigung). */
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
        try {
            Object result = switch (method) {
                case "initialize" -> {
                    String asked = req.get("params") instanceof Json.Obj p && p.get("protocolVersion")
                            instanceof Json.Str v ? v.value() : PROTOCOL;
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("protocolVersion", asked.compareTo("2025-03-26") >= 0 ? asked : PROTOCOL);
                    r.put("capabilities", Map.of("tools", Map.of("listChanged", false)));
                    r.put("serverInfo", Map.of("name", "baumeister-dashboard", "version", "0.2.0"));
                    r.put("instructions", "Server-Dashboard eines Minecraft-Servers. Umfang dieses Zugangs: " + scope
                            + ".");
                    yield r;
                }
                case "ping" -> Map.of();
                case "tools/list" -> {
                    List<Object> list = new ArrayList<>();
                    for (Tool t : TOOLS) {
                        if (!t.admin || scope.equals("verwalten")) {
                            list.add(Map.of("name", t.name, "description", t.description, "inputSchema", t.schema));
                        }
                    }
                    yield Map.of("tools", list);
                }
                case "tools/call" -> call(req, scope, who, origin);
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

    static final class RpcError extends Exception {
        private static final long serialVersionUID = 1L;
        final int code;

        RpcError(int code, String message) {
            super(message, null, false, false);
            this.code = code;
        }
    }

    private static String s(Json.Obj o, String k) {
        return o.get(k) instanceof Json.Str v ? v.value() : null;
    }

    private Object call(Json.Obj req, String scope, String who, String origin) throws RpcError {
        if (!(req.get("params") instanceof Json.Obj p) || !(p.get("name") instanceof Json.Str n)) {
            throw new RpcError(-32602, "params.name fehlt");
        }
        Json.Obj args = p.get("arguments") instanceof Json.Obj a ? a : new Json.Obj(Map.of());
        Tool tool = TOOLS.stream().filter(t -> t.name.equals(n.value())).findFirst()
                .orElseThrow(() -> new RpcError(-32602, "Werkzeug unbekannt: " + n.value()));
        if (tool.admin && !scope.equals("verwalten")) {
            throw new RpcError(-32602, "Werkzeug " + tool.name + " braucht den Umfang verwalten.");
        }
        LOG.info("dashboard | mcp_werkzeug | zugang=" + who + " werkzeug=" + tool.name);
        try {
            String text = switch (tool.name) {
                case "server_status" -> Json.write(dash.overview());
                case "knoten" -> Json.write(dash.plugin().nodes());
                case "server_log" -> {
                    int lines = args.get("zeilen") instanceof Json.Num num ? (int) Math.max(10, Math.min(400,
                            num.exactLong().orElse(100))) : 100;
                    @SuppressWarnings("unchecked")
                    List<String> all = (List<String>) dash.log(-1).get("zeilen");
                    yield String.join("\n", all.subList(Math.max(0, all.size() - lines), all.size()));
                }
                case "konsole" -> dash.console(args.get("befehl") instanceof Json.Str s ? s.value() : "",
                        "mcp:" + who);
                case "nachricht" -> dash.broadcast(args.get("text") instanceof Json.Str s ? s.value() : "",
                        "mcp:" + who);
                case "notizen_liste" -> Json.write(shop().werkstatt().noteList());
                case "notiz_lesen" -> shop().werkstatt().readNote(s(args, "projekt"), s(args, "name"));
                case "notizen_suchen" -> Json.write(shop().werkstatt().search(s(args, "suche")));
                case "notiz_schreiben" -> Json.write(shop().werkstatt().writeNote(s(args, "projekt"), s(args, "name"),
                        s(args, "text"), args.get("anhaengen") instanceof Json.Bool b && b.value()));
                case "aufgaben_liste" -> Json.write(shop().werkstatt().tasks(s(args, "projekt")));
                case "aufgabe_anlegen" -> Json.write(shop().werkstatt().addTask(s(args, "projekt"), s(args, "titel"),
                        s(args, "text"), s(args, "prio")));
                case "aufgabe_aendern" -> {
                    long id = args.get("id") instanceof Json.Num num ? num.exactLong().orElse(-1) : -1;
                    yield Json.write(shop().werkstatt().updateTask(id, s(args, "status"), s(args, "titel"),
                            s(args, "text"), s(args, "prio")));
                }
                case "ablage_liste" -> Json.write(shop().ablage().list());
                case "ablage_hochladen" -> {
                    String token = shop().ablage().prepare(s(args, "projekt"), s(args, "name"), s(args, "version"),
                            s(args, "notiz"));
                    yield "Hochladen (15 min, einmal; -k wegen des eigenen Zertifikats):\ncurl -k -T \""
                            + s(args, "name") + "\" " + origin + "/ablage/hochladen/" + token;
                }
                case "ablage_link" -> origin + "/ablage/datei/" + shop().ablage().downloadToken(s(args, "id"));
                case "erreichbarkeit" -> Json.write(shop().erreichbarkeit().status());
                case "ereignisse" -> {
                    Leitstand l = leitstand;
                    if (l == null) {
                        throw new Dashboard.UserError(503, "Leitstand nicht geladen.");
                    }
                    int anzahl = args.get("anzahl") instanceof Json.Num num ? (int) Math.max(1, Math.min(200,
                            num.exactLong().orElse(50))) : 50;
                    yield Json.write(l.ereignisse.since(0, anzahl));
                }
                case "spielerbuch" -> {
                    Leitstand l = leitstand;
                    if (l == null) {
                        throw new Dashboard.UserError(503, "Leitstand nicht geladen.");
                    }
                    yield Json.write(l.buch.all());
                }
                case "spieler_positionen" -> {
                    Leitstand l = leitstand;
                    if (l == null) {
                        throw new Dashboard.UserError(503, "Leitstand nicht geladen.");
                    }
                    yield Json.write(l.positions());
                }
                case "ki_lokal" -> String.valueOf(dash.ki().askNodes(List.of(new KiLink.Turn("user",
                        s(args, "frage") == null ? "" : s(args, "frage"))), "mcp:" + who).get("text"));
                case "ki_claude" -> String.valueOf(dash.ki().askClaude(s(args, "modell"), "medium",
                        List.of(new KiLink.Turn("user", s(args, "frage") == null ? "" : s(args, "frage"))),
                        "mcp:" + who).get("text"));
                default -> throw new RpcError(-32602, "Werkzeug unbekannt");
            };
            return Map.of("content", List.of(Map.of("type", "text", "text", text)), "isError", false);
        } catch (Dashboard.UserError | IOException e) {
            return Map.of("content", List.of(Map.of("type", "text", "text", e.getMessage() == null ? "Fehler"
                    : e.getMessage())), "isError", true);
        }
    }
}
