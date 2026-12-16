package com.blackn0va.baumeister.claude;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Claude-Anbindung: kleiner HTTP-Dienst NUR auf 127.0.0.1 für das Server-Dashboard.
 *
 * <pre>
 *   GET  /v1/stand   → Schlüssel da?, Monat, Verbrauch, Limit, Modelle
 *   POST /v1/frage   → {"modell","system","aufwand","verlauf":[{"rolle":"user|assistant","text"}]} → Antwort + Kosten
 *   POST /v1/plan    → wie frage, dazu "max_token" und "schema" (JSON-Schema) → JSON-Antwort fürs Plugin (2026-12-08)
 *   GET  /v1/ausbau         → Läufe des Cloud-Agenten (Ausbau, 2026-12-13), nur Dashboard
 *   POST /v1/ausbau/start   → {"wunsch","obergrenze_usd","modell"?,"aufwand"?} → neuer Lauf, nur Dashboard
 *   POST /v1/ausbau/stopp   → {"id"} → laufenden Lauf anhalten, nur Dashboard
 *   GET  /v1/ausbau/fassung → neuester grüner Prüfen-Lauf auf main mit Dashboard-Artefakt
 *   POST /v1/ausbau/holen   → {"artefakt"} → geprüftes JAR (base64) und SHA-256 fürs Einspielen
 *   GET  /v1/ausbau/plugin/fassung, POST /v1/ausbau/plugin/holen → dasselbe fürs Plugin (Workflow plugin.yml)
 *   POST /v1/ausbau/mergen  → {"id"} → Pull Request des Laufs mergen (nur grün und mergebar)
 * </pre>
 * Zwei Zeichen: das des Dashboards (alles) und eines für das Baumeister-Plugin (zugang.plugin, nur stand und plan).
 * Getrennt, damit das Plugin – es läuft als Teil des Minecraft-Servers – nie das Zeichen des Dashboards hält, und damit
 * im Log steht, wer die Kosten verursacht hat.
 * Jede Anfrage braucht „Authorization: Bearer &lt;zugang&gt;“ (Vergleich in konstanter Zeit). Das Zeichen und der
 * API-Schlüssel kommen per systemd LoadCredential, nie aus der Konfiguration selbst.
 * Fail-closed: Adresse außerhalb von localhost oder fehlendes Zeichen = kein Start (Exit 78).
 */
public final class Main {

    static final int EXIT_CONFIG = 78;
    static final int MAX_BODY = 512 * 1024;
    private static final Logger LOG = Logger.getLogger("claude");

    private Main() {
    }

    public static void main(String[] args) {
        System.setProperty("java.util.logging.SimpleFormatter.format", "%4$s %5$s%6$s%n");
        if (args.length != 2 || !args[0].equals("--konfig")) {
            System.err.println("Aufruf: --konfig <claude.properties>");
            System.exit(64);
        }
        try {
            Properties p = new Properties();
            try (Reader r = Files.newBufferedReader(Path.of(args[1]), StandardCharsets.UTF_8)) {
                p.load(r);
            }
            String creds = System.getenv("CREDENTIALS_DIRECTORY");
            String address = p.getProperty("adresse", "127.0.0.1").strip();
            if (!InetAddress.getByName(address).isLoopbackAddress()) {
                throw new IllegalArgumentException("adresse muss localhost sein (" + address + ")");
            }
            int port = Integer.parseInt(p.getProperty("port", "18090").strip());
            String token = secret(p.getProperty("zugang", "credential:zugang.token"), creds)
                    .orElseThrow(() -> new IllegalArgumentException("Zugangszeichen fehlt"));
            if (token.length() < 32) {
                throw new IllegalArgumentException("Zugangszeichen zu kurz (mindestens 32 Zeichen)");
            }
            Optional<String> pluginToken = secret(p.getProperty("zugang.plugin", "credential:plugin.token"), creds);
            if (pluginToken.isPresent() && (pluginToken.get().length() < 32 || pluginToken.get().equals(token))) {
                throw new IllegalArgumentException("Plugin-Zeichen zu kurz oder gleich dem des Dashboards");
            }
            Optional<String> key = secret(p.getProperty("schlüssel", "credential:api.key"), creds);
            Budget budget = new Budget(Path.of(p.getProperty("verbrauch",
                    "/var/lib/baumeister-claude/verbrauch.properties").strip()), Clock.systemUTC(),
                    Double.parseDouble(p.getProperty("budget.monat.eur", "90").strip()),
                    Double.parseDouble(p.getProperty("kurs.usd.eur", "1.0").strip()));
            Optional<AnthropicClient> client = key.map(k -> AnthropicOkHttpClient.builder().apiKey(k)
                    .timeout(Duration.ofMinutes(10)).maxRetries(2).build());
            ClaudeService service = new ClaudeService(client, budget);
            // Ausbau (2026-12-13): GitHub-Zeichen per LoadCredential; ohne es bleibt der Ausbau aus (fail-closed).
            String repo = p.getProperty("ausbau.repo", "Blackn0va/baumeister").strip();
            Optional<String> github = secret(p.getProperty("github", "credential:github.token"), creds);
            Path state = Path.of(p.getProperty("ausbau.zustand", "/var/lib/baumeister-claude").strip());
            Ausbau ausbau = new Ausbau(state.resolve("ausbau.json"), Clock.systemUTC(), budget,
                    client.flatMap(c -> github.map(g -> (Ausbau.Cloud) new SdkCloud(c, state.resolve(
                            "ausbau-ids.properties"), repo, g))),
                    github.map(g -> (Ausbau.Git) new GitHubRest(repo, g)), key.isPresent());
            start(address, port, token, pluginToken.orElse(null), service, ausbau);
            LOG.info("claude | lauscht | adresse=" + address + " port=" + port + " schlüssel=" + key.isPresent()
                    + " plugin=" + pluginToken.isPresent());
        } catch (IOException | RuntimeException e) {
            LOG.severe("claude | konfig_fehler | grund=" + e);
            System.exit(EXIT_CONFIG);
        }
    }

    static HttpServer start(String address, int port, String token, ClaudeService service) throws IOException {
        return start(address, port, token, null, service, null);
    }

    static HttpServer start(String address, int port, String token, String pluginToken, ClaudeService service)
            throws IOException {
        return start(address, port, token, pluginToken, service, null);
    }

    /** pluginToken: null = kein Plugin-Zugang; ausbau: null = Ausbau-Endpunkte antworten 404. */
    static HttpServer start(String address, int port, String token, String pluginToken, ClaudeService service,
            Ausbau ausbau) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(address, port), 16);
        server.setExecutor(Executors.newFixedThreadPool(4));
        byte[] expected = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
        byte[] expectedPlugin = pluginToken == null ? null : ("Bearer " + pluginToken).getBytes(StandardCharsets.UTF_8);
        server.createContext("/", ex -> {
            try (ex) {
                String auth = ex.getRequestHeaders().getFirst("Authorization");
                byte[] given = auth == null ? new byte[0] : auth.getBytes(StandardCharsets.UTF_8);
                boolean dashboard = auth != null && MessageDigest.isEqual(given, expected);
                boolean plugin = auth != null && expectedPlugin != null && MessageDigest.isEqual(given, expectedPlugin);
                if (!dashboard && !plugin) {
                    send(ex, 401, Map.of("ok", false, "fehler", "Kein gültiges Zugangszeichen."));
                    return;
                }
                String path = ex.getRequestURI().getPath();
                if (path.equals("/v1/stand") && ex.getRequestMethod().equals("GET")) {
                    Map<String, Object> m = new LinkedHashMap<>(service.status());
                    m.put("ok", true);
                    send(ex, 200, m);
                } else if (path.equals("/v1/plan") && ex.getRequestMethod().equals("POST")) {
                    plan(ex, service, plugin ? "plugin" : "dashboard");
                } else if (path.equals("/v1/frage") && ex.getRequestMethod().equals("POST") && dashboard) {
                    ask(ex, service);
                } else if (path.startsWith("/v1/ausbau") && dashboard && ausbau != null) {
                    // Nur das Dashboard: Das Plugin (Teil des Minecraft-Servers) soll nie Code-Läufe starten können.
                    ausbau(ex, path, ausbau);
                } else {
                    send(ex, 404, Map.of("ok", false, "fehler", "Unbekannt."));
                }
            } catch (RuntimeException e) {
                // Anfragegrenze: Fehler protokollieren, Verbindung zu (try-with-resources).
                LOG.log(Level.WARNING, "claude | anfrage_fehler | grund=" + e, e);
            }
        });
        server.start();
        return server;
    }

    private static void ask(HttpExchange ex, ClaudeService service) throws IOException {
        byte[] body;
        try (InputStream in = ex.getRequestBody()) {
            body = in.readNBytes(MAX_BODY + 1);
        }
        if (body.length > MAX_BODY) {
            send(ex, 413, Map.of("ok", false, "fehler", "Anfrage zu groß."));
            return;
        }
        try {
            if (!(Json.parse(new String(body, StandardCharsets.UTF_8), 8) instanceof Json.Obj o)) {
                throw new ClaudeService.Failure(400, "JSON-Objekt erwartet.");
            }
            List<ClaudeService.Turn> turns = new ArrayList<>();
            if (o.get("verlauf") instanceof Json.Arr arr) {
                for (Json.Value v : arr.items()) {
                    if (v instanceof Json.Obj t && t.get("rolle") instanceof Json.Str r
                            && t.get("text") instanceof Json.Str s) {
                        turns.add(new ClaudeService.Turn(r.value(), s.value()));
                    } else {
                        throw new ClaudeService.Failure(400, "Verlauf: je Eintrag rolle und text.");
                    }
                }
            }
            Map<String, Object> r = new LinkedHashMap<>(service.ask(str(o, "modell"), str(o, "system"), turns,
                    str(o, "aufwand")));
            r.put("ok", true);
            send(ex, 200, r);
        } catch (Json.JsonException e) {
            send(ex, 400, Map.of("ok", false, "fehler", "Ungültiges JSON: " + e.getMessage()));
        } catch (ClaudeService.Failure f) {
            send(ex, f.status, Map.of("ok", false, "fehler", f.getMessage()));
        }
    }

    private static void plan(HttpExchange ex, ClaudeService service, String source) throws IOException {
        byte[] body;
        try (InputStream in = ex.getRequestBody()) {
            body = in.readNBytes(MAX_BODY + 1);
        }
        if (body.length > MAX_BODY) {
            send(ex, 413, Map.of("ok", false, "fehler", "Anfrage zu groß."));
            return;
        }
        try {
            if (!(Json.parse(new String(body, StandardCharsets.UTF_8), 32) instanceof Json.Obj o)) {
                throw new ClaudeService.Failure(400, "JSON-Objekt erwartet.");
            }
            List<ClaudeService.Turn> turns = new ArrayList<>();
            if (o.get("verlauf") instanceof Json.Arr arr) {
                for (Json.Value v : arr.items()) {
                    if (v instanceof Json.Obj t && t.get("rolle") instanceof Json.Str r
                            && t.get("text") instanceof Json.Str s) {
                        turns.add(new ClaudeService.Turn(r.value(), s.value()));
                    } else {
                        throw new ClaudeService.Failure(400, "Verlauf: je Eintrag rolle und text.");
                    }
                }
            }
            long max = o.get("max_token") instanceof Json.Num n ? n.exactLong().orElse(16_000) : 16_000;
            LOG.info("claude | plan_anfrage | quelle=" + source + " max_token=" + max);
            Map<String, Object> r = new LinkedHashMap<>(service.plan(str(o, "modell"), str(o, "system"), turns,
                    str(o, "aufwand"), max, o.get("schema")));
            r.put("ok", true);
            send(ex, 200, r);
        } catch (Json.JsonException e) {
            send(ex, 400, Map.of("ok", false, "fehler", "Ungültiges JSON: " + e.getMessage()));
        } catch (ClaudeService.Failure f) {
            send(ex, f.status, Map.of("ok", false, "fehler", f.getMessage()));
        }
    }

    private static void ausbau(HttpExchange ex, String path, Ausbau ausbau) throws IOException {
        String method = ex.getRequestMethod();
        try {
            if (path.equals("/v1/ausbau") && method.equals("GET")) {
                send(ex, 200, Map.of("ok", true, "fehlt", ausbau.missing(), "läufe", ausbau.list()));
                return;
            }
            if ((path.equals("/v1/ausbau/fassung") || path.equals("/v1/ausbau/plugin/fassung"))
                    && method.equals("GET")) {
                Map<String, Object> m = new LinkedHashMap<>(ausbau.build(path.contains("/plugin/")
                        ? Ausbau.Art.PLUGIN : Ausbau.Art.DASHBOARD));
                m.put("ok", true);
                send(ex, 200, m);
                return;
            }
            if (!method.equals("POST") || !(path.equals("/v1/ausbau/start") || path.equals("/v1/ausbau/stopp")
                    || path.equals("/v1/ausbau/holen") || path.equals("/v1/ausbau/plugin/holen")
                    || path.equals("/v1/ausbau/mergen"))) {
                send(ex, 404, Map.of("ok", false, "fehler", "Unbekannt."));
                return;
            }
            byte[] body;
            try (InputStream in = ex.getRequestBody()) {
                body = in.readNBytes(64 * 1024 + 1);
            }
            if (body.length > 64 * 1024) {
                send(ex, 413, Map.of("ok", false, "fehler", "Anfrage zu groß."));
                return;
            }
            if (!(Json.parse(new String(body, StandardCharsets.UTF_8), 4) instanceof Json.Obj o)) {
                throw new ClaudeService.Failure(400, "JSON-Objekt erwartet.");
            }
            if (path.equals("/v1/ausbau/holen") || path.equals("/v1/ausbau/plugin/holen")) {
                long id = o.get("artefakt") instanceof Json.Num n ? n.exactLong().orElse(-1) : -1;
                if (id <= 0) {
                    throw new ClaudeService.Failure(400, "Artefakt-Kennung fehlt.");
                }
                Map<String, Object> m = new LinkedHashMap<>(ausbau.fetch(path.contains("/plugin/")
                        ? Ausbau.Art.PLUGIN : Ausbau.Art.DASHBOARD, id));
                m.put("ok", true);
                send(ex, 200, m);
            } else if (path.equals("/v1/ausbau/mergen")) {
                send(ex, 200, Map.of("ok", true, "antwort", ausbau.merge(String.valueOf(str(o, "id")))));
            } else if (path.equals("/v1/ausbau/start")) {
                long usd = o.get("obergrenze_usd") instanceof Json.Num n ? n.exactLong().orElse(-1) : -1;
                send(ex, 200, Map.of("ok", true, "lauf", ausbau.start(str(o, "wunsch"), usd, str(o, "modell"),
                        str(o, "aufwand"))));
            } else {
                send(ex, 200, Map.of("ok", true, "antwort", ausbau.stop(String.valueOf(str(o, "id")))));
            }
        } catch (Json.JsonException e) {
            send(ex, 400, Map.of("ok", false, "fehler", "Ungültiges JSON: " + e.getMessage()));
        } catch (ClaudeService.Failure f) {
            send(ex, f.status, Map.of("ok", false, "fehler", f.getMessage()));
        }
    }

    private static String str(Json.Obj o, String key) {
        return o.get(key) instanceof Json.Str s ? s.value() : null;
    }

    static Optional<String> secret(String value, String credentialsDir) throws IOException {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        Path file;
        if (value.startsWith("credential:")) {
            if (credentialsDir == null) {
                return Optional.empty();
            }
            file = Path.of(credentialsDir, value.substring(11));
        } else if (value.startsWith("datei:")) {
            file = Path.of(value.substring(6));
        } else {
            throw new IllegalArgumentException("Geheimnisse nur als credential:<name> oder datei:<pfad>");
        }
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        String s = Files.readString(file, StandardCharsets.UTF_8).strip();
        return s.isEmpty() ? Optional.empty() : Optional.of(s);
    }

    private static void send(HttpExchange ex, int status, Map<String, ?> body) throws IOException {
        byte[] b = Json.write(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(b);
        }
    }
}
