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
    void spendingIsKeptPerDayAndSurvivesARestart() throws IOException {
        Budget b = new Budget(dir.resolve("v"), at("2026-12-08T22:00:00Z"), 100, 1.0);
        b.reserve(2_000_000);
        b.settle(2_000_000, 540_000);
        java.util.Map<?, ?> days = (java.util.Map<?, ?>) b.status().get("tage_eur");
        assertEquals(0.54, (Double) days.get("2026-12-08"), 1e-9, "echte Kosten, nicht die Reservierung");
        Budget again = new Budget(dir.resolve("v"), at("2026-12-09T08:00:00Z"), 100, 1.0);
        again.reserve(100_000);
        again.settle(100_000, 240_000);
        java.util.Map<?, ?> d2 = (java.util.Map<?, ?>) again.status().get("tage_eur");
        assertEquals(0.54, (Double) d2.get("2026-12-08"), 1e-9, "Vortag bleibt");
        assertEquals(0.24, (Double) d2.get("2026-12-09"), 1e-9);
        Budget nextMonth = new Budget(dir.resolve("v"), at("2027-01-01T00:00:01Z"), 100, 1.0);
        assertTrue(((java.util.Map<?, ?>) nextMonth.status().get("tage_eur")).isEmpty(), "neuer Monat ohne Tage");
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
    void schemaLosesWhatStructuredOutputsDoesNotKnow() throws Exception {
        Json.Value schema = Json.parse("{\"type\":\"object\",\"properties\":{\"steps\":{\"type\":\"array\","
                + "\"minItems\":1,\"maxItems\":60,\"items\":{\"type\":\"object\",\"properties\":{\"r\":{\"type\":"
                + "\"integer\",\"minimum\":1,\"maximum\":24},\"b\":{\"type\":\"string\",\"maxLength\":80}}}},"
                + "\"v\":{\"type\":\"array\",\"minItems\":3,\"maxItems\":3}},\"required\":[\"steps\"],"
                + "\"additionalProperties\":false}", 16);
        String out = Json.write(ClaudeService.sanitize(schema));
        for (String gone : List.of("maximum", "minimum", "maxLength", "maxItems", "\"minItems\":3")) {
            assertTrue(!out.contains(gone), gone + " in " + out);
        }
        assertTrue(out.contains("\"minItems\":1"), "minItems 0/1 bleibt: " + out);
        assertTrue(out.contains("\"additionalProperties\":false,\"type\"") || out.split("additionalProperties")
                .length - 1 >= 2, "auch das innere Objekt bekommt additionalProperties:false: " + out);
    }

    @Test
    void pluginTokenMayOnlyPlanAndNeverAsk() throws Exception {
        Budget b = new Budget(dir.resolve("v"), at("2026-12-06T12:00:00Z"), 1.0, 1.0);
        String token = "d".repeat(40);
        String plugin = "p".repeat(40);
        var server = Main.start("127.0.0.1", 0, token, plugin, new ClaudeService(Optional.empty(), b, true));
        try {
            HttpClient c = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            String body = "{\"verlauf\":[{\"rolle\":\"user\",\"text\":\"bau\"}],\"schema\":{\"type\":\"object\"}}";
            HttpResponse<String> frage = c.send(HttpRequest.newBuilder(URI.create(base + "/v1/frage"))
                    .header("Authorization", "Bearer " + plugin).POST(HttpRequest.BodyPublishers.ofString(body))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(404, frage.statusCode(), "Plugin darf nicht frei fragen");
            HttpResponse<String> plan = c.send(HttpRequest.newBuilder(URI.create(base + "/v1/plan"))
                    .header("Authorization", "Bearer " + plugin).POST(HttpRequest.BodyPublishers.ofString(body))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(503, plan.statusCode(), "Plan erreicht den Dienst (kein Schlüssel hinterlegt): "
                    + plan.body());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void planStreamsAndFallsBackToSchemaInPromptOnce() throws Exception {
        Budget b = new Budget(dir.resolve("v"), at("2026-12-06T12:00:00Z"), 100, 1.0);
        AtomicInteger calls = new AtomicInteger();
        ClaudeService.Api api = new ClaudeService.Api() {
            @Override
            public com.anthropic.models.messages.Message create(com.anthropic.models.messages.MessageCreateParams p) {
                throw new IllegalStateException("Pläne gehen gestreamt");
            }

            @Override
            public com.anthropic.models.messages.Message stream(com.anthropic.models.messages.MessageCreateParams p) {
                calls.incrementAndGet();
                throw new IllegalStateException(p.outputConfig().flatMap(o -> o.format()).isPresent()
                        ? "mit_format" : "ohne_format");
            }
        };
        ClaudeService s = new ClaudeService(Optional.of(api), b, true);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> s.plan(null, "sys",
                List.of(new ClaudeService.Turn("user", "bau")), "high", 32_000,
                Json.parse("{\"type\":\"object\",\"properties\":{}}", 4)));
        assertEquals("mit_format", e.getMessage(), "erst mit Structured Outputs");
        assertEquals(1, calls.get());
        assertEquals(400, assertThrows(ClaudeService.Failure.class, () -> s.plan(null, null,
                List.of(new ClaudeService.Turn("user", "x")), "ultra", 1, null)).status);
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
