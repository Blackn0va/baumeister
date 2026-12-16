package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * KI für den Admin: entweder die Claude API (über den Dienst claude-anbindung auf 127.0.0.1, der Schlüssel und
 * Monatsbudget hält) oder die eigenen Rechner (über das Relay auf 127.0.0.1:18080, wie das Plugin – OpenAI-kompatibel).
 *
 * Bewusst nicht hier: der API-Schlüssel. Das Dashboard kennt nur das Zugangszeichen zum Anbindungsdienst. Neu setzen
 * kann der Admin den Schlüssel über den Helfer („claude schluessel &lt;bytes&gt;“, umlaut-ok: Helfer-Protokoll nur ASCII); zurück kommt er nie.
 * Anfragen an die eigenen Rechner tragen KEIN „X-Baumeister-Knoten: offen“: Fragen des Admins gehören nicht auf die
 * PCs von Mitspielern (Kanal v1, Knotenregel).
 *
 * Threads: beliebig (HttpClient ist threadsicher). Fehler: Dashboard.UserError mit deutschem Text.
 */
final class KiLink {

    static final int MAX_TURNS = 40;
    static final int MAX_CHARS = 200_000;
    private static final Logger LOG = Logger.getLogger("dashboard");

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1).build();
    private final String claudeUrl;
    private final String claudeToken;
    private final String relayUrl;

    KiLink(String claudeUrl, String claudeToken, String relayUrl) {
        this.claudeUrl = claudeUrl;
        this.claudeToken = claudeToken;
        this.relayUrl = relayUrl;
    }

    boolean claudeConfigured() {
        return claudeToken != null && !claudeToken.isEmpty();
    }

    Map<String, Object> claudeStatus() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("eingerichtet", claudeConfigured());
        if (!claudeConfigured()) {
            return m;
        }
        try {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(claudeUrl + "/v1/stand"))
                    .header("Authorization", "Bearer " + claudeToken).timeout(Duration.ofSeconds(5)).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            m.put("erreichbar", r.statusCode() == 200);
            if (r.statusCode() == 200) {
                try {
                    m.put("stand", plain(Json.parse(r.body(), 6)));
                } catch (Json.JsonException e) {
                    m.put("grund", "Stand der Anbindung unlesbar.");
                }
            }
        } catch (IOException e) {
            m.put("erreichbar", false);
            m.put("grund", "Anbindung nicht erreichbar: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            m.put("erreichbar", false);
        }
        return m;
    }

    record Turn(String role, String text) {
    }

    /**
     * Ausbau per Cloud-Agent (2026-12-13): Läufe abfragen, starten, anhalten – alles bei der Claude-Anbindung, die
     * den API-Schlüssel und das GitHub-Zeichen hält. Das Dashboard prüft vorher selbst (Länge, Obergrenze), die
     * Anbindung prüft noch einmal; ihre Fehlercodes (400, 402 Budget, 409 läuft schon, 503 aus) kommen durch.
     */
    Map<String, Object> ausbau() throws Dashboard.UserError {
        return ausbauCall("/v1/ausbau", null);
    }

    /**
     * Modelle und Denkaufwand für den Ausbau (2026-12-16). Gegenstück: Ausbau.MODELLE/AUFWAND in der Claude-Anbindung –
     * synchron halten. Die Anbindung prüft noch einmal; hier fällt Unbekanntes schon vor dem Aufruf heraus.
     */
    static final java.util.List<String> AUSBAU_MODELLE = java.util.List.of("claude-fable-5-2", "claude-opus-5-5",
            "claude-sonnet-5-5");
    static final java.util.List<String> AUSBAU_AUFWAND = java.util.List.of("high", "xhigh", "max");

    Map<String, Object> ausbauStart(String wish, String usd, String by) throws Dashboard.UserError {
        return ausbauStart(wish, usd, null, null, by);
    }

    /** Leeres Modell oder leerer Aufwand = Vorgabe der Anbindung (Opus 5.5, high). */
    Map<String, Object> ausbauStart(String wish, String usd, String model, String effort, String by)
            throws Dashboard.UserError {
        String m = model == null ? "" : model;
        String e = effort == null ? "" : effort;
        if (!m.isEmpty() && !AUSBAU_MODELLE.contains(m)) {
            throw new Dashboard.UserError(400, "Unbekanntes Modell.");
        }
        if (!e.isEmpty() && !AUSBAU_AUFWAND.contains(e)) {
            throw new Dashboard.UserError(400, "Aufwand nur high, xhigh oder max.");
        }
        String w = wish == null ? "" : wish.strip();
        if (w.length() < 10 || w.length() > 4000) {
            throw new Dashboard.UserError(400, "Wunsch 10 bis 4000 Zeichen.");
        }
        long u;
        try {
            u = Long.parseLong(usd == null ? "" : usd.strip());
        } catch (NumberFormatException nfe) {
            throw new Dashboard.UserError(400, "Obergrenze als ganze Zahl (US-Dollar).");
        }
        if (u < 1 || u > 50) {
            throw new Dashboard.UserError(400, "Obergrenze 1 bis 50 US-Dollar.");
        }
        java.util.logging.Logger.getLogger("dashboard").info("dashboard | ausbau_start | von=" + by + " obergrenze_usd="
                + u + " modell=" + (m.isEmpty() ? "vorgabe" : m) + " aufwand=" + (e.isEmpty() ? "vorgabe" : e)
                + " zeichen=" + w.length());
        Map<String, Object> body = new java.util.LinkedHashMap<>(Map.of("wunsch", w, "obergrenze_usd", u));
        if (!m.isEmpty()) {
            body.put("modell", m);
        }
        if (!e.isEmpty()) {
            body.put("aufwand", e);
        }
        return ausbauCall("/v1/ausbau/start", Json.write(body));
    }

    Map<String, Object> ausbauStop(String id, String by) throws Dashboard.UserError {
        if (id == null || !id.matches("\\d{8}-\\d{6}")) {
            throw new Dashboard.UserError(400, "Ungültige Kennung.");
        }
        java.util.logging.Logger.getLogger("dashboard").info("dashboard | ausbau_stopp | von=" + by + " id=" + id);
        return ausbauCall("/v1/ausbau/stopp", Json.write(Map.of("id", id)));
    }

    /** Pull Request eines fertigen Laufs mergen (die Anbindung prüft: offen, eigener Zweig, mergebar, alles grün). */
    Map<String, Object> ausbauMergen(String id, String by) throws Dashboard.UserError {
        if (id == null || !id.matches("\\d{8}-\\d{6}")) {
            throw new Dashboard.UserError(400, "Ungültige Kennung.");
        }
        java.util.logging.Logger.getLogger("dashboard").warning("dashboard | ausbau_mergen | von=" + by + " id=" + id);
        return ausbauCall("/v1/ausbau/mergen", Json.write(Map.of("id", id)));
    }

    /** Neueste gebaute Fassung auf main (Einspielen nach dem Merge, 2026-12-13). */
    Map<String, Object> ausbauFassung() throws Dashboard.UserError {
        return ausbauCall("/v1/ausbau/fassung", null);
    }

    /** JAR des Artefakts holen (base64 und SHA-256); das Dashboard prüft danach selbst. */
    Map<String, Object> ausbauHolen(long artifactId) throws Dashboard.UserError {
        if (artifactId <= 0) {
            throw new Dashboard.UserError(400, "Ungültige Artefakt-Kennung.");
        }
        return ausbauCall("/v1/ausbau/holen", Json.write(Map.of("artefakt", artifactId)));
    }

    /** Dasselbe fürs Plugin (Workflow plugin.yml, seit 2026-12-13). */
    Map<String, Object> ausbauPluginFassung() throws Dashboard.UserError {
        return ausbauCall("/v1/ausbau/plugin/fassung", null);
    }

    Map<String, Object> ausbauPluginHolen(long artifactId) throws Dashboard.UserError {
        if (artifactId <= 0) {
            throw new Dashboard.UserError(400, "Ungültige Artefakt-Kennung.");
        }
        return ausbauCall("/v1/ausbau/plugin/holen", Json.write(Map.of("artefakt", artifactId)));
    }

    private Map<String, Object> ausbauCall(String path, String json) throws Dashboard.UserError {
        if (!claudeConfigured()) {
            throw new Dashboard.UserError(409, "Die Claude-Anbindung ist nicht eingerichtet.");
        }
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(claudeUrl + path)).timeout(Duration.ofSeconds(120))
                .header("Authorization", "Bearer " + claudeToken);
        b = json == null ? b.GET() : b.header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        HttpResponse<String> r;
        try {
            r = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new Dashboard.UserError(502, "Claude-Anbindung nicht erreichbar: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Dashboard.UserError(503, "Abgebrochen.");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            if (!(Json.parse(r.body(), 10) instanceof Json.Obj o)) {
                throw new Dashboard.UserError(502, "Antwort der Claude-Anbindung unlesbar.");
            }
            o.fields().forEach((k, v) -> m.put(k, plain(v)));
        } catch (Json.JsonException e) {
            throw new Dashboard.UserError(502, r.statusCode() == 404
                    ? "Die Claude-Anbindung kennt den Ausbau noch nicht (alte Fassung)." : "Antwort unlesbar.");
        }
        if (r.statusCode() != 200) {
            int code = java.util.List.of(400, 402, 404, 409, 503).contains(r.statusCode()) ? r.statusCode() : 502;
            throw new Dashboard.UserError(code, m.get("fehler") instanceof String s ? s : "Fehler " + r.statusCode());
        }
        return m;
    }

    /** Verlauf aus dem JSON der Seite: [{"rolle":"user|assistant","text":"…"}]. */
    static List<Turn> parseTurns(String json) throws Dashboard.UserError {
        List<Turn> out = new ArrayList<>();
        try {
            if (!(Json.parse(json == null ? "" : json, 6) instanceof Json.Arr arr)) {
                throw new Dashboard.UserError(400, "Verlauf muss eine Liste sein.");
            }
            long chars = 0;
            for (Json.Value v : arr.items()) {
                if (!(v instanceof Json.Obj o) || !(o.get("rolle") instanceof Json.Str r)
                        || !(o.get("text") instanceof Json.Str t)
                        || !(r.value().equals("user") || r.value().equals("assistant"))) {
                    throw new Dashboard.UserError(400, "Verlauf: je Eintrag rolle (user/assistant) und text.");
                }
                chars += t.value().length();
                out.add(new Turn(r.value(), t.value()));
            }
            if (out.isEmpty() || out.size() > MAX_TURNS || chars > MAX_CHARS
                    || !out.get(out.size() - 1).role().equals("user")) {
                throw new Dashboard.UserError(400, "Verlauf leer, zu lang oder ohne Frage am Ende.");
            }
        } catch (Json.JsonException e) {
            throw new Dashboard.UserError(400, "Verlauf ist kein gültiges JSON.");
        }
        return out;
    }

    Map<String, Object> askClaude(String model, String effort, List<Turn> turns, String by)
            throws Dashboard.UserError {
        if (!claudeConfigured()) {
            throw new Dashboard.UserError(409, "Die Claude-Anbindung ist nicht eingerichtet.");
        }
        List<Object> v = new ArrayList<>();
        for (Turn t : turns) {
            v.add(Map.of("rolle", t.role(), "text", t.text()));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("modell", model == null ? "" : model);
        body.put("aufwand", effort == null ? "medium" : effort);
        body.put("system", "Du hilfst dem Admin eines Minecraft-Servers (Paper, Plugin „Baumeister“) auf Deutsch. "
                + "Antworte knapp und konkret.");
        body.put("verlauf", v);
        LOG.info("dashboard | ki_frage | ziel=claude von=" + by + " modell=" + model);
        return post(claudeUrl + "/v1/frage", Json.write(body), true, Duration.ofMinutes(10));
    }

    Map<String, Object> askNodes(List<Turn> turns, String by) throws Dashboard.UserError {
        List<Object> msgs = new ArrayList<>();
        msgs.add(Map.of("role", "system", "content", "Du hilfst dem Admin eines Minecraft-Servers auf Deutsch. "
                + "Antworte knapp."));
        for (Turn t : turns) {
            msgs.add(Map.of("role", t.role(), "content", t.text()));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", "lokal");
        body.put("messages", msgs);
        body.put("max_tokens", 2000);
        body.put("temperature", 0.4);
        LOG.info("dashboard | ki_frage | ziel=eigene_rechner von=" + by);
        long t0 = System.nanoTime();
        Map<String, Object> raw = post(relayUrl + "/v1/chat/completions", Json.write(body), false,
                Duration.ofMinutes(5));
        String text = "";
        Object answer = raw.get("_roh");
        try {
            if (answer instanceof String s && Json.parse(s, 16) instanceof Json.Obj o
                    && o.get("choices") instanceof Json.Arr ch && !ch.items().isEmpty()
                    && ch.items().get(0) instanceof Json.Obj c0 && c0.get("message") instanceof Json.Obj msg
                    && msg.get("content") instanceof Json.Str content) {
                text = content.value();
            }
        } catch (Json.JsonException e) {
            throw new Dashboard.UserError(502, "Antwort der eigenen Rechner unlesbar.");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("text", text);
        m.put("modell", "eigene Rechner");
        m.put("rechner", raw.getOrDefault("_rechner", ""));
        m.put("ms", (System.nanoTime() - t0) / 1_000_000);
        return m;
    }

    private Map<String, Object> post(String url, String json, boolean claude, Duration timeout)
            throws Dashboard.UserError {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        if (claude) {
            b.header("Authorization", "Bearer " + claudeToken);
        }
        HttpResponse<String> r;
        try {
            r = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            // Das Relay trennt sofort (RST), wenn keine eigene App verbunden ist – gemessen 2026-12-06 auf dev01.
            throw new Dashboard.UserError(502, claude ? "Claude-Anbindung nicht erreichbar: " + e.getMessage()
                    : "Eigene Rechner nicht erreichbar – ist eine Baumeister-App am Relay verbunden? ("
                    + e.getMessage() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Dashboard.UserError(503, "Abgebrochen.");
        }
        if (!claude) {
            if (r.statusCode() != 200) {
                throw new Dashboard.UserError(502, "Eigene Rechner antworten mit " + r.statusCode()
                        + (r.statusCode() == 503 ? " (keine App verbunden)" : "") + ".");
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("_roh", r.body());
            m.put("_rechner", r.headers().firstValue("X-Baumeister-App").orElse(""));
            return m;
        }
        try {
            if (!(Json.parse(r.body(), 8) instanceof Json.Obj o)) {
                throw new Dashboard.UserError(502, "Antwort der Claude-Anbindung unlesbar.");
            }
            if (r.statusCode() != 200) {
                String err = o.get("fehler") instanceof Json.Str s ? s.value() : "Fehler " + r.statusCode();
                throw new Dashboard.UserError(r.statusCode() == 402 ? 402 : 502, err);
            }
            Map<String, Object> m = new LinkedHashMap<>();
            for (var e : o.fields().entrySet()) {
                m.put(e.getKey(), plain(e.getValue()));
            }
            return m;
        } catch (Json.JsonException e) {
            throw new Dashboard.UserError(502, "Antwort der Claude-Anbindung unlesbar.");
        }
    }

    /** Json.Value → einfache Java-Werte für Json.write. */
    static Object plain(Json.Value v) {
        return switch (v) {
            case Json.Str s -> s.value();
            case Json.Num n -> n.exactLong().isPresent() ? (Object) n.exactLong().getAsLong()
                    : (Object) Double.parseDouble(n.text());
            case Json.Bool b -> b.value();
            case Json.Null x -> null;
            case Json.Arr a -> a.items().stream().map(KiLink::plain).toList();
            case Json.Obj o -> {
                Map<String, Object> m = new LinkedHashMap<>();
                o.fields().forEach((k, x) -> m.put(k, plain(x)));
                yield m;
            }
        };
    }
}
