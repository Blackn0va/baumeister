package com.blackn0va.baumeister;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.blackn0va.baumeister.plan.PlanException;
import com.blackn0va.baumeister.plan.PlanParser;

/** Claude als Ersatz und für große Bauten (2026-12-08): Einstellungen, Weg aus/ersatz/immer, größerer Planrahmen. */
class ClaudeRouteTest {

    private static final String LOCAL_OK = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"lokal\"}}]}";
    private static final String TOKEN = "t".repeat(48);

    @TempDir
    Path dir;
    private final List<HttpServer> servers = new ArrayList<>();
    private final List<String> claudeAuth = new ArrayList<>();
    private final List<String> claudeBodies = new ArrayList<>();

    @AfterEach
    void stop() {
        servers.forEach(s -> s.stop(0));
    }

    private static void send(HttpExchange ex, int code, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream o = ex.getResponseBody()) {
            o.write(b);
        }
    }

    /** Lokaler Host: code 0 = Verbindung ohne Antwort schließen (Relay ohne App). */
    private URI local(AtomicInteger calls, int code) throws IOException {
        HttpServer s = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        s.createContext("/v1/chat/completions", ex -> {
            ex.getRequestBody().readAllBytes();
            calls.incrementAndGet();
            if (code == 0) {
                ex.close();
                return;
            }
            send(ex, code, code == 200 ? LOCAL_OK : "{}");
        });
        s.start();
        servers.add(s);
        return URI.create("http://127.0.0.1:" + s.getAddress().getPort() + "/v1/chat/completions");
    }

    private int claudeServer(AtomicInteger calls) throws IOException {
        HttpServer s = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        s.createContext("/v1/plan", ex -> {
            claudeBodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            claudeAuth.add(ex.getRequestHeaders().getFirst("Authorization"));
            calls.incrementAndGet();
            send(ex, 200, "{\"ok\":true,\"text\":\"vom-claude\",\"stopp\":\"end_turn\",\"ausgabe_token\":1200,"
                    + "\"kosten_eur\":0.05}");
        });
        s.start();
        servers.add(s);
        return s.getAddress().getPort();
    }

    private ClaudeRoute.Config config(String mode, int port, boolean vera) throws IOException {
        Files.writeString(dir.resolve("plugin.token"), TOKEN + "\n");
        YamlConfiguration y = new YamlConfiguration();
        y.set("claude.modus", mode);
        y.set("claude.vera", vera);
        y.set("claude.adresse", "http://127.0.0.1:" + port);
        y.set("claude.zugang-datei", dir.resolve("plugin.token").toString());
        return ClaudeRoute.from(y.getConfigurationSection("claude"));
    }

    private static LlmClient client(URI local, ClaudeRoute.Config c, String schemaName) {
        Settings s = new Settings("Baumeister", local, Duration.ofSeconds(10), 512, 0.4, 1, 2, 1000, 64, 3, "stone",
                false, 5, false, 12, 0, 0, 60, com.blackn0va.baumeister.plan.PlanReview.LintMode.STRICT);
        return new LlmClient(s, new JsonObject(), schemaName, 512, new long[] {10, 10}).withClaude(new ClaudeRoute(c));
    }

    private static List<JsonObject> messages() {
        return List.of(LlmClient.message("system", "Du planst."), LlmClient.message("user", "bau eine riesige Burg"));
    }

    @Test
    void settingsAreClampedAndOnlyLocalhostIsAllowed() throws Exception {
        YamlConfiguration y = new YamlConfiguration();
        y.set("claude.modus", "Ersatz");
        y.set("claude.max-tokens", 999_999);
        y.set("claude.max-schritte", 3);
        y.set("claude.aufwand", "turbo");
        ClaudeRoute.Config c = ClaudeRoute.from(y.getConfigurationSection("claude"));
        assertEquals(ClaudeRoute.Mode.ERSATZ, c.mode());
        assertEquals(64_000, c.maxTokens());
        assertEquals(10, c.maxSteps());
        assertEquals("high", c.effort());
        y.set("claude.adresse", "http://192.0.2.7:18090");
        assertEquals(ClaudeRoute.Mode.AUS, ClaudeRoute.from(y.getConfigurationSection("claude")).mode(),
                "fremder Rechner: aus, damit Zeichen und Aufträge nicht dorthin gehen");
        assertThrows(IllegalArgumentException.class, () -> ClaudeRoute.loopback("https://127.0.0.1:18090"));
        assertThrows(IllegalArgumentException.class, () -> ClaudeRoute.loopback("http://127.0.0.1:18090/v1"));
        assertEquals(ClaudeRoute.Mode.AUS, ClaudeRoute.from(null).mode());
        assertTrue(c.uses("bauplan"));
        assertFalse(c.uses("begleiter"), "Vera nur mit claude.vera");
    }

    @Test
    void bodyJoinsSystemMessagesAndTellsTheLargerFrame() throws Exception {
        ClaudeRoute.Config c = ClaudeRoute.off();
        JsonObject b = ClaudeRoute.body(c, List.of(LlmClient.message("system", "A"), LlmClient.message("system", "B"),
                LlmClient.message("user", "bau"), LlmClient.message("assistant", "{}"),
                LlmClient.message("user", "nochmal")), new JsonObject(), "bauplan");
        assertTrue(b.get("system").getAsString().startsWith("A\n\nB"));
        assertTrue(b.get("system").getAsString().contains("up to 250 steps"), "größerer Rahmen im Prompt");
        assertEquals(3, b.getAsJsonArray("verlauf").size());
        assertEquals("assistant", b.getAsJsonArray("verlauf").get(1).getAsJsonObject().get("rolle").getAsString());
        assertFalse(ClaudeRoute.body(c, messages(), null, "begleiter").get("system").getAsString().contains("steps"),
                "Vera bekommt keinen Bau-Rahmen");
    }

    @Test
    void ersatzAsksClaudeOnlyWhenTheLocalModelIsMissing() throws Exception {
        AtomicInteger localCalls = new AtomicInteger();
        AtomicInteger claudeCalls = new AtomicInteger();
        ClaudeRoute.Config c = config("ersatz", claudeServer(claudeCalls), false);
        LlmClient.Reply r = client(local(localCalls, 0), c, "bauplan").complete(messages()).get(20, TimeUnit.SECONDS);
        assertEquals("vom-claude", r.content());
        assertEquals(ClaudeRoute.COMPUTED_BY, r.computedBy());
        assertEquals(3, localCalls.get(), "erst die lokale Kette");
        assertEquals(1, claudeCalls.get());
        assertEquals("Bearer " + TOKEN, claudeAuth.get(0), "Zeichen aus der Datei, ohne Zeilenumbruch");
        JsonObject body = JsonParser.parseString(claudeBodies.get(0)).getAsJsonObject();
        assertEquals("claude-opus-5-5", body.get("modell").getAsString());
        assertEquals(32_000, body.get("max_token").getAsInt());

        AtomicInteger bad = new AtomicInteger();
        LlmClient answering = client(local(bad, 400), c, "bauplan");
        assertThrows(ExecutionException.class, () -> answering.complete(messages()).get(20, TimeUnit.SECONDS));
        assertEquals(1, claudeCalls.get(), "lokales Modell da, Anfrage kaputt: kein stiller Claude-Aufruf");

        AtomicInteger fine = new AtomicInteger();
        assertEquals("lokal", client(local(fine, 200), c, "bauplan").complete(messages()).get(20, TimeUnit.SECONDS)
                .content());
        assertEquals(1, claudeCalls.get(), "lokales Modell antwortet: Claude bleibt still");
    }

    @Test
    void immerSkipsTheLocalModelAndAusNeverCallsClaude() throws Exception {
        AtomicInteger localCalls = new AtomicInteger();
        AtomicInteger claudeCalls = new AtomicInteger();
        int port = claudeServer(claudeCalls);
        URI localUri = local(localCalls, 200);
        assertEquals("vom-claude", client(localUri, config("immer", port, false), "bauplan").complete(messages())
                .get(20, TimeUnit.SECONDS).content());
        assertEquals(0, localCalls.get());
        AtomicInteger gone = new AtomicInteger();
        LlmClient off = client(local(gone, 0), config("aus", port, false), "bauplan");
        assertThrows(ExecutionException.class, () -> off.complete(messages()).get(20, TimeUnit.SECONDS));
        LlmClient vera = client(local(gone, 0), config("ersatz", port, false), "begleiter");
        assertThrows(ExecutionException.class, () -> vera.complete(messages()).get(20, TimeUnit.SECONDS));
        assertEquals(1, claudeCalls.get(), "aus und Vera ohne claude.vera: nie Claude");
    }

    @Test
    void missingTokenIsASentenceNotAnExceptionName() throws Exception {
        AtomicInteger claudeCalls = new AtomicInteger();
        ClaudeRoute.Config c = config("immer", claudeServer(claudeCalls), false);
        Files.delete(dir.resolve("plugin.token"));
        ExecutionException e = assertThrows(ExecutionException.class, () -> client(URI.create(
                "http://127.0.0.1:1/v1/chat/completions"), c, "bauplan").complete(messages()).get(20, TimeUnit.SECONDS));
        assertTrue(LlmClient.describe(e).contains("Zeichen der Claude-Anbindung fehlt"), LlmClient.describe(e));
        assertEquals(0, claudeCalls.get());
    }

    @Test
    void claudePlansGetTheLargerFrameAndLocalPlansKeepTheirs() throws Exception {
        StringBuilder steps = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            steps.append(i == 0 ? "" : ",").append("{\"op\":\"set\",\"block\":\"stone\",\"pos\":[").append(i)
                    .append(",0,0]}");
        }
        String many = "{\"design\":\"\",\"reply\":\"\",\"mode\":\"new\",\"steps\":[" + steps + "]}";
        String far = "{\"design\":\"\",\"reply\":\"\",\"mode\":\"new\",\"steps\":[{\"op\":\"fill\",\"block\":\"stone\","
                + "\"from\":[0,0,0],\"to\":[300,10,2]}]}";
        assertThrows(PlanException.class, () -> PlanParser.parse(many), "lokal höchstens 60 Schritte");
        assertThrows(PlanException.class, () -> PlanParser.parse(far), "lokal höchstens ±200");
        ClaudeRoute.Config c = ClaudeRoute.off();
        PlanParser.Bounds big = new PlanParser.Bounds(c.maxSteps(), ClaudeRoute.coordLimit(c));
        assertEquals(100, PlanParser.parse(many, big).steps().size());
        assertEquals(300, PlanParser.parse(far, big).steps().getFirst().to().x());
    }
}
