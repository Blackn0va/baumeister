package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Plugin aus GitHub einspielen (2026-12-13): nur die neueste Fassung von main, Prüfsumme und plugin.yml geprüft,
 * eingespielt über den bestehenden Plugin-Weg des Helfers, Neustart nur mit Vorlauf.
 */
class PluginEinspielenTest {

    @TempDir
    Path dir;

    /** Plugin-JAR über 10 KB (ungepackt), plugin.yml mit dem gegebenen Namen. */
    static byte[] plugin(String name, String filler) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            z.setLevel(0);
            z.putNextEntry(new ZipEntry("plugin.yml"));
            z.write(("name: " + name + "\nversion: 0.2.0\nmain: com.blackn0va.baumeister.Main\n")
                    .getBytes(StandardCharsets.UTF_8));
            z.putNextEntry(new ZipEntry("füllung.txt"));
            z.write(filler.repeat(12_000).getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    @Test
    void deploysOnlyTheLatestCheckedBaumeisterJarThroughTheHelper() throws Exception {
        byte[] jar = plugin("Baumeister", "neu");
        Map<String, String> reply = new ConcurrentHashMap<>();
        reply.put("/v1/ausbau/plugin/fassung", "{\"ok\":true,\"vorhanden\":true,\"artefakt\":42,\"commit\":\"be11a00\","
                + "\"nachricht\":\"feat: x\",\"zeit\":\"2026-12-13T18:00:00Z\",\"main\":\"be11a00\"}");
        reply.put("/v1/ausbau/plugin/holen", "{\"ok\":true,\"datei\":\"Baumeister-0.2.0.jar\",\"sha256\":\""
                + Dashboard.sha256(jar) + "\",\"jar_base64\":\"" + Base64.getEncoder().encodeToString(jar) + "\"}");
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
        s.createContext("/", ex -> {
            byte[] b = reply.getOrDefault(ex.getRequestURI().getPath(), "{\"ok\":false}").getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(reply.containsKey(ex.getRequestURI().getPath()) ? 200 : 404, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        s.start();
        try {
            Path plugins = Files.createDirectories(dir.resolve("mc/plugins"));
            Files.write(plugins.resolve("Baumeister-0.2.0.jar"), plugin("Baumeister", "alt"));
            Properties p = new Properties();
            p.setProperty("tls", "nein");
            p.setProperty("adresse", "127.0.0.1");
            p.setProperty("minecraft.ordner", dir.resolve("mc").toString());
            p.setProperty("zugang", dir.resolve("zugang").toString());
            p.setProperty("claude.adresse", "http://127.0.0.1:" + s.getAddress().getPort());
            Files.writeString(dir.resolve("claude-zugang"), "test-zugang");
            p.setProperty("claude.zugang", "datei:" + dir.resolve("claude-zugang"));
            ActionsTest.RecordingHelper helper = new ActionsTest.RecordingHelper();
            Dashboard d = new Dashboard(DashboardConfig.from(p, null), new TestClock(Instant.parse(
                    "2026-12-13T18:00:00Z")), (argv, t) -> new Commands.Result(0, ""), helper,
                    new Rcon("127.0.0.1", 1, "", Duration.ofSeconds(1)), new HostStats(dir, dir, List.of()));

            // Älteres Artefakt: abgelehnt, bevor überhaupt geholt wird.
            assertEquals(409, assertThrows(Dashboard.UserError.class, () -> d.deployPluginFromGitHub(41, -1, "t"))
                    .status);
            // Unsinniger Vorlauf: abgelehnt.
            assertEquals(400, assertThrows(Dashboard.UserError.class, () -> d.deployPluginFromGitHub(42, 5, "t"))
                    .status);
            assertTrue(helper.calls.isEmpty(), "nichts erreicht den Helfer");

            String r = d.deployPluginFromGitHub(42, -1, "t");
            assertTrue(r.contains("Baumeister 0.2.0 eingespielt") && r.contains("nächsten Neustart"), r);
            assertEquals("plugin einspielen Baumeister-0.2.0.jar - " + jar.length, helper.calls.get(0));
            assertArrayEquals(jar, helper.bodies.get(0));
            assertEquals(1, helper.calls.size(), "Vorlauf -1: kein Neustart geplant");
            try (var files = Files.list(dir)) {
                assertFalse(files.anyMatch(f -> f.getFileName().toString().startsWith("plugin-")), "Temp-JAR weg");
            }
            assertTrue(Files.readString(dir.resolve("eingespielt-plugin.properties")).contains("commit=be11a00"));

            // Prüfsumme falsch: nicht eingespielt.
            reply.put("/v1/ausbau/plugin/holen", reply.get("/v1/ausbau/plugin/holen")
                    .replace(Dashboard.sha256(jar), "0".repeat(64)));
            assertTrue(assertThrows(Dashboard.UserError.class, () -> d.deployPluginFromGitHub(42, -1, "t"))
                    .getMessage().contains("Prüfsumme"));
            // Fremdes Plugin unter Baumeister-Namen: nicht eingespielt.
            byte[] fremd = plugin("Fremd", "x");
            reply.put("/v1/ausbau/plugin/holen", "{\"ok\":true,\"datei\":\"Baumeister-0.2.0.jar\",\"sha256\":\""
                    + Dashboard.sha256(fremd) + "\",\"jar_base64\":\"" + Base64.getEncoder().encodeToString(fremd)
                    + "\"}");
            assertTrue(assertThrows(Dashboard.UserError.class, () -> d.deployPluginFromGitHub(42, -1, "t"))
                    .getMessage().contains("Kein Baumeister-Plugin"));
            // Dateiname mit Pfad: nicht eingespielt.
            reply.put("/v1/ausbau/plugin/holen", reply.get("/v1/ausbau/plugin/holen")
                    .replace("Baumeister-0.2.0.jar", "../x.jar"));
            assertThrows(Dashboard.UserError.class, () -> d.deployPluginFromGitHub(42, -1, "t"));
            assertEquals(1, helper.calls.size(), "keiner der Fehlfälle erreicht den Helfer");
        } finally {
            s.stop(0);
        }
    }

    @Test
    void routeNeedsConfirmationAndNamesAreStrict() {
        assertTrue(WebServer.needsConfirmation("ausbau/plugin-einspielen", Map.of()));
        assertTrue(WebServer.needsConfirmation("ausbau/mergen", Map.of()));
        assertTrue(Dashboard.PLUGIN_JAR.matcher("Baumeister-0.2.0.jar").matches());
        assertFalse(Dashboard.PLUGIN_JAR.matcher("baumeister-dashboard.jar").matches());
        assertFalse(Dashboard.PLUGIN_JAR.matcher("../Baumeister-0.2.0.jar").matches());
    }
}
