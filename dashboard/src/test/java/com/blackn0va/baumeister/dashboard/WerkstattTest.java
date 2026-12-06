package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Werkstatt 2026-12-06: Notizen, Aufgaben, Ablage, Erreichbarkeit. */
class WerkstattTest {

    @TempDir
    Path dir;
    private final TestClock clock = new TestClock(Instant.parse("2026-12-06T12:00:00Z"));

    @Test
    void notesAreStoredWithBackupsAndSearchable() throws Exception {
        Werkstatt w = new Werkstatt(dir, clock);
        w.writeNote("streamwizard", "Release 1.4", "# Release\nYubiKey nicht vergessen", false);
        clock.advance(Duration.ofSeconds(1));
        w.writeNote("streamwizard", "Release 1.4", "Changelog prüfen", true);
        assertEquals("# Release\nYubiKey nicht vergessen\nChangelog prüfen", w.readNote("streamwizard", "Release 1.4"));
        assertEquals(1, w.noteList().size());
        try (var s = Files.list(dir.resolve("notizen/streamwizard"))) {
            assertTrue(s.anyMatch(p -> p.getFileName().toString().startsWith("Release 1.4.md.alt-")),
                    "alte Fassung bleibt als Sicherung");
        }
        List<Map<String, Object>> hits = w.search("yubikey");
        assertEquals(1, hits.size());
        assertEquals(2, hits.get(0).get("zeile"));
        assertTrue(w.deleteNote("streamwizard", "Release 1.4"));
        assertEquals(0, w.noteList().size(), "gelöscht heißt: nur noch als Sicherung da");
    }

    @Test
    void noteNamesCannotEscapeTheFolder() throws Exception {
        Werkstatt w = new Werkstatt(dir, clock);
        for (String[] bad : List.of(new String[] {"../etc", "x"}, new String[] {"streamwizard", "../../passwd"},
                new String[] {"streamwizard", "a/b"}, new String[] {"Großbuchstaben", "x"},
                new String[] {"streamwizard", ".versteckt"})) {
            assertThrows(Dashboard.UserError.class, () -> w.writeNote(bad[0], bad[1], "x", false), String.join("/", bad));
        }
        assertThrows(Dashboard.UserError.class, () -> w.writeNote("sw", "gross", "x".repeat(Werkstatt.MAX_NOTE + 1),
                false));
    }

    @Test
    void tasksMoveThroughStatesAndSurviveRestart() throws Exception {
        Werkstatt w = new Werkstatt(dir, clock);
        Map<String, Object> a = w.addTask("streamwizard", "OBS-Plugin für macOS bauen", "arm64", "hoch");
        long id = (Long) a.get("id");
        w.updateTask(id, "läuft", null, null, null);
        assertThrows(Dashboard.UserError.class, () -> w.updateTask(id, "fertig", null, null, null));
        assertThrows(Dashboard.UserError.class, () -> w.addTask("streamwizard", "  ", null, null));
        assertThrows(Dashboard.UserError.class, () -> w.addTask("streamwizard", "x", null, "dringend"));
        Werkstatt again = new Werkstatt(dir, clock);
        assertEquals("läuft", again.tasks("streamwizard").get(0).get("status"));
        assertEquals(id + 1, (Long) again.addTask("minecraft", "zweite", null, null).get("id"), "Kennung zählt weiter");
        assertTrue(again.deleteTask(id));
        assertEquals(1, again.tasks(null).size());
    }

    @Test
    void brokenTaskFileIsSetAsideNotOverwritten() throws Exception {
        Files.writeString(dir.resolve("aufgaben.json"), "[{kaputt");
        Werkstatt w = new Werkstatt(dir, clock);
        assertEquals(0, w.tasks(null).size());
        try (var s = Files.list(dir)) {
            assertTrue(s.anyMatch(p -> p.getFileName().toString().startsWith("aufgaben.json.kaputt-")));
        }
    }

    private static InputStream bytes(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void uploadTokenIsSingleUseAndHashIsRight() throws Exception {
        Ablage a = new Ablage(dir.resolve("ablage"), clock, 1024, 4096);
        String t = a.prepare("streamwizard", "StreamWizard-Setup-1.4.2.exe", "1.4.2", "Testbau");
        Map<String, Object> item = a.receive(t, bytes("hallo"));
        assertEquals("d3751d33f9cd5049c4af2b462735457e4d3baf130bcbb87f389e349fbaeb20b9", item.get("sha256"));
        assertThrows(Dashboard.UserError.class, () -> a.receive(t, bytes("nochmal")), "Zeichen verbraucht");
        String id = (String) item.get("id");
        String dl = a.downloadToken(id);
        var hit = a.byToken(dl).orElseThrow();
        assertEquals("hallo", Files.readString(hit.getValue()));
        clock.advance(Duration.ofMinutes(61));
        assertTrue(a.byToken(dl).isEmpty(), "Download-Link nach 1 h ungültig");
        Ablage again = new Ablage(dir.resolve("ablage"), clock, 1024, 4096);
        assertEquals(1, again.list().size(), "Verzeichnis übersteht Neustart");
        assertTrue(again.delete(id));
        assertFalse(Files.exists(hit.getValue()));
    }

    @Test
    void uploadLimitsAndNamesAreEnforced() throws Exception {
        Ablage a = new Ablage(dir.resolve("ablage"), clock, 10, 15);
        assertThrows(Dashboard.UserError.class, () -> a.prepare("streamwizard", "../x.exe", null, null));
        assertThrows(Dashboard.UserError.class, () -> a.prepare("streamwizard", "a/b.exe", null, null));
        assertThrows(Dashboard.UserError.class, () -> a.prepare("streamwizard", "ok.exe", "1.0; rm", null));
        String big = a.prepare("streamwizard", "gross.bin", null, null);
        assertEquals(413, assertThrows(Dashboard.UserError.class, () -> a.receive(big, bytes("x".repeat(11)))).status);
        a.receive(a.prepare("streamwizard", "a.bin", null, null), bytes("1234567890"));
        String more = a.prepare("streamwizard", "b.bin", null, null);
        assertEquals(507, assertThrows(Dashboard.UserError.class, () -> a.receive(more, bytes("123456"))).status);
        String old = a.prepare("streamwizard", "c.bin", null, null);
        clock.advance(Duration.ofMinutes(16));
        assertThrows(Dashboard.UserError.class, () -> a.receive(old, bytes("1")), "Upload-Zeichen nach 15 min weg");
        assertEquals(1, a.list().size());
    }

    @Test
    void reachabilityAcceptsOnlyCleanHttpUrlsAndMeasures() throws Exception {
        Erreichbarkeit e = new Erreichbarkeit(dir.resolve("e.json"), clock);
        assertThrows(Dashboard.UserError.class, () -> e.add("x", "file:///etc/passwd", 15));
        assertThrows(Dashboard.UserError.class, () -> e.add("x", "https://user:pw@example.org/", 15));
        assertThrows(Dashboard.UserError.class, () -> e.add("x", "https://example.org/", 1), "mindestens 5 min");
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
        s.createContext("/", ex -> {
            ex.sendResponseHeaders(ex.getRequestURI().getPath().equals("/kaputt") ? 503 : 200, -1);
            ex.close();
        });
        s.start();
        try {
            String base = "http://127.0.0.1:" + s.getAddress().getPort();
            assertEquals(true, e.probe(base + "/").get("ok"));
            assertEquals(503, e.probe(base + "/kaputt").get("status"));
            assertEquals(false, e.probe("http://127.0.0.1:1/").get("ok"));
            e.add("Testdienst", base + "/", 5);
            assertEquals(1, new Erreichbarkeit(dir.resolve("e.json"), clock).status().size(), "Ziel gespeichert");
        } finally {
            s.stop(0);
        }
    }

    @Test
    void mcpOffersWorkshopToolsByScopeAndGivesACurlCommand() throws Exception {
        Workshop shop = new Workshop(new Werkstatt(dir, clock), new Ablage(dir.resolve("ablage"), clock, 1024, 4096),
                new Erreichbarkeit(dir.resolve("e.json"), clock));
        McpEndpoint mcp = new McpEndpoint(null, shop);
        Json.Obj list = (Json.Obj) Json.parse("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}", 8);
        String reader = Json.write(mcp.handle(list, "lesen", "t"));
        assertTrue(reader.contains("notiz_lesen") && reader.contains("ablage_liste") && !reader.contains(
                "notiz_schreiben") && !reader.contains("ki_claude"), reader);
        Json.Obj up = (Json.Obj) Json.parse("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":"
                + "{\"name\":\"ablage_hochladen\",\"arguments\":{\"projekt\":\"streamwizard\",\"name\":\"a.jar\","
                + "\"version\":\"1.0\"}}}", 8);
        String answer = Json.write(mcp.handle(up, "verwalten", "t", "https://dev01:8443"));
        assertTrue(answer.contains("curl -k -T \\\"a.jar\\\" https://dev01:8443/ablage/hochladen/"), answer);
        Json.Obj write = (Json.Obj) Json.parse("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":"
                + "{\"name\":\"notiz_schreiben\",\"arguments\":{\"projekt\":\"sw\",\"name\":\"n\",\"text\":\"x\"}}}", 8);
        assertTrue(Json.write(mcp.handle(write, "lesen", "t")).contains("verwalten"), "Lesen darf nicht schreiben");
        assertTrue(Json.write(mcp.handle(write, "verwalten", "t")).contains("\"isError\":false"));
        assertEquals("x", shop.werkstatt().readNote("sw", "n"));
    }
}
