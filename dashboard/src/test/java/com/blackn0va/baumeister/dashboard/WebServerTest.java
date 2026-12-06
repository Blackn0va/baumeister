package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Ende zu Ende über HTTP auf 127.0.0.1 (tls=nein ist nur dort erlaubt). */
class WebServerTest {

    private static final String PASSWORD = "Test-Passwort-123";

    @TempDir
    Path dir;
    private WebServer web;
    private ActionsTest.RecordingHelper helper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private String base;

    @BeforeEach
    void start() throws Exception {
        Path access = dir.resolve("zugang");
        Files.writeString(access, Passwords.hash(PASSWORD.toCharArray(), Passwords.MIN_ITERATIONS) + "\n");
        DashboardConfig cfg = new DashboardConfig("127.0.0.1", 0, false, null, null, access, dir, 1, 1, "",
                dir.resolve("helfer.sock"), dir.resolve("relay-status"), List.of("minecraft.service"), List.of(dir),
                Duration.ofMinutes(30), Duration.ofHours(12), "http://127.0.0.1:1", "", "http://127.0.0.1:1");
        helper = new ActionsTest.RecordingHelper();
        Commands.Local local = (argv, timeout) -> new Commands.Result(0, "Id=minecraft.service\nActiveState=active\n");
        Clock clock = Clock.systemUTC();
        Dashboard dash = new Dashboard(cfg, clock, local, helper, new Rcon("127.0.0.1", 1, "", Duration.ofSeconds(1)),
                new HostStats(dir, dir, List.of(dir)));
        web = new WebServer(cfg, dash, new Sessions(clock, cfg.sessionIdle(), cfg.sessionMax(), 20),
                new LoginThrottle(clock), new TokenStore(dir.resolve("zeichen.properties"), clock));
        web.start();
        base = "http://127.0.0.1:" + web.port();
    }

    @AfterEach
    void stop() {
        web.stop();
    }

    private HttpResponse<String> get(String path, String cookie) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).GET();
        if (cookie != null) {
            b.header("Cookie", cookie);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String cookie, String csrf, String origin, String... kv)
            throws Exception {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < kv.length; i += 2) {
            if (body.length() > 0) {
                body.append('&');
            }
            body.append(URLEncoder.encode(kv[i], StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(kv[i + 1], StandardCharsets.UTF_8));
        }
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        if (cookie != null) {
            b.header("Cookie", cookie);
        }
        if (csrf != null) {
            b.header("X-CSRF-Token", csrf);
        }
        if (origin != null) {
            b.header("Origin", origin);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private record Login(String cookie, String csrf) {
    }

    private Login login() throws Exception {
        HttpResponse<String> r = post("/api/anmelden", null, null, null, "passwort", PASSWORD);
        assertEquals(200, r.statusCode(), r.body());
        String setCookie = r.headers().firstValue("Set-Cookie").orElseThrow();
        assertTrue(setCookie.startsWith(WebServer.COOKIE + "="));
        for (String attr : List.of("Secure", "HttpOnly", "SameSite=Strict", "Path=/")) {
            assertTrue(setCookie.contains(attr), "Cookie-Attribut " + attr + ": " + setCookie);
        }
        Matcher m = Pattern.compile("\"csrf\":\"([^\"]+)\"").matcher(r.body());
        assertTrue(m.find());
        return new Login(setCookie.substring(0, setCookie.indexOf(';')), m.group(1));
    }

    @Test
    void pageHasStrictSecurityHeadersAndNoInlineScript() throws Exception {
        HttpResponse<String> r = get("/", null);
        assertEquals(200, r.statusCode());
        String csp = r.headers().firstValue("Content-Security-Policy").orElseThrow();
        assertTrue(csp.contains("script-src 'self'") && !csp.contains("unsafe"), csp);
        assertTrue(csp.contains("frame-ancestors 'none'"));
        assertEquals("nosniff", r.headers().firstValue("X-Content-Type-Options").orElseThrow());
        assertEquals("DENY", r.headers().firstValue("X-Frame-Options").orElseThrow());
        // Kein Inline-Skript: Die CSP würde es ohnehin blocken, die Seite soll aber ohne funktionieren.
        assertFalse(Pattern.compile("<script(?![^>]*\\bsrc=)").matcher(r.body()).find(), "Inline-<script>");
        assertFalse(r.body().contains("onclick="), "Inline-Ereignis");
        assertEquals(200, get("/app.js", null).statusCode());
        assertEquals(404, get("/../etc/passwd", null).statusCode());
        assertEquals(404, get("/WEB-INF/x", null).statusCode());
    }

    @Test
    void apiNeedsLoginAndWrongPasswordIsRejected() throws Exception {
        assertEquals(401, get("/api/status", null).statusCode());
        assertEquals(401, get("/api/status", WebServer.COOKIE + "=erfunden").statusCode());
        HttpResponse<String> wrong = post("/api/anmelden", null, null, null, "passwort", "falsch-falsch-falsch");
        assertEquals(401, wrong.statusCode());
        assertTrue(wrong.headers().firstValue("Set-Cookie").isEmpty());
        assertEquals("no-store", wrong.headers().firstValue("Cache-Control").orElseThrow());
        Login l = login();
        HttpResponse<String> ok = get("/api/status", l.cookie);
        assertEquals(200, ok.statusCode(), ok.body());
        assertTrue(ok.body().contains("\"dienste\""));
    }

    @Test
    void changingRequestsNeedCsrfTokenAndSameOrigin() throws Exception {
        Login l = login();
        assertEquals(403, post("/api/dienst", l.cookie, null, null, "dienst", "baumeister-relay", "aktion", "restart")
                .statusCode(), "ohne Zeichen");
        assertEquals(403, post("/api/dienst", l.cookie, "falsch", null, "dienst", "baumeister-relay",
                "aktion", "restart").statusCode(), "falsches Zeichen");
        assertEquals(403, post("/api/dienst", l.cookie, l.csrf, "https://boese.example", "dienst",
                "baumeister-relay", "aktion", "restart").statusCode(), "fremde Herkunft");
        assertEquals(List.of(), helper.calls, "nichts davon erreicht den Helfer");
        HttpResponse<String> ok = post("/api/dienst", l.cookie, l.csrf, base, "dienst", "baumeister-relay",
                "aktion", "restart");
        assertEquals(200, ok.statusCode(), ok.body());
        assertEquals(List.of("dienst restart baumeister-relay"), helper.calls);
        // GET auf eine ändernde Route geht nicht durch.
        assertEquals(404, get("/api/dienst?dienst=baumeister-relay&aktion=restart", l.cookie).statusCode());
        // Form-Pflicht: JSON (einfache CORS-Anfrage wäre text/plain) wird abgelehnt.
        HttpRequest json = HttpRequest.newBuilder(URI.create(base + "/api/plan"))
                .header("Content-Type", "text/plain").header("Cookie", l.cookie).header("X-CSRF-Token", l.csrf)
                .POST(HttpRequest.BodyPublishers.ofString("ziel=rechner&aktion=neustart&vorlauf=0")).build();
        assertEquals(415, http.send(json, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(1, helper.calls.size());
    }

    @Test
    void loginIsThrottledAfterRepeatedFailures() throws Exception {
        for (int i = 0; i < LoginThrottle.FREE_FAILURES + 1; i++) {
            assertEquals(401, post("/api/anmelden", null, null, null, "passwort", "falsch-" + i).statusCode());
        }
        HttpResponse<String> blocked = post("/api/anmelden", null, null, null, "passwort", PASSWORD);
        assertEquals(429, blocked.statusCode(), "auch das richtige Passwort wartet die Sperre ab");
        assertTrue(blocked.headers().firstValue("Retry-After").isPresent());
    }

    @Test
    void logoutEndsSessionAndPasswordChangeEndsOthers() throws Exception {
        Login a = login();
        Login b = login();
        HttpResponse<String> weak = post("/api/passwort", a.cookie, a.csrf, null, "alt", PASSWORD, "neu", "kurz");
        assertEquals(400, weak.statusCode());
        HttpResponse<String> wrongOld = post("/api/passwort", a.cookie, a.csrf, null, "alt", "nicht-das-alte",
                "neu", "Ein-neues-Passwort-42");
        assertEquals(403, wrongOld.statusCode());
        HttpResponse<String> ok = post("/api/passwort", a.cookie, a.csrf, null, "alt", PASSWORD, "neu",
                "Ein-neues-Passwort-42");
        assertEquals(200, ok.statusCode(), ok.body());
        assertEquals(401, get("/api/status", b.cookie).statusCode(), "andere Sitzung beendet");
        assertEquals(200, get("/api/status", a.cookie).statusCode(), "eigene bleibt");
        assertTrue(Passwords.verify("Ein-neues-Passwort-42".toCharArray(),
                Files.readString(dir.resolve("zugang"))));
        assertEquals(200, post("/api/abmelden", a.cookie, a.csrf, null).statusCode());
        assertEquals(401, get("/api/status", a.cookie).statusCode());
    }

    private static String cookieOf(HttpResponse<String> r, String name) {
        String c = r.headers().allValues("Set-Cookie").stream().filter(x -> x.startsWith(name + "=")).findFirst()
                .orElseThrow();
        assertTrue(c.contains("Secure") && c.contains("HttpOnly") && c.contains("SameSite=Strict"), c);
        return c.substring(0, c.indexOf(';'));
    }

    @Test
    void rememberedDeviceLogsInWithoutPasswordRotatesAndDetectsReuse() throws Exception {
        HttpResponse<String> r = post("/api/anmelden", null, null, null, "passwort", PASSWORD, "merken", "ja");
        assertEquals(200, r.statusCode());
        String dev = cookieOf(r, WebServer.DEVICE_COOKIE);
        HttpResponse<String> g = post("/api/gerät", dev, null, null);
        assertEquals(200, g.statusCode(), g.body());
        String session = cookieOf(g, WebServer.COOKIE);
        assertEquals(200, get("/api/status", session).statusCode());
        String dev2 = cookieOf(g, WebServer.DEVICE_COOKIE);
        assertEquals(401, post("/api/gerät", dev, null, null).statusCode(), "altes Gerätezeichen wiederverwendet");
        assertEquals(401, post("/api/gerät", dev2, null, null).statusCode(), "Diebstahl beendet das Gerät ganz");
        assertEquals(401, post("/api/gerät", null, null, null).statusCode());
        assertEquals(403, post("/api/gerät", dev2, null, "https://boese.example").statusCode());
    }

    @Test
    void mcpNeedsATokenAndReadersGetNoConsole() throws Exception {
        Login l = login();
        HttpResponse<String> t = post("/api/konto/mcp-neu", l.cookie, l.csrf, null, "name", "Test", "umfang", "lesen");
        assertEquals(200, t.statusCode(), t.body());
        Matcher m = Pattern.compile("\"zeichen\":\"([^\"]+)\"").matcher(t.body());
        assertTrue(m.find());
        String rpc = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + "/mcp"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(rpc));
        assertEquals(401, http.send(b.build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(401, http.send(b.copy().header("Authorization", "Bearer " + "x".repeat(43)).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(401, http.send(b.copy().header("Cookie", l.cookie).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode(), "Sitzungscookie ist kein MCP-Zugang");
        HttpResponse<String> ok = http.send(b.copy().header("Authorization", "Bearer " + m.group(1)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, ok.statusCode());
        assertTrue(ok.body().contains("server_status") && !ok.body().contains("\"konsole\""), ok.body());
        assertEquals(405, http.send(HttpRequest.newBuilder(URI.create(base + "/mcp")).GET().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void ablageUploadAndDownloadOnlyWithTokens() throws Exception {
        web.stop();
        Clock clock = Clock.systemUTC();
        Workshop shop = new Workshop(new Werkstatt(dir, clock), new Ablage(dir.resolve("ablage"), clock, 1 << 20,
                1 << 22), new Erreichbarkeit(dir.resolve("e.json"), clock));
        DashboardConfig cfg = new DashboardConfig("127.0.0.1", 0, false, null, null, dir.resolve("zugang"), dir, 1, 1,
                "", dir.resolve("helfer.sock"), dir.resolve("relay-status"), List.of("minecraft.service"),
                List.of(dir), Duration.ofMinutes(30), Duration.ofHours(12), "http://127.0.0.1:1", "",
                "http://127.0.0.1:1");
        Dashboard dash = new Dashboard(cfg, clock, (argv, t) -> new Commands.Result(0, ""), helper,
                new Rcon("127.0.0.1", 1, "", Duration.ofSeconds(1)), new HostStats(dir, dir, List.of(dir)));
        web = new WebServer(cfg, dash, new Sessions(clock, cfg.sessionIdle(), cfg.sessionMax(), 20),
                new LoginThrottle(clock), new TokenStore(dir.resolve("z2"), clock), shop);
        web.start();
        base = "http://127.0.0.1:" + web.port();
        Login l = login();
        HttpResponse<String> prep = post("/api/ablage/vorbereiten", l.cookie, l.csrf, null, "projekt", "streamwizard",
                "name", "Node.jar", "version", "2.0");
        Matcher m = Pattern.compile("\"url\":\"([^\"]+)\"").matcher(prep.body());
        assertTrue(m.find(), prep.body());
        assertEquals(404, http.send(HttpRequest.newBuilder(URI.create(base + "/ablage/hochladen/erfunden"))
                .PUT(HttpRequest.BodyPublishers.ofString("x")).build(), HttpResponse.BodyHandlers.ofString())
                .statusCode());
        HttpResponse<String> up = http.send(HttpRequest.newBuilder(URI.create(base + m.group(1)))
                .PUT(HttpRequest.BodyPublishers.ofString("JAR-INHALT")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, up.statusCode(), up.body());
        assertEquals(404, http.send(HttpRequest.newBuilder(URI.create(base + m.group(1)))
                .PUT(HttpRequest.BodyPublishers.ofString("nochmal")).build(), HttpResponse.BodyHandlers.ofString())
                .statusCode(), "Upload-Zeichen ist verbraucht");
        String id = (String) shop.ablage().list().get(0).get("id");
        HttpResponse<String> link = post("/api/ablage/link", l.cookie, l.csrf, null, "id", id);
        Matcher lm = Pattern.compile("\"url\":\"([^\"]+)\"").matcher(link.body());
        assertTrue(lm.find());
        HttpResponse<String> dl = get(lm.group(1), null);
        assertEquals(200, dl.statusCode());
        assertEquals("JAR-INHALT", dl.body());
        assertTrue(dl.headers().firstValue("Content-Disposition").orElseThrow().contains("Node.jar"));
        assertEquals(404, get("/ablage/datei/erfunden", null).statusCode());
        assertEquals(401, post("/api/ablage/vorbereiten", null, null, null, "projekt", "x", "name", "y").statusCode());
    }

    @Test
    void missingAccessFileLetsNobodyIn() throws Exception {
        Files.delete(dir.resolve("zugang"));
        assertEquals(401, post("/api/anmelden", null, null, null, "passwort", PASSWORD).statusCode());
        assertEquals(401, post("/api/anmelden", null, null, null, "passwort", "").statusCode());
    }
}
