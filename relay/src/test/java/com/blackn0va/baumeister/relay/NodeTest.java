package com.blackn0va.baumeister.relay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * Rechenknoten (Vertrag v014, AK-46/AK-47): Klassen, Freigabe durch das Plugin, Verteilung nach Leistung, Knotendatei.
 * Schlüssel „fremd“ steht hier als knoten-a – ein Mitspieler-PC.
 */
class NodeTest {

    private static final byte[] PLAN = "{\"messages\":[]}".getBytes(StandardCharsets.UTF_8);

    private static Message.Hello hello(int max, int leistung, String device) {
        return new Message.Hello(Codec.Direction.APP_TO_RELAY, "FakeApp/test", max, leistung, device);
    }

    /** Bauplan-Anfrage des Plugins; open = mit „X-Baumeister-Knoten: offen“. */
    private static byte[] chat(int port, boolean open) {
        String head = "POST /v1/chat/completions HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nContent-Type: application/json\r\nContent-Length: " + PLAN.length + "\r\n"
                + (open ? "X-Baumeister-Knoten: offen\r\n" : "") + "\r\n";
        byte[] h = head.getBytes(StandardCharsets.US_ASCII);
        byte[] all = new byte[h.length + PLAN.length];
        System.arraycopy(h, 0, all, 0, h.length);
        System.arraycopy(PLAN, 0, all, h.length, PLAN.length);
        return all;
    }

    private static CompletableFuture<RelayFixture.Reply> async(RelayFixture f, byte[] request) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return f.plugin(request);
            } catch (IOException e) {
                return new RelayFixture.Reply(new byte[0], true);
            }
        });
    }

    /** Erwartet: Innerhalb von ms kommt KEINE Anfrage bei dieser App an. */
    private static void nothingFor(FakeApp app, int ms) throws IOException {
        app.socket().setSoTimeout(ms);
        try {
            assertThrows(SocketTimeoutException.class, app::request, "Anfrage beim Knoten angekommen");
        } finally {
            app.socket().setSoTimeout(10_000);
        }
    }

    private static RelayFixture nodes(Duration queueWait) throws Exception {
        Limits.Builder b = RelayFixture.fast();
        b.queueWait = queueWait;
        return RelayFixture.withNodes(b.build(), Map.of("knoten-a", TestKeys.get().pin("fremd")), false);
    }

    @Test
    void nodeGetsOnlyChatRequestsThePluginOpened() throws Exception {
        try (RelayFixture f = nodes(Duration.ofSeconds(2)); FakeApp node = f.app("fremd", hello(2, 0, null))) {
            // Vera, Sprache, Stadt: nie an den Knoten, auch wenn er der einzige ist – ohne eigene App kein Weg (RST).
            CompletableFuture<RelayFixture.Reply> vera = async(f, RelayFixture.post(f.local(),
                    "/baumeister/v1/begleiter/sagen", "application/json", PLAN));
            nothingFor(node, 600);
            assertTrue(vera.get(10, TimeUnit.SECONDS).reset(), "Vera-Anfrage ohne eigene App: RST");

            // Bauplan ohne Freigabe-Kopf: ebenso nicht.
            CompletableFuture<RelayFixture.Reply> closed = async(f, chat(f.local(), false));
            nothingFor(node, 600);
            assertTrue(closed.get(10, TimeUnit.SECONDS).reset());

            // Freigabe-Kopf an einem anderen Pfad: nicht.
            byte[] wrongPath = new String(chat(f.local(), true), StandardCharsets.ISO_8859_1)
                    .replace("/v1/chat/completions", "/baumeister/v1/recherche").getBytes(StandardCharsets.ISO_8859_1);
            CompletableFuture<RelayFixture.Reply> research = async(f, wrongPath);
            nothingFor(node, 600);
            assertTrue(research.get(10, TimeUnit.SECONDS).reset());

            // Freigegebener Bauplan: geht an den Knoten, die Antwort trägt seinen Namen.
            CompletableFuture<RelayFixture.Reply> open = async(f, chat(f.local(), true));
            FakeApp.Request r = node.request();
            assertEquals("/v1/chat/completions", r.path());
            node.answer(r.id(), 200, "application/json", "{\"ok\":1}".getBytes(StandardCharsets.UTF_8), 65_536);
            RelayFixture.Reply reply = open.get(10, TimeUnit.SECONDS);
            assertEquals(200, reply.status());
            assertEquals("knoten-a", reply.header("X-Baumeister-App"));
        }
    }

    @Test
    void ownAppStillGetsEverything() throws Exception {
        try (RelayFixture f = nodes(Duration.ofSeconds(5)); FakeApp node = f.app("fremd", hello(2, 0, null));
                FakeApp gpu = f.app("app", hello(2, 0, null))) {
            CompletableFuture<RelayFixture.Reply> vera = async(f, RelayFixture.post(f.local(),
                    "/baumeister/v1/begleiter/sagen", "application/json", PLAN));
            FakeApp.Request r = gpu.request();
            assertEquals("/baumeister/v1/begleiter/sagen", r.path());
            gpu.answer(r.id(), 200, "application/json", new byte[0], 65_536);
            assertEquals("gpu-pc", vera.get(10, TimeUnit.SECONDS).header("X-Baumeister-App"));
            nothingFor(node, 300);
        }
    }

    @Test
    void openRequestGoesToTheFasterFreeApp() throws Exception {
        // Knoten meldet 20 Token/s, die eigene App 5 – der Knoten ist schneller und frei.
        try (RelayFixture f = nodes(Duration.ofSeconds(5)); FakeApp gpu = f.app("app", hello(1, 50, "Arc iGPU"));
                FakeApp node = f.app("fremd", hello(1, 200, "RTX 4070 Ti"))) {
            CompletableFuture<RelayFixture.Reply> one = async(f, chat(f.local(), true));
            FakeApp.Request r = node.request();
            nothingFor(gpu, 300);
            node.answer(r.id(), 200, "application/json", new byte[1000], 65_536);
            assertEquals("knoten-a", one.get(10, TimeUnit.SECONDS).header("X-Baumeister-App"));
        }
    }

    @Test
    void twoOpenRequestsRunInParallelOnTwoApps() throws Exception {
        // Leistung innerhalb des Faktors 4: kein Zurückhalten, beide laufen sofort.
        try (RelayFixture f = nodes(Duration.ofSeconds(5)); FakeApp gpu = f.app("app", hello(1, 100, null));
                FakeApp node = f.app("fremd", hello(1, 50, null))) {
            CompletableFuture<RelayFixture.Reply> one = async(f, chat(f.local(), true));
            FakeApp.Request r1 = gpu.request();
            CompletableFuture<RelayFixture.Reply> two = async(f, chat(f.local(), true));
            FakeApp.Request r2 = node.request();
            // Beide offen, bevor eine antwortet – das ist der Gewinn aus mehreren Knoten.
            node.answer(r2.id(), 200, "application/json", new byte[10], 65_536);
            gpu.answer(r1.id(), 200, "application/json", new byte[10], 65_536);
            assertEquals("gpu-pc", one.get(10, TimeUnit.SECONDS).header("X-Baumeister-App"));
            assertEquals("knoten-a", two.get(10, TimeUnit.SECONDS).header("X-Baumeister-App"));
        }
    }

    @Test
    void muchFasterBusyAppIsWaitedForBriefly() throws Exception {
        // Eigene App 40 Token/s, Knoten 5: Faktor 8 ≥ 4 – die zweite Anfrage wartet auf die schnelle App.
        try (RelayFixture f = nodes(Duration.ofSeconds(5)); FakeApp gpu = f.app("app", hello(1, 400, null));
                FakeApp node = f.app("fremd", hello(1, 50, null))) {
            CompletableFuture<RelayFixture.Reply> one = async(f, chat(f.local(), true));
            FakeApp.Request r1 = gpu.request();
            CompletableFuture<RelayFixture.Reply> two = async(f, chat(f.local(), true));
            nothingFor(node, 500);
            gpu.answer(r1.id(), 200, "application/json", new byte[10], 65_536);
            FakeApp.Request r2 = gpu.request();
            gpu.answer(r2.id(), 200, "application/json", new byte[10], 65_536);
            assertEquals("gpu-pc", one.get(10, TimeUnit.SECONDS).header("X-Baumeister-App"));
            assertEquals("gpu-pc", two.get(10, TimeUnit.SECONDS).header("X-Baumeister-App"));
        }
    }

    @Test
    void waitingVeraRequestDoesNotBlockAnOpenPlanBehindIt() throws Exception {
        try (RelayFixture f = nodes(Duration.ofSeconds(5)); FakeApp gpu = f.app("app", hello(1, 0, null));
                FakeApp node = f.app("fremd", hello(1, 0, null))) {
            CompletableFuture<RelayFixture.Reply> busy = async(f, RelayFixture.post(f.local(),
                    "/baumeister/v1/begleiter/sagen", "application/json", PLAN));
            FakeApp.Request r1 = gpu.request();
            // Zweite Vera-Anfrage wartet auf die eigene App; der Plan dahinter darf trotzdem an den Knoten.
            CompletableFuture<RelayFixture.Reply> vera2 = async(f, RelayFixture.post(f.local(),
                    "/baumeister/v1/begleiter/sagen", "application/json", PLAN));
            RelayFixture.await(() -> f.relay.hub().waitingCount() == 1, "Vera wartet");
            CompletableFuture<RelayFixture.Reply> plan = async(f, chat(f.local(), true));
            FakeApp.Request r2 = node.request();
            assertEquals("/v1/chat/completions", r2.path());
            node.answer(r2.id(), 200, "application/json", new byte[10], 65_536);
            assertEquals("knoten-a", plan.get(10, TimeUnit.SECONDS).header("X-Baumeister-App"));
            gpu.answer(r1.id(), 200, "application/json", new byte[0], 65_536);
            FakeApp.Request r3 = gpu.request();
            gpu.answer(r3.id(), 200, "application/json", new byte[0], 65_536);
            assertEquals(200, busy.get(10, TimeUnit.SECONDS).status());
            assertEquals("gpu-pc", vera2.get(10, TimeUnit.SECONDS).header("X-Baumeister-App"));
        }
    }

    @Test
    void measuredThroughputReplacesTheAnnouncedOne() throws Exception {
        try (RelayFixture f = nodes(Duration.ofSeconds(5)); FakeApp node = f.app("fremd", hello(1, 50, "NPU"))) {
            CompletableFuture<RelayFixture.Reply> one = async(f, chat(f.local(), true));
            FakeApp.Request r = node.request();
            node.answer(r.id(), 200, "application/json", new byte[4000], 65_536);
            assertEquals(200, one.get(10, TimeUnit.SECONDS).status());
            RelayFixture.await(() -> f.relay.hub().sessions().get(0).completed == 1, "gemessen");
            Session s = f.relay.hub().sessions().get(0);
            assertTrue(s.measured > 0, "Messung eingetragen");
            RelayFixture.await(() -> {
                try {
                    return f.statusText().contains("app=knoten-a ") && f.statusText().contains(" klasse=knoten ")
                            && f.statusText().contains(" erledigt=1 ") && f.statusText().contains(" leistung_tps=5.0 ")
                            && f.statusText().endsWith(" geraet=NPU\n"); // umlaut-ok: Protokollfeld
                } catch (IOException e) {
                    return false;
                }
            }, "Statusdatei zeigt den Knoten");
        }
    }

    @Test
    void nodeFileIsReadLiveAndFailsClosed() throws Exception {
        Limits.Builder b = RelayFixture.fast();
        b.queueWait = Duration.ofSeconds(5);
        String fremd = TestKeys.get().pin("fremd");
        try (RelayFixture f = RelayFixture.withNodes(b.build(), Map.of(), true)) {
            // Datei fehlt: kein Knoten, kein Fehler.
            assertEquals(null, f.relay.pins().peerFor(fremd));
            Files.writeString(f.nodeFile, "# vom Plugin\nknoten.knoten-a=" + fremd + "\n", StandardCharsets.UTF_8);
            RelayFixture.await(() -> f.relay.pins().peerFor(fremd) != null, "Knoten aus der Datei");
            assertTrue(f.relay.pins().peerFor(fremd).node());
            try (FakeApp node = f.app("fremd", hello(1, 0, null))) {
                // Ungültig (fremder Schlüssel in der Knotendatei): kein Knoten-Pin mehr, die laufende Sitzung endet.
                Files.writeString(f.nodeFile, "knoten.knoten-a=" + fremd + "\nöffentlich.port=1\n",
                        StandardCharsets.UTF_8);
                RelayFixture.await(() -> f.relay.pins().peerFor(fremd) == null, "Knotendatei ungültig → gesperrt");
                RelayFixture.await(() -> f.relay.hub().sessions().isEmpty(), "Sitzung des Knotens beendet");
                assertTrue(node.socket().isConnected());
            }
            // Eigene Apps bleiben davon unberührt.
            assertFalse(f.relay.pins().peerFor(TestKeys.get().pin("app")).node());
        }
    }

    @Test
    void nodeFileCannotOverrideTheMainFile() throws Exception {
        Limits.Builder b = RelayFixture.fast();
        String app = TestKeys.get().pin("app");
        try (RelayFixture f = RelayFixture.withNodes(b.build(), Map.of(), true)) {
            // Plugin versucht, die eigene App zum Knoten herabzustufen bzw. einen Knoten „gpu-pc“ zu nennen.
            Files.writeString(f.nodeFile, "knoten.zweit=" + app + "\nknoten.gpu-pc=" + TestKeys.get().pin("fremd")
                    + "\n", StandardCharsets.UTF_8);
            RelayFixture.await(() -> {
                f.relay.pins().refresh();
                return true;
            }, "neu gelesen");
            Thread.sleep(200);
            assertEquals("gpu-pc", f.relay.pins().peerFor(app).name());
            assertFalse(f.relay.pins().peerFor(app).node());
            assertEquals(null, f.relay.pins().peerFor(TestKeys.get().pin("fremd")));
        }
    }

    @Test
    void classChangeEndsTheSession() throws Exception {
        String fremd = TestKeys.get().pin("fremd");
        try (RelayFixture f = nodes(Duration.ofSeconds(5)); FakeApp node = f.app("fremd", hello(1, 0, null))) {
            assertTrue(f.relay.hub().sessions().get(0).node);
            assertTrue(node.socket().isConnected());
            // Admin trägt den Pin unter demselben Namen als eigene App ein: neu anmelden, sonst liefe er als Knoten.
            java.util.Map<String, String> pins = new java.util.LinkedHashMap<>();
            pins.put("gpu-pc", TestKeys.get().pin("app"));
            pins.put("knoten-a", fremd);
            f.writeConfig(pins, Map.of());
            RelayFixture.await(() -> f.relay.hub().sessions().isEmpty(), "Sitzung nach Klassenwechsel beendet");
        }
    }

    @Test
    void helloFieldsAreOptionalAndInvalidOnesIgnored() throws Exception {
        byte[] with = Codec.encode(hello(3, 123, "Intel(R) Arc(TM) Graphics"));
        Message.Hello h = (Message.Hello) Codec.decode(with, 0, with.length, Codec.Direction.APP_TO_RELAY);
        assertEquals(123, h.leistung());
        assertEquals("Intel(R) Arc(TM) Graphics", h.device());
        byte[] bad = Codec.encode(hello(3, 0, null));
        String json = "{\"t\":\"hallo\",\"v\":1,\"app\":\"X\",\"max\":2,\"leistung\":-5,\"geraet\":\"a\\nb\"}"; // umlaut-ok: Protokollfeld
        byte[] head = json.getBytes(StandardCharsets.UTF_8);
        bad = new byte[2 + head.length];
        bad[0] = (byte) (head.length >> 8);
        bad[1] = (byte) head.length;
        System.arraycopy(head, 0, bad, 2, head.length);
        Message.Hello h2 = (Message.Hello) Codec.decode(bad, 0, bad.length, Codec.Direction.APP_TO_RELAY);
        assertEquals(0, h2.leistung());
        assertEquals(null, h2.device());
        assertEquals(2, h2.max());
    }
}
