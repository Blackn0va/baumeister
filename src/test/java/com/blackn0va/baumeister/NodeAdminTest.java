package com.blackn0va.baumeister;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Rechenknoten im Plugin (Vertrag v014, AK-48): Freigaberegel, Kopf ans Relay, Knotendatei, Statusdatei. */
class NodeAdminTest {

    private static final String PIN = "sha256:" + "ab".repeat(32);
    private static final String PIN2 = "sha256:" + "cd".repeat(32);

    @Test
    void onlyPlayersWithoutAdminOrDangerousRightsAreOpenToNodes() {
        BuildRights plain = BuildRights.player(false, false, false, false, true);
        BuildRights contents = BuildRights.player(true, false, false, true, true);
        BuildRights dangerous = BuildRights.player(true, true, false, false, true);
        BuildRights commands = BuildRights.player(false, false, true, false, true);
        assertTrue(BuildService.openToNodes(true, true, false, plain));
        assertTrue(BuildService.openToNodes(true, true, false, contents), "Kisteninhalte sind kein Grund");
        assertFalse(BuildService.openToNodes(true, true, true, plain), "Admin nie");
        assertFalse(BuildService.openToNodes(true, true, false, dangerous), "TNT/Lava-Recht nie");
        assertFalse(BuildService.openToNodes(true, true, false, commands), "Befehlsblock-Recht nie");
        assertFalse(BuildService.openToNodes(true, false, false, BuildRights.CONSOLE), "Konsole nie");
        assertFalse(BuildService.openToNodes(true, false, false, BuildRights.OFFLINE), "Befehlsblock/fremd nie");
        assertFalse(BuildService.openToNodes(false, true, false, plain), "abgeschaltet");
        assertFalse(BuildService.openToNodes(true, true, false, null));
    }

    private static Settings settings(URI url) {
        return new Settings("Baumeister", url, Duration.ofSeconds(10), 512, 0.4, 1, 2, 1000, 64, 3, "stone",
                false, 5, false, 12, 0, 0, 60, com.blackn0va.baumeister.plan.PlanReview.LintMode.STRICT);
    }

    @Test
    void openRequestCarriesTheNodeHeaderOthersDoNot() {
        LlmClient c = new LlmClient(settings(URI.create("http://127.0.0.1:18080/v1/chat/completions")),
                new JsonObject(), new long[0]);
        HttpRequest open = c.request(List.of(LlmClient.message("user", "Haus")), 100, true);
        HttpRequest closed = c.request(List.of(LlmClient.message("user", "Haus")), 100, false);
        assertEquals(Optional.of("offen"), open.headers().firstValue("X-Baumeister-Knoten"));
        assertEquals(Optional.empty(), closed.headers().firstValue("X-Baumeister-Knoten"));
    }

    @Test
    void completeSendsTheHeaderOnTheWire() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>("fehlt");
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            seen.set(String.valueOf(ex.getRequestHeaders().getFirst("X-Baumeister-Knoten")));
            byte[] b = "{\"choices\":[{\"message\":{\"content\":\"{}\"},\"finish_reason\":\"stop\"}]}"
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        try {
            URI url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions");
            LlmClient c = new LlmClient(settings(url), new JsonObject(), new long[0]);
            c.complete(List.of(LlmClient.message("user", "Haus")), true).get(10, TimeUnit.SECONDS);
            assertEquals("offen", seen.get());
            c.complete(List.of(LlmClient.message("user", "Haus"))).get(10, TimeUnit.SECONDS);
            assertEquals("null", seen.get(), "ohne Freigabe kein Kopf");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void fingerprintsAreNormalizedOrRejected() {
        assertEquals(Optional.of(PIN), NodeAdmin.normalizePin(PIN));
        assertEquals(Optional.of(PIN), NodeAdmin.normalizePin("  SHA256:" + "AB".repeat(32) + " "));
        assertEquals(Optional.of(PIN), NodeAdmin.normalizePin(String.join(":", java.util.Collections.nCopies(32,
                "AB"))), "Windows zeigt Bytepaare mit Doppelpunkt");
        assertEquals(Optional.empty(), NodeAdmin.normalizePin("sha256:" + "ab".repeat(31)));
        assertEquals(Optional.empty(), NodeAdmin.normalizePin("sha256:" + "zz".repeat(32)));
        assertEquals(Optional.empty(), NodeAdmin.normalizePin(PIN + "\nöffentlich.port=1"), "keine Zeile einschleusen");
    }

    @Test
    void namesFollowTheRelayRule() {
        assertEquals("blackkn0va", NodeAdmin.nameFor("Blackkn0va"));
        assertEquals("max-mustermann", NodeAdmin.nameFor("Max_Mustermann"));
        assertTrue(NodeAdmin.NAME.matcher(NodeAdmin.nameFor("a".repeat(40))).matches());
    }

    @Test
    void nodeFileRoundTripAndStrictness(@TempDir Path dir) throws IOException {
        Path f = dir.resolve("knoten.properties");
        Map<String, String> nodes = NodeAdmin.read(f);
        assertTrue(nodes.isEmpty(), "fehlende Datei = leer");
        assertNull(NodeAdmin.add(nodes, "lotte", PIN));
        assertEquals("„lotte“ ist schon freigegeben – erst entziehen.", NodeAdmin.add(nodes, "lotte", PIN2));
        assertTrue(NodeAdmin.add(nodes, "max", PIN).contains("anderen Namen"), "ein Pin, ein Name");
        assertTrue(NodeAdmin.add(nodes, "Groß", PIN2).contains("Name nur"));
        NodeAdmin.write(f, nodes);
        assertFalse(Files.exists(dir.resolve("knoten.properties.neu")), "Nachbardatei umbenannt");
        String text = Files.readString(f, StandardCharsets.UTF_8);
        assertTrue(text.contains("knoten.lotte=" + PIN + "\n"));
        // Nur Kommentare und knoten.*-Zeilen – so verlangt es das Relay (RelayConfig.readNodeFile).
        for (String line : text.split("\n")) {
            assertTrue(line.startsWith("#") || line.startsWith("knoten."), line);
        }
        assertEquals(Map.of("lotte", PIN), NodeAdmin.read(f));
        Files.writeString(f, text + "öffentlich.port=1\n", StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> NodeAdmin.read(f), "fremde Zeile wird nicht still übernommen");
        // Gleich lang wie „knoten.“: Ohne Präfixprüfung würde daraus still ein Knoten „lotte“.
        Files.writeString(f, "falsch.lotte=" + PIN + "\n", StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> NodeAdmin.read(f), "fremdes Präfix wird nicht umgedeutet");
    }

    @Test
    void statusFileOfOldAndNewRelays() {
        String text = "app=gpu-pc seit=2026-12-06T10:00:00Z klasse=eigen max=6 laufend=1 erledigt=12 "
                + "leistung_tps=39.5 gemessen_bps=140 geraet=NVIDIA_GeForce_RTX_4070_Ti\n" // umlaut-ok: Protokollfeld
                + "app=lotte seit=2026-12-06T10:05:00Z klasse=knoten max=1 laufend=0 erledigt=3 leistung_tps=5.5 "
                + "gemessen_bps=0 geraet=Intel(R)_Arc(TM)_Graphics\n"; // umlaut-ok: Protokollfeld
        List<NodeAdmin.Entry> e = NodeAdmin.parseStatus(text);
        assertEquals(2, e.size());
        assertFalse(e.get(0).node());
        assertEquals("NVIDIA GeForce RTX 4070 Ti", e.get(0).device());
        assertEquals(140, e.get(0).measuredBps());
        assertTrue(e.get(1).node());
        assertEquals("5.5", e.get(1).leistung());
        // Relay vor v014: nur app= und seit=.
        List<NodeAdmin.Entry> old = NodeAdmin.parseStatus("app=gpu-pc seit=2026-11-16T20:00:00Z\n");
        assertEquals(1, old.size());
        assertFalse(old.get(0).node());
        assertEquals(List.of(), NodeAdmin.parseStatus("app=-\n"));
    }

    @Test
    void renderedFileParsesBack() throws IOException {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("a", PIN);
        m.put("b-2", PIN2);
        assertEquals(m, NodeAdmin.parse(NodeAdmin.render(m)));
    }

    @Test
    void ownAppIsRecognizedFromRelayProperties() {
        // Vorfall 2026-12-06: Der GPU-PC (erlaubt.gpu-pc) wurde als Knoten freigegeben, das Relay verwarf ihn still.
        String props = "# Relay\nlokal.port=18080\nschlüssel.passwort=credential:relay.pass\nerlaubt.gpu-pc=" + PIN
                + "\nknoten.datei=/var/lib/baumeister-knoten/knoten.properties\n";
        assertEquals(Optional.of("gpu-pc"), NodeAdmin.ownAppFor(props, PIN));
        assertEquals(Optional.empty(), NodeAdmin.ownAppFor(props, PIN2), "fremder PC ist keine eigene App");
        assertEquals(Optional.empty(), NodeAdmin.ownAppFor("knoten.lotte=" + PIN + "\n", PIN),
                "nur erlaubt.* zählt");
        assertEquals(Optional.empty(), NodeAdmin.ownAppFor("erlaubt.=" + PIN + "\n", PIN), "ohne Namen nichts");
    }

    @Test
    void ledgerCountsAndOnlyConsecutiveRejectionsRevoke() {
        NodeLedger l = new NodeLedger();
        NodeLedger.Stats s = l.record("lotte", NodeLedger.Outcome.REJECTED, 900, 30_000);
        assertFalse(NodeLedger.revoke(NodeLedger.Outcome.REJECTED, s, 3));
        s = l.record("lotte", NodeLedger.Outcome.REPAIRED, 800, 20_000);
        assertEquals(1, s.streak(), "Nachbessern ist kein Makel, unterbricht die Serie aber auch nicht");
        s = l.record("lotte", NodeLedger.Outcome.REJECTED, 700, 10_000);
        assertFalse(NodeLedger.revoke(NodeLedger.Outcome.REJECTED, s, 3));
        s = l.record("lotte", NodeLedger.Outcome.REJECTED, 600, 10_000);
        assertEquals(3, s.streak());
        assertTrue(NodeLedger.revoke(NodeLedger.Outcome.REJECTED, s, 3), "drittes Verwerfen in Folge");
        assertFalse(NodeLedger.revoke(NodeLedger.Outcome.REJECTED, s, 0), "0 = nie entziehen");
        s = l.record("lotte", NodeLedger.Outcome.ACCEPTED, 1000, 10_000);
        assertEquals(0, s.streak(), "ein fertiger Plan setzt die Serie zurück");
        assertEquals(1, s.accepted());
        assertEquals(1, s.repaired());
        assertEquals(3, s.rejected());
        assertEquals(4000, s.tokens());
        assertEquals(50.0, s.tokensPerSecond(), 1e-9);
        assertEquals("lotte: 1 fertig, 1 nachgebessert, 3 verworfen, 50,0 Token/s", NodeAdmin.statsLine("lotte", s));
    }

    @Test
    void ledgerFileRoundTripTopAndBrokenLines(@TempDir Path dir) throws IOException {
        NodeLedger l = new NodeLedger();
        l.record("max", NodeLedger.Outcome.ACCEPTED, 100, 1000);
        l.record("lotte", NodeLedger.Outcome.ACCEPTED, 500, 1000);
        l.record("lotte", NodeLedger.Outcome.ACCEPTED, 500, 1000);
        l.record("emil", NodeLedger.Outcome.REJECTED, 10, 1000);
        Path f = dir.resolve("knoten-statistik.properties");
        l.save(f);
        assertFalse(Files.exists(dir.resolve("knoten-statistik.properties.neu")));
        NodeLedger back = NodeLedger.load(f);
        assertEquals(l.render(), back.render());
        assertEquals(List.of("lotte", "max", "emil"), back.top(10).stream().map(Map.Entry::getKey).toList());
        assertEquals(1, back.top(1).size());
        // Kaputte Zeilen kosten nur sich selbst; Namen außerhalb der Relay-Regel kommen nie hinein.
        NodeLedger broken = NodeLedger.parse("max=1,2,3\nGroß=1,0,0,0,0,0\nemil=x,0,0,0,0,0\nlotte=2,0,0,5,6,0\n");
        assertEquals(List.of("lotte"), broken.top(10).stream().map(Map.Entry::getKey).toList());
        assertTrue(NodeLedger.load(dir.resolve("fehlt")).top(10).isEmpty());
    }

    @Test
    void computingAppIsReadFromTheRelayHeader() throws Exception {
        assertEquals("lotte", LlmClient.appName(Optional.of(" lotte ")));
        assertEquals("", LlmClient.appName(Optional.of("Lotte Böse")), "nur Namen nach der Relay-Regel");
        assertEquals("", LlmClient.appName(Optional.of("a".repeat(33))));
        assertEquals("", LlmClient.appName(Optional.empty()));
        AtomicReference<String> app = new AtomicReference<>("lotte");
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            byte[] b = "{\"choices\":[{\"message\":{\"content\":\"{}\"},\"finish_reason\":\"stop\"}]}"
                    .getBytes(StandardCharsets.UTF_8);
            if (app.get() != null) {
                ex.getResponseHeaders().add("X-Baumeister-App", app.get());
            }
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        try {
            URI url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions");
            LlmClient c = new LlmClient(settings(url), new JsonObject(), new long[0]);
            assertEquals("lotte", c.complete(List.of(LlmClient.message("user", "Haus")), true)
                    .get(10, TimeUnit.SECONDS).computedBy());
            app.set(null);
            assertEquals("", c.complete(List.of(LlmClient.message("user", "Haus")))
                    .get(10, TimeUnit.SECONDS).computedBy(), "direkt am llama-server: kein Name");
        } finally {
            server.stop(0);
        }
    }
}
