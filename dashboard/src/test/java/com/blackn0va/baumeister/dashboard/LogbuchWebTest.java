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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Logbuch Ende zu Ende über HTTP (2026-12-16): Jede ändernde Anfrage steht mit Ergebnis darin, Anmeldungen und
 * abgewiesene Zugänge auch – und kein Geheimnis, das dabei über die Leitung ging.
 */
class LogbuchWebTest {

    private static final String PASSWORD = "Test-Passwort-123";

    @TempDir
    Path dir;
    private WebServer web;
    private Logbuch logbuch;
    private ActionsTest.RecordingHelper helper;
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
        helper = new ActionsTest.RecordingHelper();
        Dashboard dash = new Dashboard(cfg, clock, (argv, t) -> new Commands.Result(0, ""), helper,
                new Rcon("127.0.0.1", 1, "", Duration.ofSeconds(1)), new HostStats(dir, dir, List.of(dir)));
        Workshop shop = new Workshop(new Werkstatt(dir, clock), new Ablage(dir.resolve("ablage"), clock, 1 << 20,
                1 << 22), new Erreichbarkeit(dir.resolve("e.json"), clock));
        web = new WebServer(cfg, dash, new Sessions(clock, cfg.sessionIdle(), cfg.sessionMax(), 20),
                new LoginThrottle(clock), new TokenStore(dir.resolve("zeichen.properties"), clock), shop);
        logbuch = new Logbuch(dir.resolve(Logbuch.DATEI), clock);
        web.logbuch(logbuch);
        web.start();
        base = "http://127.0.0.1:" + web.port();
    }

    @AfterEach
    void stop() {
        web.stop();
    }

    private record Login(String cookie, String csrf) {
    }

    private HttpResponse<String> post(String route, Login l, String... kv) throws Exception {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < kv.length; i += 2) {
            body.append(body.length() > 0 ? "&" : "").append(URLEncoder.encode(kv[i], StandardCharsets.UTF_8))
                    .append('=').append(URLEncoder.encode(kv[i + 1], StandardCharsets.UTF_8));
        }
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + "/api/" + URLEncoder.encode(route,
                StandardCharsets.UTF_8).replace("%2F", "/"))).header("Content-Type",
                "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        if (l != null) {
            b.header("Cookie", l.cookie);
            if (l.csrf != null) {
                b.header("X-CSRF-Token", l.csrf);
            }
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String pathAndQuery, Login l) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + "/api/" + pathAndQuery)).header("Cookie", l.cookie)
                .GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private Login login() throws Exception {
        HttpResponse<String> r = post("anmelden", null, "passwort", PASSWORD);
        assertEquals(200, r.statusCode(), r.body());
        String c = r.headers().firstValue("Set-Cookie").orElseThrow();
        Matcher m = Pattern.compile("\"csrf\":\"([^\"]+)\"").matcher(r.body());
        assertTrue(m.find());
        return new Login(c.substring(0, c.indexOf(';')), m.group(1));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> einträge() {
        return (List<Map<String, Object>>) logbuch.liste(500, null, null, false).get("einträge");
    }

    private Map<String, Object> letzter(String aktion) {
        return einträge().stream().filter(e -> aktion.equals(e.get("aktion"))).findFirst().orElseThrow(
                () -> new AssertionError("kein Eintrag „" + aktion + "“ in " + einträge()));
    }

    /**
     * Gegenprobe 2026-12-16: protokolliere() aus handle() entfernt → kein Eintrag für dienst/spieler/passwort (rot);
     * Feldwerte ungefiltert ins Logbuch → das Passwort stand in der Datei (rot).
     */
    @Test
    void everyChangingRequestIsLoggedWithItsResultAndWithoutSecrets() throws Exception {
        assertEquals(401, post("anmelden", null, "passwort", "falsch-falsch-falsch").statusCode());
        Login l = login();
        assertEquals("abgelehnt", einträge().get(1).get("ergebnis"), "Fehlversuch steht drin");
        assertEquals("ok", letzter("anmeldung").get("ergebnis"));
        assertEquals("art=passwort", letzter("anmeldung").get("details"));
        assertEquals("web", letzter("anmeldung").get("weg"));

        assertEquals(200, post("dienst", l, "dienst", "baumeister-relay", "aktion", "restart").statusCode());
        Map<String, Object> dienst = letzter("dienst");
        assertEquals("ok", dienst.get("ergebnis"));
        assertEquals("dienst=baumeister-relay aktion=restart", dienst.get("details"));
        assertEquals("127.0.0.1 (passwort)", dienst.get("wer"));

        assertEquals(400, post("spieler", l, "aktion", "kick", "name", "kein name").statusCode());
        Map<String, Object> kick = letzter("spieler");
        assertEquals("abgelehnt", kick.get("ergebnis"));
        assertEquals(400L, kick.get("status"));
        assertEquals("Ungültiger Spielername.", kick.get("meldung"), "mit dem Grund der Ablehnung");

        assertEquals(409, post("konsole", l, "befehl", "say hallo").statusCode(), "RCON ist im Test nicht eingerichtet");
        assertEquals("befehl=say hallo", letzter("konsole").get("details"));

        assertEquals(403, post("passwort", l, "alt", "Altes-Geheimnis-99", "neu", "Neues-Geheimnis-99").statusCode());
        assertEquals("", letzter("passwort").get("details"));
        assertEquals("abgelehnt", letzter("passwort").get("ergebnis"));

        assertEquals(200, post("werkstatt/notiz", l, "projekt", "dev01", "name", "Plan", "text",
                "Notiz-Inhalt-nicht-im-Logbuch").statusCode());
        assertTrue(einträge().stream().noneMatch(e -> "werkstatt/notiz".equals(e.get("aktion"))), "Notizen sind leise");

        HttpResponse<String> neu = post("konto/mcp-neu", l, "name", "Claude Code", "umfang", "verwalten");
        assertEquals(200, neu.statusCode(), neu.body());
        Matcher z = Pattern.compile("\"zeichen\":\"([^\"]+)\"").matcher(neu.body());
        assertTrue(z.find());
        assertEquals("name=Claude Code umfang=verwalten", letzter("konto/mcp-neu").get("details"));

        assertEquals(404, post("gibt-es-nicht", l, "x", "y").statusCode());
        assertEquals("abgelehnt", letzter("gibt-es-nicht").get("ergebnis"), "auch Unbekanntes mit gültiger Sitzung");

        assertEquals(200, post("abmelden", l).statusCode());
        assertEquals("ok", letzter("abmelden").get("ergebnis"));

        String datei = Files.readString(dir.resolve(Logbuch.DATEI), StandardCharsets.UTF_8);
        for (String geheim : List.of(PASSWORD, "falsch-falsch-falsch", "Altes-Geheimnis-99", "Neues-Geheimnis-99",
                "Notiz-Inhalt-nicht-im-Logbuch", z.group(1), l.csrf, l.cookie.substring(l.cookie.indexOf('=') + 1))) {
            assertFalse(datei.contains(geheim), "Geheimnis im Logbuch: " + geheim);
        }
        assertEquals(true, logbuch.prüfen().get("ok"));
    }

    @Test
    void rejectedCsrfAndMcpAccessAreLoggedOncePerMinuteNotPerAttempt() throws Exception {
        Login l = login();
        int vorher = einträge().size();
        for (int i = 0; i < 5; i++) {
            assertEquals(403, post("dienst", new Login(l.cookie, "falsches-zeichen"), "dienst", "baumeister-relay",
                    "aktion", "restart").statusCode());
        }
        assertEquals(List.of(), helper.calls, "nichts davon wurde ausgeführt");
        assertEquals(vorher + 1, einträge().size(), "fünf Versuche, ein Eintrag");
        assertEquals("abgelehnt", letzter("csrf").get("ergebnis"));

        String rpc = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
        for (int i = 0; i < 5; i++) {
            assertEquals(401, http.send(HttpRequest.newBuilder(URI.create(base + "/mcp")).header("Authorization",
                    "Bearer " + "x".repeat(43)).POST(HttpRequest.BodyPublishers.ofString(rpc)).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
        }
        assertEquals(vorher + 2, einträge().size());
        Map<String, Object> mcp = letzter("mcp_zugang");
        assertEquals("mcp", mcp.get("weg"));
        assertTrue(String.valueOf(mcp.get("meldung")).contains("ungültigem Zeichen"), String.valueOf(mcp));
        assertFalse(Files.readString(dir.resolve(Logbuch.DATEI), StandardCharsets.UTF_8).contains("x".repeat(43)));
    }

    @Test
    void writingMcpToolsAreLoggedAndReadingOnesAreNot() throws Exception {
        Login l = login();
        HttpResponse<String> neu = post("konto/mcp-neu", l, "name", "Agent", "umfang", "verwalten");
        Matcher z = Pattern.compile("\"zeichen\":\"([^\"]+)\"").matcher(neu.body());
        assertTrue(z.find(), neu.body());
        for (String call : List.of(
                "{\"name\":\"spieler_aktion\",\"arguments\":{\"aktion\":\"kick\",\"name\":\"Alex\"}}",
                "{\"name\":\"minecraft_status\",\"arguments\":{}}",
                "{\"name\":\"notiz_schreiben\",\"arguments\":{\"projekt\":\"dev01\",\"name\":\"n\",\"text\":\"geheim-im-text\"}}",
                "{\"name\":\"logbuch\",\"arguments\":{\"anzahl\":5,\"pruefen\":true}}")) {  // umlaut-ok: MCP-Namen nur [a-z_]
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/mcp"))
                    .header("Authorization", "Bearer " + z.group(1)).POST(HttpRequest.BodyPublishers.ofString(
                            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":" + call + "}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, r.statusCode(), r.body());
            if (call.contains("\"logbuch\"")) {
                assertTrue(r.body().contains("spieler_aktion") && r.body().contains("\"kette\":{\"ok\":true"),
                        "Werkzeug liefert Einträge und Kette: " + r.body());
            }
        }
        Map<String, Object> kick = letzter("spieler_aktion");
        assertEquals("mcp:Agent", kick.get("wer"));
        assertEquals("aktion=kick name=Alex", kick.get("details"));
        assertEquals("abgelehnt", kick.get("ergebnis"), "RCON fehlt im Test – das Ergebnis steht dabei");
        assertTrue(einträge().stream().noneMatch(e -> List.of("minecraft_status", "notiz_schreiben", "logbuch")
                .contains(e.get("aktion"))), "Lesen und Arbeitsmittel bleiben draußen");
        assertFalse(Files.readString(dir.resolve(Logbuch.DATEI), StandardCharsets.UTF_8).contains("geheim-im-text"));
    }

    @Test
    void thePageReadsFiltersAndVerifiesTheLog() throws Exception {
        Login l = login();
        post("dienst", l, "dienst", "baumeister-relay", "aktion", "restart");
        post("spieler", l, "aktion", "kick", "name", "kein name");
        HttpResponse<String> alle = get("logbuch", l);
        assertEquals(200, alle.statusCode(), alle.body());
        assertTrue(alle.body().contains("\"aktion\":\"dienst\"") && alle.body().contains("\"aktion\":\"anmeldung\""));
        assertFalse(alle.body().contains("\"vor\"") || alle.body().contains("\"hash\""), "Kettenfelder bleiben im Dienst");
        HttpResponse<String> nur = get("logbuch?" + URLEncoder.encode("auffällig", StandardCharsets.UTF_8) + "=ja", l);
        assertTrue(nur.body().contains("\"aktion\":\"spieler\"") && !nur.body().contains("\"aktion\":\"dienst\""),
                nur.body());
        assertTrue(get("logbuch?suche=relay", l).body().contains("\"treffer\":1"));
        assertEquals(400, get("logbuch?anzahl=99999", l).statusCode());
        String prüfen = "logbuch/" + URLEncoder.encode("prüfen", StandardCharsets.UTF_8);
        assertTrue(get(prüfen, l).body().contains("\"ok\":true,\"kette\":{\"ok\":true"), get(prüfen, l).body());
        assertTrue(get("test/sicherheit", l).body().contains("Logbuch lückenlos"));

        Path datei = dir.resolve(Logbuch.DATEI);
        Files.writeString(datei, Files.readString(datei, StandardCharsets.UTF_8).replace("baumeister-relay",
                "minecraft"), StandardCharsets.UTF_8);
        String danach = get(prüfen, l).body();
        assertTrue(danach.contains("\"kette\":{\"ok\":false") && danach.contains("verändert"), danach);
        assertEquals(401, http.send(HttpRequest.newBuilder(URI.create(base + "/api/logbuch")).GET().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode(), "ohne Anmeldung kein Logbuch");
    }
}
