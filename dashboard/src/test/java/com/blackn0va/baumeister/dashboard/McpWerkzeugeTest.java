package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** MCP-Werkzeugregister 2026-12-06: Stufen, Hinweise, Netzwerkzeuge, Logsuche. */
class McpWerkzeugeTest {

    @TempDir
    Path dir;

    private static Json.Obj rpc(String json) throws Exception {
        return (Json.Obj) Json.parse(json, 8);
    }

    private static String call(McpEndpoint m, String scope, String tool, String args) throws Exception {
        return Json.write(m.handle(rpc("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\""
                + tool + "\",\"arguments\":" + args + "}}"), scope, "t", "https://dev01:8443"));
    }

    @Test
    void registryIsConsistentAndHintsMatchTheLevel() {
        McpEndpoint m = new McpEndpoint(null);
        List<McpEndpoint.Tool> all = m.tools();
        assertTrue(all.size() >= 50, "viele Werkzeuge: " + all.size());
        assertEquals(all.size(), all.stream().map(McpEndpoint.Tool::name).distinct().count(), "Namen eindeutig");
        for (McpEndpoint.Tool t : all) {
            assertTrue(t.name().matches("[a-z][a-z_]{2,40}"), "MCP-Name: " + t.name());
            if (t.kind() == 'D' || t.kind() == 'S') {
                assertTrue(t.level() >= 1, "Schreibendes/Zerstörerisches nie mit Stufe lesen: " + t.name());
            }
            Map<String, Object> d = t.describe();
            Map<?, ?> ann = (Map<?, ?>) d.get("annotations");
            assertEquals(t.kind() == 'D', ann.get("destructiveHint"), t.name());
            assertEquals(t.kind() == 'L' || t.kind() == 'N', ann.get("readOnlyHint"), t.name());
        }
        for (String critical : List.of("minecraft_neustart", "rechner_neustart", "pakete_einspielen",
                "plugin_einstellung_setzen", "relay_neustart")) {
            assertEquals(2, all.stream().filter(t -> t.name().equals(critical)).findFirst().orElseThrow().level(),
                    critical + " nur mit Stufe voll");
        }
    }

    @Test
    void listsAndCallsRespectTheScope() throws Exception {
        McpEndpoint m = new McpEndpoint(null);
        Json.Obj list = rpc("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}");
        int lesen = ((List<?>) ((Map<?, ?>) m.handle(list, "lesen", "t").get("result")).get("tools")).size();
        int verwalten = ((List<?>) ((Map<?, ?>) m.handle(list, "verwalten", "t").get("result")).get("tools")).size();
        int voll = ((List<?>) ((Map<?, ?>) m.handle(list, "voll", "t").get("result")).get("tools")).size();
        assertTrue(lesen < verwalten && verwalten < voll && voll == m.tools().size(), lesen + "/" + verwalten + "/" + voll);
        assertTrue(call(m, "verwalten", "minecraft_neustart", "{\"vorlauf_s\":0}").contains("braucht den Umfang voll"));
        assertTrue(call(m, "lesen", "konsole", "{\"befehl\":\"stop\"}").contains("braucht den Umfang verwalten"));
        assertTrue(call(m, "unbekannt", "konsole", "{\"befehl\":\"stop\"}").contains("braucht den Umfang"),
                "unbekannter Umfang = lesen (fail-closed)");
    }

    @Test
    void fullScopeRestartsGoThroughThePlannerAndHelper() throws Exception {
        Properties p = new Properties();
        p.setProperty("tls", "nein");
        p.setProperty("adresse", "127.0.0.1");
        ActionsTest.RecordingHelper helper = new ActionsTest.RecordingHelper();
        Dashboard dash = new Dashboard(DashboardConfig.from(p, null), new TestClock(Instant.parse(
                "2026-12-06T12:00:00Z")), (argv, t) -> new Commands.Result(0, ""), helper,
                new Rcon("127.0.0.1", 1, "", Duration.ofSeconds(1)), new HostStats(dir, dir, List.of()));
        McpEndpoint m = new McpEndpoint(dash);
        String r = call(m, "voll", "minecraft_neustart", "{\"vorlauf_s\":0}");
        assertTrue(r.contains("\"isError\":false"), r);
        assertEquals(List.of("dienst restart minecraft"), helper.calls);
        assertTrue(call(m, "voll", "minecraft_neustart", "{\"vorlauf_s\":99999}").contains("\"isError\":true"),
                "Vorlauf über 3600 s abgelehnt");
    }

    @Test
    void networkToolsAreValidatedAndThrottled() throws Exception {
        TestClock clock = new TestClock(Instant.parse("2026-12-06T12:00:00Z"));
        Netzwerk n = new Netzwerk(clock);
        assertThrows(Dashboard.UserError.class, () -> n.dns("http://x"));
        assertThrows(Dashboard.UserError.class, () -> n.port("a b", 80));
        assertThrows(Dashboard.UserError.class, () -> n.port("localhost", 70000));
        try (ServerSocket s = new ServerSocket(0, 10, InetAddress.getLoopbackAddress())) {
            assertEquals(true, n.port("127.0.0.1", s.getLocalPort()).get("offen"));
            assertEquals(429, assertThrows(Dashboard.UserError.class, () -> n.port("127.0.0.1", s.getLocalPort()))
                    .status, "gleiches Ziel binnen 5 s gebremst");
            clock.advance(Duration.ofSeconds(6));
            assertEquals(true, n.port("127.0.0.1", s.getLocalPort()).get("offen"));
        }
        HttpServer h = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 2);
        h.createContext("/", ex -> {
            ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            byte[] b = "hallo".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream o = ex.getResponseBody()) {
                o.write(b);
            }
        });
        h.start();
        try {
            Map<String, Object> r = n.http("http://127.0.0.1:" + h.getAddress().getPort() + "/");
            assertEquals(200, r.get("status"));
            assertEquals(5L, r.get("bytes"));
            assertTrue(((List<?>) r.get("fehlende_köpfe")).contains("content-security-policy"));
            assertFalse(((List<?>) r.get("fehlende_köpfe")).contains("x-content-type-options"));
        } finally {
            h.stop(0);
        }
        Netzwerk many = new Netzwerk(clock);
        for (int i = 0; i < Netzwerk.PER_MINUTE; i++) {
            many.admit("ziel" + i);
        }
        assertThrows(Dashboard.UserError.class, () -> many.admit("noch-eins"), "höchstens 20 je Minute");
    }

    @Test
    void logSearchFindsTextInLatestAndPackedLogs() throws Exception {
        Path logs = dir.resolve("logs");
        Files.createDirectories(logs);
        Files.writeString(logs.resolve("latest.log"), "[12:00] Alex joined the game\n[12:01] nichts\n");
        try (OutputStream o = new GZIPOutputStream(Files.newOutputStream(logs.resolve("2026-12-05-1.log.gz")))) {
            o.write("[09:00] alex left the game\n".getBytes(StandardCharsets.UTF_8));
        }
        Map<String, Object> r = LogSuche.search(logs, "ALEX", 7);
        assertEquals(2, ((List<?>) r.get("treffer")).size());
        assertEquals(1, ((List<?>) LogSuche.search(logs, "alex", 0).get("treffer")).size(), "0 Tage = nur latest");
        assertThrows(Dashboard.UserError.class, () -> LogSuche.search(logs, "ab", 7));
    }
}
