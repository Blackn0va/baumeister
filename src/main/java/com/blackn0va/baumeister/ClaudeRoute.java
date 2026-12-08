package com.blackn0va.baumeister;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import org.bukkit.configuration.ConfigurationSection;

/**
 * Claude API als Rechner für Baupläne (2026-12-08, Wunsch: „wenn kein lokales LLM da ist, dann Claude API, wenn
 * eingeschaltet“ und „mit Claude riesige Dinge bauen“).
 *
 * Der Weg geht NICHT direkt zu Anthropic, sondern über die Claude-Anbindung auf demselben Server (claude-anbindung,
 * 127.0.0.1:18090, POST /v1/plan): Nur sie kennt den API-Schlüssel und führt das Monatsbudget. Das Plugin hat ein
 * eigenes Zeichen, das nur Baupläne darf. Adresse nur localhost (fail-closed: sonst aus) – eine Konfiguration, die auf
 * einen fremden Rechner zeigt, schickte das Zeichen und jeden Auftrag dorthin.
 *
 * Modi: aus · ersatz (nur wenn das lokale Modell nicht erreichbar ist – LlmClient entscheidet) · immer.
 * Pläne von Claude bekommen einen größeren Rahmen (max-schritte, max-blöcke, max-ausdehnung); das sagt ihnen ein
 * Zusatz im System-Prompt, und BuildService prüft sie gegen genau diese Grenzen.
 *
 * Threads: complete() aus beliebigen Threads (HttpClient asynchron). Zähler atomar. Fehler: fehlgeschlagene Future mit
 * LlmClient.LlmException („claude_…“) – describe macht daraus einen Satz.
 */
final class ClaudeRoute {

    enum Mode { AUS, ERSATZ, IMMER }

    /** Kennung in LlmClient.Reply.computedBy – daran erkennt BuildService den größeren Rahmen. */
    static final String COMPUTED_BY = "claude";

    record Config(Mode mode, boolean vera, URI url, Path tokenFile, String model, String effort, int maxTokens,
            Duration timeout, int maxSteps, int maxBlocks, int maxExtent) {

        boolean uses(String schemaName) {
            return mode != Mode.AUS && ("bauplan".equals(schemaName) || vera && "begleiter".equals(schemaName));
        }
    }

    private static final Logger LOG = Logger.getLogger("Baumeister");
    private static final Gson GSON = new Gson();
    /** Für das Dashboard (Statusdatei): Aufträge seit dem Start, letzter Erfolg, letzter Fehler, Kosten. */
    static final AtomicLong CALLS = new AtomicLong();
    static final AtomicLong LAST_OK_MS = new AtomicLong();
    static final AtomicReference<String> LAST_ERROR = new AtomicReference<>("");
    static final AtomicLong MICRO_EUR = new AtomicLong();

    private final Config config;
    private final HttpClient http;

    ClaudeRoute(Config config) {
        this.config = config;
        this.http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();
    }

    Config config() {
        return config;
    }

    /** Aus config.yml; Grenzen wie ConfigCheck.RANGES. Adresse nicht localhost → Modus aus (mit Warnung). */
    static Config from(ConfigurationSection c) {
        if (c == null) {
            return off();
        }
        Mode mode = switch (c.getString("modus", "aus").strip().toLowerCase(Locale.ROOT)) {
            case "ersatz" -> Mode.ERSATZ;
            case "immer" -> Mode.IMMER;
            default -> Mode.AUS;
        };
        String effort = c.getString("aufwand", "high").strip().toLowerCase(Locale.ROOT);
        if (!List.of("low", "medium", "high", "xhigh").contains(effort)) {
            effort = "high";
        }
        URI url;
        try {
            url = loopback(c.getString("adresse", "http://127.0.0.1:18090"));
        } catch (IllegalArgumentException e) {
            LOG.warning(() -> "claude | adresse_abgelehnt | grund=" + e.getMessage() + " – Claude bleibt aus");
            return off();
        }
        return new Config(mode, c.getBoolean("vera", false), url,
                Path.of(c.getString("zugang-datei", "/etc/baumeister-claude/plugin.token")),
                c.getString("modell", "claude-opus-5-5").strip(), effort,
                Math.clamp(c.getInt("max-tokens", 32_000), 1_000, 64_000),
                Duration.ofSeconds(Math.clamp(c.getInt("timeout-sekunden", 600), 30, 1800)),
                Math.clamp(c.getInt("max-schritte", 250), 10, 500),
                Math.clamp(c.getInt("max-blöcke", 800_000), 10, 2_000_000),
                Math.clamp(c.getInt("max-ausdehnung", 380), 4, 512));
    }

    static Config off() {
        return new Config(Mode.AUS, false, URI.create("http://127.0.0.1:18090"),
                Path.of("/etc/baumeister-claude/plugin.token"), "claude-opus-5-5", "high", 32_000,
                Duration.ofSeconds(600), 250, 800_000, 380);
    }

    /** Nur http://127.0.0.1|localhost|::1:&lt;port&gt; ohne Pfad. Rein, testbar. */
    static URI loopback(String raw) {
        URI u = URI.create(raw.strip());
        boolean local;
        try {
            local = u.getHost() != null && InetAddress.getByName(u.getHost()).isLoopbackAddress();
        } catch (IOException e) {
            local = false;
        }
        if (!"http".equals(u.getScheme()) || !local || u.getPort() < 1 || (u.getPath() != null
                && !u.getPath().isEmpty())) {
            throw new IllegalArgumentException("nur http://127.0.0.1:<port>, nicht " + raw);
        }
        return u;
    }

    /**
     * Zusatz für den Bauplan-Prompt: der größere Rahmen. Englisch wie system-prompt.txt. Steht am Ende des
     * System-Prompts, damit der lokale Prompt (und sein Cache) unverändert bleibt.
     */
    static String hint(Config c) {
        return "\n\nYou are running as Claude with a much larger frame than the small local model: up to "
                + c.maxSteps() + " steps, up to " + c.maxExtent() + " blocks along each axis and up to "
                + c.maxBlocks() + " blocks in total; coordinates may reach ±" + coordLimit(c) + ". Ignore the smaller "
                + "limits stated above. When the order asks for something big, build it big, detailed and complete "
                + "(walls, floors, roofs, interiors, decoration) – but never exceed these limits.";
    }

    /** Koordinatengrenze der Claude-Pläne: so weit, dass max-ausdehnung in beide Richtungen passt. */
    static int coordLimit(Config c) {
        return Math.max(200, c.maxExtent());
    }

    /**
     * Anfragekörper für POST /v1/plan. Systemnachrichten werden zusammengefügt (die API kennt nur ein system), der Rest
     * wird zu verlauf. Rein, testbar.
     */
    static JsonObject body(Config c, List<JsonObject> messages, JsonObject schema, String schemaName) {
        StringBuilder system = new StringBuilder();
        JsonArray turns = new JsonArray();
        for (JsonObject m : messages) {
            String role = m.has("role") ? m.get("role").getAsString() : "user";
            String content = m.has("content") && m.get("content").isJsonPrimitive() ? m.get("content").getAsString()
                    : "";
            if (role.equals("system")) {
                system.append(system.isEmpty() ? "" : "\n\n").append(content);
            } else {
                JsonObject t = new JsonObject();
                t.addProperty("rolle", role.equals("assistant") ? "assistant" : "user");
                t.addProperty("text", content);
                turns.add(t);
            }
        }
        if ("bauplan".equals(schemaName)) {
            system.append(hint(c));
        }
        JsonObject b = new JsonObject();
        b.addProperty("modell", c.model());
        b.addProperty("aufwand", c.effort());
        b.addProperty("max_token", c.maxTokens());
        b.addProperty("system", system.toString());
        b.add("verlauf", turns);
        if (schema != null) {
            b.add("schema", schema);
        }
        return b;
    }

    CompletableFuture<LlmClient.Reply> complete(List<JsonObject> messages, JsonObject schema, String schemaName) {
        String token;
        try {
            token = Files.readString(config.tokenFile(), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            LAST_ERROR.set("Zeichen fehlt");
            return CompletableFuture.failedFuture(new LlmClient.LlmException("claude_zeichen_fehlt"));
        }
        if (token.length() < 32) {
            LAST_ERROR.set("Zeichen zu kurz");
            return CompletableFuture.failedFuture(new LlmClient.LlmException("claude_zeichen_fehlt"));
        }
        CALLS.incrementAndGet();
        long start = System.nanoTime();
        LOG.info(() -> "llm | claude | schema=" + schemaName + " modell=" + config.model() + " max_tokens="
                + config.maxTokens());
        HttpRequest req = HttpRequest.newBuilder(config.url().resolve("/v1/plan")).timeout(config.timeout())
                .header("Content-Type", "application/json").header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body(config, messages, schema, schemaName)),
                        StandardCharsets.UTF_8)).build();
        return http.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)).thenApply(r -> {
            long millis = (System.nanoTime() - start) / 1_000_000;
            JsonObject o;
            try {
                JsonElement el = JsonParser.parseString(r.body());
                o = el.isJsonObject() ? el.getAsJsonObject() : new JsonObject();
            } catch (RuntimeException e) {
                o = new JsonObject();
            }
            if (r.statusCode() != 200 || !o.has("text")) {
                String why = o.has("fehler") ? o.get("fehler").getAsString() : "HTTP " + r.statusCode();
                LAST_ERROR.set(why.length() > 200 ? why.substring(0, 200) : why);
                LOG.warning("llm | claude_fehler | status=" + r.statusCode() + " grund=" + LAST_ERROR.get());
                throw new LlmClient.LlmException("claude_http_" + r.statusCode());
            }
            int tokens = o.has("ausgabe_token") ? o.get("ausgabe_token").getAsInt() : 0;
            double cost = o.has("kosten_eur") ? o.get("kosten_eur").getAsDouble() : 0;
            MICRO_EUR.addAndGet(Math.round(cost * 1e6));
            LAST_OK_MS.set(System.currentTimeMillis());
            LAST_ERROR.set("");
            String stop = o.has("stopp") ? o.get("stopp").getAsString() : "";
            LOG.info(() -> String.format(Locale.ROOT, "llm | claude_antwort | ms=%d tokens=%d stopp=%s kosten_eur=%.4f",
                    millis, tokens, stop, cost));
            return new LlmClient.Reply(o.get("text").getAsString(), millis, tokens,
                    millis > 0 ? tokens * 1000.0 / millis : 0, COMPUTED_BY);
        });
    }
}
