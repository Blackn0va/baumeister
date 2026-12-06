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

    McpEndpoint(Dashboard dash) {
        this.dash = dash;
    }

    private record Tool(String name, String description, Map<String, Object> schema, boolean admin) {
    }

    private static Map<String, Object> schema(Object... props) {
        Map<String, Object> p = new LinkedHashMap<>();
        List<Object> required = new ArrayList<>();
        for (int i = 0; i < props.length; i += 3) {
            p.put((String) props[i], Map.of("type", props[i + 1], "description", props[i + 2]));
            required.add(props[i]);
        }
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("type", "object");
        s.put("properties", p);
        s.put("required", required);
        s.put("additionalProperties", false);
        return s;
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
                    schema("text", "string", "Text, höchstens 200 Zeichen"), true));

    /** Eine JSON-RPC-Nachricht beantworten; null = keine Antwort (Benachrichtigung). */
    Map<String, Object> handle(Json.Obj req, String scope, String who) {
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
                case "tools/call" -> call(req, scope, who);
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

    private Object call(Json.Obj req, String scope, String who) throws RpcError {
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
                default -> throw new RpcError(-32602, "Werkzeug unbekannt");
            };
            return Map.of("content", List.of(Map.of("type", "text", "text", text)), "isError", false);
        } catch (Dashboard.UserError | IOException e) {
            return Map.of("content", List.of(Map.of("type", "text", "text", e.getMessage() == null ? "Fehler"
                    : e.getMessage())), "isError", true);
        }
    }
}
