package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Verwaltungsschicht 2026-12-06: Einstellungs-Editor, Zugangszeichen, Plugin-Verwaltung, MCP, Helfer-Aktionen. */
class AdminLayerTest {

    @TempDir
    Path dir;

    private static final Path REPO_CONFIG = Path.of("..", "src", "main", "resources", "config.yml");

    @Test
    void editorReadsTheRealPluginConfigAndKeepsEverythingElse() throws Exception {
        List<String> lines = PluginAdmin.lines(Files.readAllBytes(REPO_CONFIG));
        List<YamlScalars.Entry> e = YamlScalars.parse(lines);
        assertTrue(e.size() > 100, "viele einfache Werte erkannt: " + e.size());
        YamlScalars.Entry an = e.stream().filter(x -> x.path().equals("stadtleben.an")).findFirst().orElseThrow();
        assertEquals("bool", an.type());
        assertEquals("false", an.value(), "Bewohner ab Werk aus");
        assertFalse(an.help().isEmpty(), "Kommentar darüber wird Erklärung");
        YamlScalars.Entry port = e.stream().filter(x -> x.path().equals("mods.download.port")).findFirst()
                .orElseThrow();
        assertEquals("ganz", port.type());

        List<String> changed = YamlScalars.set(lines, an, "true");
        List<String> diff = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (!lines.get(i).equals(changed.get(i))) {
                diff.add(changed.get(i));
            }
        }
        assertEquals(1, diff.size(), "genau eine Zeile geändert, alle Kommentare bleiben");
        assertTrue(diff.get(0).strip().startsWith("an: true"));
        assertEquals("true", YamlScalars.value(YamlScalars.parse(changed), "stadtleben.an").orElseThrow());

        assertThrows(IllegalArgumentException.class, () -> YamlScalars.set(lines, an, "ja"));
        assertThrows(IllegalArgumentException.class, () -> YamlScalars.set(lines, port, "25581; rm"));
    }

    @Test
    void textValuesAreQuotedAndCannotBreakTheLine() {
        List<String> lines = List.of("mods:", "  # Adresse", "  adresse: \"alt\"  # Kommentar", "  liste: [a, b]",
                "  zahl: 0.5", "  block:", "    - eins");
        List<YamlScalars.Entry> e = YamlScalars.parse(lines);
        assertEquals(List.of("mods.adresse", "mods.liste", "mods.zahl"), e.stream().map(YamlScalars.Entry::path)
                .toList(), "Blocklisten erscheinen nicht");
        List<String> out = YamlScalars.set(lines, e.get(0), "it's: #nicht kommentar");
        assertEquals("  adresse: 'it''s: #nicht kommentar'  # Kommentar", out.get(2));
        assertEquals("it's: #nicht kommentar", YamlScalars.parse(out).get(0).value());
        assertThrows(IllegalArgumentException.class, () -> YamlScalars.set(lines, e.get(0), "a\nb: c"));
        assertThrows(IllegalArgumentException.class, () -> YamlScalars.set(lines, e.get(1), "[a, b]\nx: y"));
        assertThrows(IllegalArgumentException.class, () -> YamlScalars.set(lines, e.get(1), "[*anker]"));
        assertEquals("  zahl: 2.0", YamlScalars.set(lines, e.get(2), "2").get(4));
    }

    private Path pluginTree() throws Exception {
        Path data = dir.resolve("mc/plugins/Baumeister");
        Files.createDirectories(data.resolve("modpaket"));
        Files.writeString(data.resolve("config.yml"), "stadtleben:\n  # Bewohner\n  an: false\nmods:\n  download:\n"
                + "    an: true\n    adresse: x.example\n    port: 25581\nfernverbindung:\n  knoten:\n    datei: "
                + dir.resolve("knoten.properties").toString().replace('\\', '/') + "\n");
        Files.writeString(dir.resolve("knoten.properties"), "# Kopf\nknoten.laptop=abcdef\n");
        Files.writeString(data.resolve("knoten-anmeldungen.properties"), "freund=123456\n");
        Files.writeString(data.resolve("knoten-statistik.properties"), "laptop=3,1,0,4500,90000,0\n");
        Files.writeString(data.resolve("modpaket/Baumeisterland-26.2-mods.txt"),
                "Kopfzeile\nvoicechat.jar\tModrinth\t2.6\tabc\nkaputt\n");
        Files.writeString(dir.resolve("status"), "app=gpu-pc seit=2026-12-06T12:00:00Z klasse=eigen max=2 laufend=1 "
                + "erledigt=5 leistung_tps=40.5 gemessen_bps=900 geraet=RTX_4080\napp=laptop seit=2026-12-06T12:01:00Z "
                + "klasse=knoten max=1 laufend=0 erledigt=2 leistung_tps=12.0 gemessen_bps=0 geraet=Arc\n");
        return dir.resolve("mc");
    }

    @Test
    void nodesAndModsAreReadFromThePluginFiles() throws Exception {
        PluginAdmin a = new PluginAdmin(pluginTree(), dir.resolve("status"), new ActionsTest.RecordingHelper(),
                c -> "ok");
        Map<String, Object> n = a.nodes();
        assertEquals(List.of("laptop"), n.get("freigegeben"));
        assertEquals(List.of("freund"), n.get("anmeldungen"));
        @SuppressWarnings("unchecked")
        Map<String, Object> sum = (Map<String, Object>) n.get("summe");
        assertEquals(2, sum.get("rechner"));
        assertEquals(1, sum.get("knoten"));
        assertEquals(52.5, sum.get("leistung_tps"));
        assertEquals("RTX 4080", ((Map<?, ?>) ((List<?>) n.get("verbunden")).get(0)).get("geraet"));
        Map<String, Object> m = a.mods();
        assertEquals("Kopfzeile", m.get("kopf"));
        assertEquals(1, ((List<?>) m.get("mods")).size());
        assertEquals(true, ((Map<?, ?>) m.get("download")).get("an"));
    }

    @Test
    void savingChecksBaseWritesThroughHelperAndRollsBackOnRejection() throws Exception {
        Path mc = pluginTree();
        ActionsTest.RecordingHelper helper = new ActionsTest.RecordingHelper();
        String[] answer = {"Konfiguration neu geladen."};
        List<String> console = new ArrayList<>();
        PluginAdmin a = new PluginAdmin(mc, dir.resolve("status"), helper, c -> {
            console.add(c);
            return answer[0];
        });
        String base = (String) a.settings().get("stand");
        Map<String, String> ch = new TreeMap<>(Map.of("stadtleben.an", "true"));
        assertEquals(409, assertThrows(Dashboard.UserError.class, () -> a.saveSettings("veraltet", ch, "t")).status);
        assertEquals(400, assertThrows(Dashboard.UserError.class, () -> a.saveSettings(base,
                Map.of("gibt.es.nicht", "1"), "t")).status);
        a.saveSettings(base, ch, "t");
        assertEquals(List.of("konfig schreiben " + helper.bodies.get(0).length), helper.calls);
        String written = new String(helper.bodies.get(0), StandardCharsets.UTF_8);
        assertTrue(written.contains("  an: true") && written.contains("# Bewohner"), written);
        assertEquals(List.of("bm neuladen"), console);

        answer[0] = "Ungültiges YAML in Zeile 3 – nichts geändert.";
        Dashboard.UserError rej = assertThrows(Dashboard.UserError.class, () -> a.saveSettings(base, ch, "t"));
        assertEquals(422, rej.status);
        assertEquals("konfig wiederherstellen", helper.calls.get(helper.calls.size() - 1));
    }

    @Test
    void nodeAndModActionsOnlyWithValidNames() throws Exception {
        List<String> console = new ArrayList<>();
        PluginAdmin a = new PluginAdmin(pluginTree(), dir.resolve("status"), new ActionsTest.RecordingHelper(), c -> {
            console.add(c);
            return "ok";
        });
        a.nodeAction("freigeben", "laptop", "t");
        a.modLink("Alex", "t");
        assertThrows(Dashboard.UserError.class, () -> a.nodeAction("freigeben", "laptop; op Eve", "t"));
        assertThrows(Dashboard.UserError.class, () -> a.nodeAction("löschen", "laptop", "t"));
        assertThrows(Dashboard.UserError.class, () -> a.modLink("Alex op", "t"));
        assertThrows(Dashboard.UserError.class, () -> a.quick("op Eve", "t"));
        assertEquals(List.of("bm knoten freigeben laptop", "mods link Alex"), console);
    }

    @Test
    void deviceTokensRotateAndReuseKillsTheDevice() throws Exception {
        TestClock clock = new TestClock(Instant.parse("2026-12-06T12:00:00Z"));
        TokenStore s = new TokenStore(dir.resolve("z"), clock);
        String first = s.issue("gerät", "Handy", "", Duration.ofDays(90));
        var r1 = s.rotateDevice(first).orElseThrow();
        String second = r1.getValue();
        assertTrue(s.rotateDevice(first).isEmpty(), "altes Zeichen gilt nicht mehr");
        assertTrue(s.rotateDevice(second).isEmpty(), "Wiederverwendung erkannt: auch das aktuelle ist weg");
        String a = s.issue("gerät", "PC", "", Duration.ofDays(90));
        clock.advance(Duration.ofDays(91));
        assertTrue(s.rotateDevice(a).isEmpty(), "nach 90 Tagen abgelaufen");
        String m = s.issue("mcp", "Claude Code", "lesen", null);
        assertTrue(s.check("mcp", m).isPresent());
        assertTrue(s.check("gerät", m).isEmpty(), "MCP-Zeichen ist kein Gerätezeichen");
        // Aus der Datei neu geladen: gilt weiter, Klartext steht nicht drin.
        TokenStore again = new TokenStore(dir.resolve("z"), clock);
        assertTrue(again.check("mcp", m).isPresent());
        assertFalse(Files.readString(dir.resolve("z")).contains(m));
        String id = (String) again.list("mcp").get(0).get("kennung");
        assertTrue(again.revoke("mcp", id));
        assertTrue(again.check("mcp", m).isEmpty());
    }

    @Test
    void mcpListsOnlyToolsOfTheScopeAndRefusesAdminToolsForReaders() throws Exception {
        Json.Obj list = (Json.Obj) Json.parse("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}", 8);
        McpEndpoint mcp = new McpEndpoint(null);
        String reader = Json.write(mcp.handle(list, "lesen", "t"));
        assertTrue(reader.contains("server_status") && !reader.contains("konsole"), reader);
        assertTrue(Json.write(mcp.handle(list, "verwalten", "t")).contains("\"konsole\""));
        Json.Obj call = (Json.Obj) Json.parse("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":"
                + "{\"name\":\"konsole\",\"arguments\":{\"befehl\":\"stop\"}}}", 8);
        String refused = Json.write(mcp.handle(call, "lesen", "t"));
        assertTrue(refused.contains("\"error\"") && refused.contains("verwalten"), refused);
        Json.Obj init = (Json.Obj) Json.parse("{\"jsonrpc\":\"2.0\",\"id\":0,\"method\":\"initialize\",\"params\":"
                + "{\"protocolVersion\":\"2025-06-18\"}}", 8);
        assertTrue(Json.write(mcp.handle(init, "lesen", "t")).contains("\"protocolVersion\":\"2025-06-18\""));
        assertEquals(null, mcp.handle((Json.Obj) Json.parse("{\"jsonrpc\":\"2.0\",\"method\":"
                + "\"notifications/initialized\"}", 8), "lesen", "t"));
    }

    // ---------------------------------------------------------------- Helfer: Konfiguration und Schlüssel

    private static String helper(Path dir, byte[] input, Map<String, String> env) throws Exception {
        Path script = Path.of("deploy", "baumeister-dashboard-helfer").toAbsolutePath();
        Path in = dir.resolve("eingabe");
        Files.write(in, input);
        ProcessBuilder pb = new ProcessBuilder("bash", script.toString()).redirectErrorStream(true)
                .redirectInput(in.toFile());
        pb.environment().put("BAUMEISTER_HELFER_PROBELAUF", "1");
        pb.environment().putAll(env);
        Process pr;
        try {
            pr = pb.start();
        } catch (java.io.IOException e) {
            Assumptions.abort("bash fehlt");
            throw e;
        }
        String out = new String(pr.getInputStream().readAllBytes(), StandardCharsets.UTF_8).replace("\r", "");
        assertTrue(pr.waitFor(20, TimeUnit.SECONDS));
        return out;
    }

    private static byte[] cat(String line, byte[] body) {
        byte[] l = (line + "\n").getBytes(StandardCharsets.US_ASCII);
        byte[] out = new byte[l.length + body.length];
        System.arraycopy(l, 0, out, 0, l.length);
        System.arraycopy(body, 0, out, l.length, body.length);
        return out;
    }

    @Test
    void helperWritesConfigOnlyWithExactValidPayloadAndRestores() throws Exception {
        Path cfg = dir.resolve("plug/config.yml");
        Files.createDirectories(cfg.getParent());
        Files.writeString(cfg, "alt: 1\n");
        Map<String, String> env = Map.of("BAUMEISTER_PLUGIN_KONFIG", cfg.toString().replace('\\', '/'));
        byte[] fresh = "neu: 2\näöü: ja\n".getBytes(StandardCharsets.UTF_8);
        assertTrue(helper(dir, cat("konfig schreiben " + fresh.length, fresh), env).endsWith("#ende 0\n"));
        assertEquals("neu: 2\näöü: ja\n", Files.readString(cfg, StandardCharsets.UTF_8));
        assertTrue(helper(dir, cat("konfig schreiben 999", fresh), env).endsWith("#ende 2\n"), "zu kurz");
        byte[] latin1 = "x: ä\n".getBytes(StandardCharsets.ISO_8859_1);
        assertTrue(helper(dir, cat("konfig schreiben " + latin1.length, latin1), env).endsWith("#ende 2\n"),
                "kein UTF-8");
        assertTrue(helper(dir, cat("konfig schreiben 600000", fresh), env).endsWith("#ende 2\n"), "zu groß");
        assertEquals("neu: 2\näöü: ja\n", Files.readString(cfg, StandardCharsets.UTF_8), "nichts kaputt");
        assertTrue(helper(dir, cat("konfig wiederherstellen", new byte[0]), env).endsWith("#ende 0\n"));
        assertEquals("alt: 1\n", Files.readString(cfg, StandardCharsets.UTF_8));
    }

    @Test
    void helperStoresOnlyWellFormedClaudeKeys() throws Exception {
        Path key = dir.resolve("claude/api.key");
        Map<String, String> env = Map.of("BAUMEISTER_CLAUDE_SCHLUESSEL", key.toString().replace('\\', '/'));
        byte[] good = ("sk-ant-api03-" + "A".repeat(40)).getBytes(StandardCharsets.US_ASCII);
        String out = helper(dir, cat("claude schluessel " + good.length, good) /* umlaut-ok */, env);
        assertTrue(out.endsWith("#ende 0\n"), out);
        assertFalse(out.contains("sk-ant"), "Schlüssel nie in der Ausgabe");
        assertEquals(new String(good, StandardCharsets.US_ASCII), Files.readString(key));
        byte[] bad = ("sk-ant-" + "A".repeat(30) + "\nrm -rf /").getBytes(StandardCharsets.US_ASCII);
        assertTrue(helper(dir, cat("claude schluessel " + bad.length, bad), env).endsWith("#ende 2\n"));
        byte[] other = "ghp_".concat("A".repeat(40)).getBytes(StandardCharsets.US_ASCII);
        assertTrue(helper(dir, cat("claude schluessel " + other.length, other), env).endsWith("#ende 2\n"));
        assertEquals(new String(good, StandardCharsets.US_ASCII), Files.readString(key), "alter Schlüssel bleibt");
        assertTrue(helper(dir, cat("claude schluessel-entfernen", new byte[0]), env).endsWith("#ende 0\n"));
        assertEquals("", Files.readString(key));
    }
}
