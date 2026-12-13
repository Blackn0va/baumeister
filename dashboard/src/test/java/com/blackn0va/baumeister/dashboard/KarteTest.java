package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Weltkarte 2026-12-13: Regionen mit ETag/304, geprüfte Koordinaten. */
class KarteTest {

    private static final String PASSWORD = "Test-Passwort-123";

    @TempDir
    Path dir;
    private WebServer web;
    private String base;
    private String cookie;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    static void writeRegion(Path f, int base) throws Exception {
        Files.createDirectories(f.getParent());
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(f)))) {
            int n = Weltkarte.REGION * Weltkarte.REGION * Weltkarte.PER_CHUNK;
            out.writeInt(Weltkarte.MAGIC);
            out.writeInt(n);
            for (int i = 0; i < n; i++) {
                out.writeInt((1 << 24) | ((64 + 32768) << 8) | base);
            }
        }
    }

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
        web.leitstand(new Leitstand(dash, clock, new Weltkarte(dir), new Ereignisse(clock, dir.resolve("kein.log")),
                new Metriken(dir.resolve("m.txt")), new Spielerbuch(dir, clock), new Spuren(dir.resolve("s.txt"))));
        web.start();
        base = "http://127.0.0.1:" + web.port();
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/api/anmelden"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("passwort=" + PASSWORD)).build(),
                HttpResponse.BodyHandlers.ofString());
        String c = r.headers().firstValue("Set-Cookie").orElseThrow();
        cookie = c.substring(0, c.indexOf(';'));
    }

    @AfterEach
    void stop() {
        web.stop();
    }

    private HttpResponse<byte[]> get(String path, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).header("Cookie", cookie).GET();
        for (int i = 0; i < headers.length; i += 2) {
            b.header(headers[i], headers[i + 1]);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    @Test
    void regionIsRevalidatedWithEtagAndOnlySentAgainAfterTheFileChanged() throws Exception {
        Path f = dir.resolve("plugins/Baumeister/minikarte/world/r.0.-1.bin.gz");
        writeRegion(f, 1);
        HttpResponse<byte[]> first = get("/api/karte/region?welt=world&x=0&z=-1");
        assertEquals(200, first.statusCode());
        assertEquals(128 * 128, first.body().length);
        String tag = first.headers().firstValue("ETag").orElseThrow();
        assertTrue(first.headers().firstValue("Cache-Control").orElseThrow().contains("max-age=60"));
        HttpResponse<byte[]> again = get("/api/karte/region?welt=world&x=0&z=-1", "If-None-Match", tag);
        assertEquals(304, again.statusCode(), "unverändert: kein Inhalt, kein Entpacken");
        assertEquals(0, again.body().length);
        writeRegion(f, 12);
        Files.setLastModifiedTime(f, FileTime.fromMillis(Files.getLastModifiedTime(f).toMillis() + 5_000));
        HttpResponse<byte[]> changed = get("/api/karte/region?welt=world&x=0&z=-1", "If-None-Match", tag);
        assertEquals(200, changed.statusCode(), "Plugin hat neu geschrieben");
        assertNotEquals(tag, changed.headers().firstValue("ETag").orElseThrow());
        assertEquals(12 * 4 + 1, changed.body()[0], "Wasser statt Gras");
    }

    @Test
    void badCoordinatesAndWorldsAreRejectedWithReasons() throws Exception {
        HttpResponse<byte[]> abc = get("/api/karte/region?welt=world&x=abc&z=0");
        assertEquals(400, abc.statusCode());
        assertTrue(new String(abc.body(), java.nio.charset.StandardCharsets.UTF_8).contains("Regionskoordinate x"));
        assertEquals(400, get("/api/karte/region?welt=world&x=99999999999&z=0").statusCode(), "kein int-Überlauf");
        assertEquals(400, get("/api/karte/region?welt=world&x=0").statusCode(), "z fehlt");
        assertEquals(400, get("/api/karte/region?welt=..&x=0&z=0").statusCode());
        assertEquals(404, get("/api/karte/region?welt=world&x=5&z=5").statusCode());
    }

    @Test
    void etagMatchingFollowsTheHttpRules() {
        assertTrue(WebServer.etagMatches("\"a\"", "\"a\""));
        assertTrue(WebServer.etagMatches("\"x\", \"a\"", "\"a\""));
        assertTrue(WebServer.etagMatches("W/\"a\"", "\"a\""), "schwache Kennung vom Proxy");
        assertTrue(WebServer.etagMatches("*", "\"a\""));
        assertFalse(WebServer.etagMatches("\"b\"", "\"a\""));
        assertFalse(WebServer.etagMatches(null, "\"a\""));
        assertFalse(WebServer.etagMatches("", "\"a\""));
    }

    @Test
    void boundedNumbersSayWhatIsWrong() throws Exception {
        assertEquals(-5, WebServer.bounded(" -5 ", -10, 10, "x"));
        Dashboard.UserError e = assertThrows(Dashboard.UserError.class, () -> WebServer.bounded("11", -10, 10, "Tage"));
        assertEquals(400, e.status);
        assertEquals("Tage: ganze Zahl von -10 bis 10.", e.getMessage());
        assertThrows(Dashboard.UserError.class, () -> WebServer.bounded(null, 0, 1, "x"));
        assertThrows(Dashboard.UserError.class, () -> WebServer.bounded("1e3", 0, 10_000, "x"));
    }

    @Test
    void regionTagNeedsAnExistingRegionAndAValidWorld() throws Exception {
        Weltkarte k = new Weltkarte(dir);
        assertEquals(404, assertThrows(Dashboard.UserError.class, () -> k.regionTag("world", 0, 0)).status);
        assertEquals(400, assertThrows(Dashboard.UserError.class, () -> k.regionTag("../x", 0, 0)).status);
        writeRegion(dir.resolve("plugins/Baumeister/minikarte/world/r.0.0.bin.gz"), 1);
        Matcher m = Pattern.compile("\"r[0-9a-f]+-[0-9a-f]+\"").matcher(k.regionTag("world", 0, 0));
        assertTrue(m.matches());
    }
}
