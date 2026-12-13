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
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Sicherheit im Dashboard 2026-12-08 über HTTP: Bestätigung heikler Aktionen, Schlüssel-Anmeldung, Protokoll. */
class SicherheitTest {

    private static final String PASSWORD = "richtig-langes-test-passwort";

    @TempDir
    Path dir;
    private WebServer web;
    private String base;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeEach
    void start() throws Exception {
        Path access = dir.resolve("zugang");
        Files.writeString(access, Passwords.hash(PASSWORD.toCharArray(), Passwords.MIN_ITERATIONS) + "\n");
        DashboardConfig cfg = new DashboardConfig("127.0.0.1", 0, false, null, null, access, dir, 1, 1, "",
                dir.resolve("helfer.sock"), dir.resolve("relay-status"), List.of("minecraft.service"), List.of(dir),
                Duration.ofMinutes(30), Duration.ofHours(12), "http://127.0.0.1:1", "", "http://127.0.0.1:1",
                "localhost");
        Clock clock = Clock.systemUTC();
        Dashboard dash = new Dashboard(cfg, clock, (argv, t) -> new Commands.Result(0, ""),
                new ActionsTest.RecordingHelper(), new Rcon("127.0.0.1", 1, "", Duration.ofSeconds(1)),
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

    private record Res(int status, String body, String setCookie) {
        Json.Obj json() throws Exception {
            return (Json.Obj) Json.parse(body, 8);
        }

        String cookie(String name) {
            for (String c : setCookie.split("\n")) {
                if (c.startsWith(name + "=")) {
                    return c.substring(0, c.indexOf(';'));
                }
            }
            return null;
        }
    }

    private Res post(String path, String cookie, String csrf, String... kv) throws Exception {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < kv.length; i += 2) {
            b.append(b.length() > 0 ? "&" : "").append(URLEncoder.encode(kv[i], StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(kv[i + 1], StandardCharsets.UTF_8));
        }
        HttpRequest.Builder r = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(b.toString()));
        if (cookie != null) {
            r.header("Cookie", cookie);
        }
        if (csrf != null) {
            r.header("X-CSRF-Token", csrf);
        }
        HttpResponse<String> h = http.send(r.build(), HttpResponse.BodyHandlers.ofString());
        return new Res(h.statusCode(), h.body(), String.join("\n", h.headers().allValues("Set-Cookie")));
    }

    private Res get(String path, String cookie) throws Exception {
        HttpResponse<String> h = http.send(HttpRequest.newBuilder(URI.create(base + path)).header("Cookie", cookie)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        return new Res(h.statusCode(), h.body(), "");
    }

    private static String str(Json.Obj o, String k) {
        return ((Json.Str) o.get(k)).value();
    }

    private record Login(String cookie, String csrf, String device) {
    }

    private Login passwordLogin(boolean remember) throws Exception {
        Res r = post("/api/anmelden", null, null, "passwort", PASSWORD, "merken", remember ? "ja" : "nein");
        assertEquals(200, r.status(), r.body());
        return new Login(r.cookie(WebServer.COOKIE), str(r.json(), "csrf"), r.cookie(WebServer.DEVICE_COOKIE));
    }

    @Test
    void rememberedDeviceMustConfirmBeforeSensitiveActions() throws Exception {
        Login fresh = passwordLogin(true);
        assertEquals(200, post("/api/konto/mcp-neu", fresh.cookie(), fresh.csrf(), "name", "a", "umfang", "lesen")
                .status(), "frische Passwort-Anmeldung zählt als Bestätigung");
        Res dev = post("/api/gerät", fresh.device(), null);
        assertEquals(200, dev.status(), dev.body());
        Login device = new Login(dev.cookie(WebServer.COOKIE), str(dev.json(), "csrf"), null);
        assertEquals(428, post("/api/konto/mcp-neu", device.cookie(), device.csrf(), "name", "b", "umfang", "voll")
                .status(), "gemerktes Gerät ohne Bestätigung");
        assertEquals(428, post("/api/plan", device.cookie(), device.csrf(), "ziel", "rechner", "aktion", "neustart",
                "vorlauf", "300").status(), "Rechner-Neustart");
        assertEquals(200, get("/api/status", device.cookie()).status(), "Lesen bleibt frei");
        assertEquals(403, post("/api/bestätigen", device.cookie(), device.csrf(), "passwort", "falsch").status());
        assertEquals(200, post("/api/bestätigen", device.cookie(), device.csrf(), "passwort", PASSWORD).status());
        assertEquals(200, post("/api/konto/mcp-neu", device.cookie(), device.csrf(), "name", "b", "umfang", "voll")
                .status(), "nach der Bestätigung");
        String log = get("/api/sicherheit", device.cookie()).body();
        assertTrue(log.contains("\"art\":\"gerät\"") && log.contains("\"art\":\"bestätigung\"")
                && log.contains("\"fehlversuche_24h\":1"), log);
        assertFalse(log.contains(PASSWORD), "nie das Passwort im Protokoll");
    }

    @Test
    void keyRegistrationLoginAndKeyOnlyModeOverHttp() throws Exception {
        String origin = "http://localhost:" + web.port();
        Login l = passwordLogin(false);
        FidoTest.Authenticator yubi = new FidoTest.Authenticator(-7);
        Res start = post("/api/fido/registrieren-start", l.cookie(), l.csrf());
        assertEquals(200, start.status(), start.body());
        String ch = str((Json.Obj) start.json().get("optionen"), "challenge");
        yubi.rp = "localhost";
        String[] c = yubi.create(ch, origin);
        Res reg = post("/api/fido/registrieren", l.cookie(), l.csrf(), "name", "YubiKey 5", "id", c[0],
                "clientData", c[1], "attestation", c[2]);
        assertEquals(200, reg.status(), reg.body());

        Res s = post("/api/fido/anmelden-start", null, null);
        String[] g = yubi.get(str((Json.Obj) s.json().get("optionen"), "challenge"), origin);
        Res in = post("/api/fido/anmelden", null, null, "id", g[0], "clientData", g[1], "authData", g[2],
                "signatur", g[3]);
        assertEquals(200, in.status(), in.body());
        Login key = new Login(in.cookie(WebServer.COOKIE), str(in.json(), "csrf"), null);
        assertEquals(200, get("/api/status", key.cookie()).status());

        Res wrongOrigin = post("/api/fido/anmelden-start", null, null);
        String[] w = yubi.get(str((Json.Obj) wrongOrigin.json().get("optionen"), "challenge"), "http://localhost:1");
        assertEquals(401, post("/api/fido/anmelden", null, null, "id", w[0], "clientData", w[1], "authData", w[2],
                "signatur", w[3]).status(), "andere Herkunft");

        assertEquals(200, post("/api/fido/nur-schlüssel", key.cookie(), key.csrf(), "an", "ja").status());
        Res pw = post("/api/anmelden", null, null, "passwort", PASSWORD);
        assertEquals(403, pw.status(), "Passwort gesperrt: " + pw.body());
        String session = get("/api/sitzung", key.cookie()).body();
        assertTrue(session.contains("\"nur_schlüssel\":true") && session.contains("\"fido_name\":\"localhost\""),
                session);
        assertEquals(403, post("/api/bestätigen", key.cookie(), key.csrf(), "passwort", PASSWORD).status(),
                "Bestätigung per Passwort gesperrt");
        String sec = get("/api/sicherheit", key.cookie()).body();
        assertTrue(sec.contains("\"art\":\"schlüssel\",\"ok\":true") && sec.contains("YubiKey 5"), sec);
    }

    @Test
    void sensitiveRouteListCoversDeployAndConfig() {
        for (String r : List.of("plugins/einspielen", "eigenschaften", "speicher/aufräumen", "konto/mcp-neu",
                "fido/registrieren-start", "passwort", "ki/schlüssel", "schutz/zurücksetzen", "ausbau/start", "ausbau/zeichen", "ausbau/einspielen", "ausbau/zurück",
                "ausbau/plugin-einspielen", "ausbau/mergen")) {
            assertTrue(WebServer.needsConfirmation(r, Map.of()), r);
        }
        assertTrue(WebServer.needsConfirmation("pakete", Map.of("aktion", "einspielen")));
        assertFalse(WebServer.needsConfirmation("pakete", Map.of("aktion", "neu-lesen")));
        assertFalse(WebServer.needsConfirmation("plan", Map.of("ziel", "minecraft")));
        assertFalse(WebServer.needsConfirmation("konsole", Map.of()));
    }
}
