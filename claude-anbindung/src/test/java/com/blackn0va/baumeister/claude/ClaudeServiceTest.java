package com.blackn0va.baumeister.claude;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Budget fail-closed, Monatswechsel, Zugangszeichen. Die echte API wird hier nie angesprochen. */
class ClaudeServiceTest {

    @TempDir
    Path dir;

    private static Clock at(String instant) {
        return Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
    }

    @Test
    void costUsesPricePerMillionAndRate() throws IOException {
        Budget b = new Budget(dir.resolve("v"), at("2026-12-06T12:00:00Z"), 100, 1.0);
        // 1 Mio Eingabe + 1 Mio Ausgabe Opus 5.5 = 4 + 20 USD = 24 € bei Kurs 1.
        assertEquals(24_000_000L, b.cost("claude-opus-5-5", 1_000_000, 1_000_000));
        assertEquals(600_000L, b.cost("claude-haiku-5-5", 1_000_000, 1_000_000));
        assertThrows(IllegalArgumentException.class, () -> b.cost("claude-irgendwas", 1, 1));
    }

    @Test
    void reservationBeyondLimitIsRefusedAndSettleUsesRealCost() throws IOException {
        Budget b = new Budget(dir.resolve("v"), at("2026-12-06T12:00:00Z"), 1.0, 1.0);
        assertTrue(b.reserve(600_000).isEmpty());
        Optional<String> no = b.reserve(500_000);
        assertTrue(no.isPresent(), "0,60 + 0,50 > 1,00 €");
        b.settle(600_000, 100_000);
        assertTrue(b.reserve(500_000).isEmpty(), "nach echter Abrechnung (0,10 €) passt es wieder");
        // Neu laden aus der Datei: Verbrauch bleibt.
        Budget again = new Budget(dir.resolve("v"), at("2026-12-20T12:00:00Z"), 1.0, 1.0);
        assertEquals(0.6, (Double) again.status().get("ausgegeben_eur"), 1e-9);
        // Neuer Monat beginnt bei 0.
        Budget next = new Budget(dir.resolve("v"), at("2027-01-01T00:00:01Z"), 1.0, 1.0);
        assertEquals(0.0, (Double) next.status().get("ausgegeben_eur"), 1e-9);
    }

    @Test
    void brokenLedgerBlocksInsteadOfResetting() throws IOException {
        Files.writeString(dir.resolve("v"), "monat=2026-12\nmikro_eur=kaputt\n");
        assertThrows(IOException.class, () -> new Budget(dir.resolve("v"), at("2026-12-06T12:00:00Z"), 100, 1.0));
    }

    @Test
    void noRequestLeavesWhenBudgetIsTooSmall() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        Budget b = new Budget(dir.resolve("v"), at("2026-12-06T12:00:00Z"), 0.10, 1.0);
        ClaudeService s = new ClaudeService(Optional.of(p -> {
            calls.incrementAndGet();
            throw new IllegalStateException("darf nicht gerufen werden");
        }), b, true);
        ClaudeService.Failure f = assertThrows(ClaudeService.Failure.class, () -> s.ask("claude-opus-5-5", null,
                List.of(new ClaudeService.Turn("user", "Hallo")), "medium"));
        assertEquals(402, f.status);
        assertEquals(0, calls.get(), "kein Aufruf der API, wenn der schlimmste Fall nicht ins Budget passt");
        assertEquals(400, assertThrows(ClaudeService.Failure.class, () -> s.ask("gpt-5", null,
                List.of(new ClaudeService.Turn("user", "x")), null)).status);
        assertEquals(400, assertThrows(ClaudeService.Failure.class, () -> s.ask(null, null,
                List.of(new ClaudeService.Turn("system", "x")), null)).status);
        ClaudeService noKey = new ClaudeService(Optional.empty(), b, true);
        assertEquals(503, assertThrows(ClaudeService.Failure.class, () -> noKey.ask(null, null,
                List.of(new ClaudeService.Turn("user", "x")), null)).status);
    }

    @Test
    void httpNeedsTheBearerToken() throws Exception {
        Budget b = new Budget(dir.resolve("v"), at("2026-12-06T12:00:00Z"), 1.0, 1.0);
        String token = "x".repeat(40);
        var server = Main.start("127.0.0.1", 0, token, new ClaudeService(Optional.empty(), b, true));
        try {
            HttpClient c = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            assertEquals(401, c.send(HttpRequest.newBuilder(URI.create(base + "/v1/stand")).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(401, c.send(HttpRequest.newBuilder(URI.create(base + "/v1/stand"))
                    .header("Authorization", "Bearer " + "y".repeat(40)).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            HttpResponse<String> ok = c.send(HttpRequest.newBuilder(URI.create(base + "/v1/stand"))
                    .header("Authorization", "Bearer " + token).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, ok.statusCode());
            assertTrue(ok.body().contains("\"schlüssel\":false"), ok.body());
        } finally {
            server.stop(0);
        }
    }
}
