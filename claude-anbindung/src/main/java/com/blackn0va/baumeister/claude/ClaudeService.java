package com.blackn0va.baumeister.claude;

import com.anthropic.client.AnthropicClient;
import com.anthropic.core.JsonValue;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.TextBlock;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Eine Frage an Claude, mit Budgetprüfung davor und Abrechnung danach.
 *
 * Modell: claude-opus-5-5 als Vorgabe, wählbar sind nur die Modelle aus {@link Budget#PRICES}. Denken läuft adaptiv
 * (Vorgabe der Modelle, deshalb kein thinking-Feld); die Tiefe steuert effort (Vorgabe „medium“ wie bei Opus 5.5).
 * Server-seitige Ausweichmodelle bei einer Ablehnung („fallbacks: default“, Beta server-side-fallback-2026-07-01) sind
 * an: Statt eines leeren „refusal“ antwortet dann ein passendes anderes Modell. Abgerechnet wird nach dem Modell, das
 * tatsächlich geantwortet hat (m.model()), mindestens aber zum Preis des gewählten.
 *
 * Threads: beliebig (der SDK-Client ist threadsicher, Budget synchronized). Fehler: {@link Failure} mit deutschem Text
 * und HTTP-Status für das Dashboard. Weder Schlüssel noch Fragetext gehen ins Log.
 */
final class ClaudeService {

    static final String DEFAULT_MODEL = "claude-opus-5-5";
    static final long MAX_TOKENS = 16_000;
    static final int MAX_MESSAGES = 40;
    static final int MAX_CHARS = 200_000;
    private static final Logger LOG = Logger.getLogger("claude");

    static final class Failure extends Exception {
        private static final long serialVersionUID = 1L;
        final int status;

        Failure(int status, String message) {
            super(message, null, false, false);
            this.status = status;
        }
    }

    record Turn(String role, String text) {
    }

    interface Api {
        Message create(MessageCreateParams params);
    }

    private final Optional<Api> api;
    private final Budget budget;

    ClaudeService(Optional<AnthropicClient> client, Budget budget) {
        this(client.map(c -> (Api) p -> c.messages().create(p)), budget, true);
    }

    ClaudeService(Optional<Api> api, Budget budget, boolean marker) {
        this.api = api;
        this.budget = budget;
    }

    boolean keyPresent() {
        return api.isPresent();
    }

    Map<String, Object> ask(String model, String system, List<Turn> turns, String effort) throws Failure, IOException {
        String m = model == null || model.isBlank() ? DEFAULT_MODEL : model;
        if (!Budget.PRICES.containsKey(m)) {
            throw new Failure(400, "Modell nicht erlaubt: " + m);
        }
        if (turns.isEmpty() || turns.size() > MAX_MESSAGES || !"user".equals(turns.get(turns.size() - 1).role())) {
            throw new Failure(400, "Verlauf leer, zu lang oder endet nicht mit einer Frage.");
        }
        long chars = system == null ? 0 : system.length();
        for (Turn t : turns) {
            if (!"user".equals(t.role()) && !"assistant".equals(t.role())) {
                throw new Failure(400, "Unbekannte Rolle im Verlauf.");
            }
            chars += t.text().length();
        }
        if (chars > MAX_CHARS) {
            throw new Failure(413, "Verlauf zu lang (" + chars + " Zeichen, höchstens " + MAX_CHARS + ").");
        }
        OutputConfig.Effort e = switch (effort == null ? "medium" : effort) {
            case "low" -> OutputConfig.Effort.LOW;
            case "high" -> OutputConfig.Effort.HIGH;
            case "medium" -> OutputConfig.Effort.MEDIUM;
            default -> throw new Failure(400, "Aufwand nur low, medium oder high.");
        };
        if (api.isEmpty()) {
            throw new Failure(503, "Kein API-Schlüssel hinterlegt (siehe claude-anbindung/README.md).");
        }
        long reserved = budget.cost(m, Budget.estimateTokens(chars), MAX_TOKENS);
        Optional<String> refused = budget.reserve(reserved);
        if (refused.isPresent()) {
            throw new Failure(402, refused.get());
        }
        MessageCreateParams.Builder b = MessageCreateParams.builder()
                .model(m)
                .maxTokens(MAX_TOKENS)
                .outputConfig(OutputConfig.builder().effort(e).build())
                .putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
                .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"));
        if (system != null && !system.isBlank()) {
            b.system(system);
        }
        for (Turn t : turns) {
            if (t.role().equals("user")) {
                b.addUserMessage(t.text());
            } else {
                b.addAssistantMessage(t.text());
            }
        }
        long started = System.nanoTime();
        Message msg;
        try {
            msg = api.get().create(b.build());
        } catch (AnthropicServiceException ex) {
            LOG.warning("claude | api_fehler | status=" + ex.statusCode() + " typ=" + ex.type().map(Object::toString)
                    .orElse("-"));
            throw new Failure(502, "Claude API meldet " + ex.statusCode() + ": "
                    + ex.apiMessage().orElse(ex.getClass().getSimpleName()));
        } catch (AnthropicIoException ex) {
            LOG.warning("claude | netz_fehler | grund=" + ex.getClass().getSimpleName());
            throw new Failure(504, "Claude API nicht erreichbar: " + ex.getMessage());
        }
        long in = msg.usage().inputTokens();
        long out = msg.usage().outputTokens();
        String answered = msg.model().toString();
        long actual = budget.cost(m, in, out);
        if (Budget.PRICES.containsKey(answered)) {
            actual = Math.max(actual, budget.cost(answered, in, out));
        }
        budget.settle(reserved, actual);
        String text = msg.content().stream().flatMap(bl -> bl.text().stream()).map(TextBlock::text)
                .collect(Collectors.joining("\n"));
        String stop = msg.stopReason().map(Object::toString).orElse("");
        LOG.info("claude | antwort | modell=" + answered + " ein=" + in + " aus=" + out + " mikro_eur=" + actual
                + " stopp=" + stop + " ms=" + (System.nanoTime() - started) / 1_000_000);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("text", text);
        r.put("modell", answered);
        r.put("stopp", stop);
        r.put("eingabe_token", in);
        r.put("ausgabe_token", out);
        r.put("kosten_eur", actual / 1e6);
        r.put("budget", budget.status());
        return r;
    }

    Map<String, Object> status() throws IOException {
        Map<String, Object> m = new LinkedHashMap<>(budget.status());
        m.put("schlüssel", keyPresent());
        m.put("modelle", Budget.PRICES.keySet().stream().sorted().toList());
        m.put("vorgabe", DEFAULT_MODEL);
        return m;
    }
}
