package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Ausbau (2026-12-13): Dashboard prüft vor dem Weiterreichen, Fehlercodes der Anbindung kommen durch. */
class KiLinkAusbauTest {

    private HttpServer server;
    private final List<String> seen = new CopyOnWriteArrayList<>();
    private volatile int code = 200;
    private volatile String answer = "{\"ok\":true,\"fehlt\":\"\",\"läufe\":[]}";
    private KiLink ki;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
        server.createContext("/", ex -> {
            seen.add(ex.getRequestMethod() + " " + ex.getRequestURI().getPath() + " "
                    + ex.getRequestHeaders().getFirst("Authorization") + " "
                    + new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] b = answer.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(code, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        ki = new KiLink("http://127.0.0.1:" + server.getAddress().getPort(), "z".repeat(40), "http://127.0.0.1:1");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void forwardsValidRequestsWithTheToken() throws Exception {
        assertEquals("", ki.ausbau().get("fehlt"));
        answer = "{\"ok\":true,\"lauf\":{\"id\":\"20261213-140000\"}}";
        ki.ausbauStart("Eine Kurve der Spielerzahl auf der Leistungsseite.", "10", "t");
        ki.ausbauStop("20261213-140000", "t");
        assertEquals("GET /v1/ausbau Bearer " + "z".repeat(40) + " ", seen.get(0));
        assertTrue(seen.get(1).startsWith("POST /v1/ausbau/start ") && seen.get(1).contains("\"obergrenze_usd\":10"),
                seen.get(1));
        assertTrue(seen.get(2).contains("\"id\":\"20261213-140000\""), seen.get(2));
        assertFalse(seen.get(1).contains("modell"), "ohne Wahl gilt die Vorgabe der Anbindung");
    }

    @Test
    void forwardsOnlyKnownModelsAndEfforts() throws Exception {
        answer = "{\"ok\":true,\"lauf\":{\"id\":\"20261216-140000\"}}";
        ki.ausbauStart("Ein großer Umbau mit dem stärksten Modell.", "50", "claude-fable-5-2", "max", "t");
        assertTrue(seen.get(0).contains("\"modell\":\"claude-fable-5-2\"") && seen.get(0).contains("\"aufwand\":\"max\""),
                seen.get(0));
        for (String[] bad : new String[][] {{"claude-mythos-5-2", "high"}, {"gpt-9", ""}, {"", "ultra"},
                {"claude-opus-5-5 ", "high"}}) {
            assertEquals(400, assertThrows(Dashboard.UserError.class,
                    () -> ki.ausbauStart("ein ausreichend langer Wunsch", "10", bad[0], bad[1], "t")).status,
                    String.join("/", bad));
        }
        assertEquals(1, seen.size(), "Unbekanntes geht nicht an die Anbindung");
    }

    @Test
    void validatesBeforeForwardingAndPassesErrorCodesThrough() {
        assertEquals(400, assertThrows(Dashboard.UserError.class, () -> ki.ausbauStart("kurz", "10", "t")).status);
        assertEquals(400, assertThrows(Dashboard.UserError.class,
                () -> ki.ausbauStart("ein ausreichend langer Wunsch", "51", "t")).status);
        assertEquals(400, assertThrows(Dashboard.UserError.class,
                () -> ki.ausbauStart("ein ausreichend langer Wunsch", "1e3", "t")).status);
        assertEquals(400, assertThrows(Dashboard.UserError.class, () -> ki.ausbauStop("../x", "t")).status);
        assertTrue(seen.isEmpty(), "nichts Ungeprüftes an die Anbindung");
        code = 402;
        answer = "{\"ok\":false,\"fehler\":\"Monatsbudget reicht nicht\"}";
        Dashboard.UserError e = assertThrows(Dashboard.UserError.class,
                () -> ki.ausbauStart("ein ausreichend langer Wunsch", "10", "t"));
        assertEquals(402, e.status);
        assertEquals("Monatsbudget reicht nicht", e.getMessage());
        code = 500;
        assertEquals(502, assertThrows(Dashboard.UserError.class, ki::ausbau).status);
        assertTrue(Map.of().isEmpty());
    }
}
