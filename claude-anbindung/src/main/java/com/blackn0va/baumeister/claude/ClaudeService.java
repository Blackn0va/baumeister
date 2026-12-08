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

        /** Gestreamt und zur fertigen Nachricht gesammelt – für große max_tokens (sonst HTTP-Frist der SDK). */
        default Message stream(MessageCreateParams params) {
            return create(params);
        }
    }

    /** Baupläne für das Plugin: Ausgabe bis 64 000 Token (gestreamt), mehr gibt die Anbindung nicht frei. */
    static final long PLAN_MAX_TOKENS = 64_000;
    /** Schlüssel, die Structured Outputs nicht kennen – sie fallen aus dem Schema, das Plugin prüft selbst nach. */
    static final java.util.Set<String> UNSUPPORTED = java.util.Set.of("minimum", "maximum", "exclusiveMinimum",
            "exclusiveMaximum", "minLength", "maxLength", "maxItems", "multipleOf", "pattern", "format");

    private final Optional<Api> api;
    private final Budget budget;
    /**
     * Schemata, die die API als Structured Output abgelehnt hat (Hash des bereinigten Schemas). Gemessen 2026-12-08 auf
     * dev01: plan-schema.json des Plugins → 400 „Schema is too complex.“. Ohne dieses Gedächtnis kostete jeder Plan
     * einen vergeblichen ersten Aufruf; jetzt geht ein abgelehntes Schema gleich als Text in den Prompt.
     */
    private final java.util.Set<Integer> tooComplex = java.util.concurrent.ConcurrentHashMap.newKeySet();

    ClaudeService(Optional<AnthropicClient> client, Budget budget) {
        this(client.map(ClaudeService::api), budget, true);
    }

    private static Api api(AnthropicClient c) {
        return new Api() {
            @Override
            public Message create(MessageCreateParams params) {
                return c.messages().create(params);
            }

            @Override
            public Message stream(MessageCreateParams params) {
                com.anthropic.helpers.MessageAccumulator acc = com.anthropic.helpers.MessageAccumulator.create();
                try (com.anthropic.core.http.StreamResponse<com.anthropic.models.messages.RawMessageStreamEvent> s =
                        c.messages().createStreaming(params)) {
                    s.stream().forEach(acc::accumulate);
                }
                return acc.message();
            }
        };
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

    /**
     * Bauplan oder Begleiter-Antwort für das Baumeister-Plugin (2026-12-08): Ersatz, wenn kein lokales Modell läuft,
     * oder auf Wunsch für große Bauten. Antwort als JSON nach dem mitgeschickten Schema (Structured Outputs).
     *
     * Das Schema des Plugins ist für die Grammatik von llama-server geschrieben (Zahlengrenzen, maxLength, maxItems);
     * Structured Outputs kennt diese Schlüssel nicht und lehnte die Anfrage ab. Sie fallen deshalb heraus (sanitize) –
     * die Grenzen prüft das Plugin ohnehin selbst (PlanParser). Lehnt die API das Schema trotzdem ab (400), geht
     * dieselbe Anfrage einmal ohne format, mit dem Schema als Text im System-Prompt.
     * Gestreamt, weil große Pläne mehr Token brauchen, als die SDK ohne Stream zulässt.
     */
    Map<String, Object> plan(String model, String system, List<Turn> turns, String effort, long maxTokens,
            Json.Value schema) throws Failure, IOException {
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
        long tokens = Math.max(1_000, Math.min(PLAN_MAX_TOKENS, maxTokens));
        OutputConfig.Effort e = switch (effort == null ? "high" : effort) {
            case "low" -> OutputConfig.Effort.LOW;
            case "medium" -> OutputConfig.Effort.MEDIUM;
            case "high" -> OutputConfig.Effort.HIGH;
            case "xhigh" -> OutputConfig.Effort.XHIGH;
            default -> throw new Failure(400, "Aufwand nur low, medium, high oder xhigh.");
        };
        if (api.isEmpty()) {
            throw new Failure(503, "Kein API-Schlüssel hinterlegt (siehe claude-anbindung/README.md).");
        }
        long reserved = budget.cost(m, Budget.estimateTokens(chars), tokens);
        Optional<String> refused = budget.reserve(reserved);
        if (refused.isPresent()) {
            throw new Failure(402, refused.get());
        }
        Object plainSchema = schema == null ? null : sanitize(schema);
        long started = System.nanoTime();
        Message msg;
        String via = plainSchema == null ? "ohne" : "schema";
        int schemaKey = plainSchema == null ? 0 : plainSchema.hashCode();
        try {
            try {
                if (plainSchema != null && tooComplex.contains(schemaKey)) {
                    via = "prompt";
                }
                msg = api.get().stream(planParams(m, system, turns, e, tokens, plainSchema, via.equals("prompt")));
            } catch (AnthropicServiceException ex) {
                if (plainSchema == null || ex.statusCode() != 400 || via.equals("prompt")) {
                    throw ex;
                }
                LOG.warning("claude | schema_abgelehnt | grund=" + ex.apiMessage().orElse("-") + " – ohne format");
                tooComplex.add(schemaKey);
                via = "prompt";
                msg = api.get().stream(planParams(m, system, turns, e, tokens, plainSchema, true));
            }
        } catch (AnthropicServiceException ex) {
            budget.settle(reserved, 0);
            LOG.warning("claude | api_fehler | status=" + ex.statusCode() + " typ=" + ex.type().map(Object::toString)
                    .orElse("-"));
            throw new Failure(502, "Claude API meldet " + ex.statusCode() + ": "
                    + ex.apiMessage().orElse(ex.getClass().getSimpleName()));
        } catch (AnthropicIoException ex) {
            budget.settle(reserved, 0);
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
        long ms = (System.nanoTime() - started) / 1_000_000;
        LOG.info("claude | plan | modell=" + answered + " ein=" + in + " aus=" + out + " mikro_eur=" + actual
                + " stopp=" + stop + " format=" + via + " ms=" + ms);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("text", text);
        r.put("modell", answered);
        r.put("stopp", stop);
        r.put("eingabe_token", in);
        r.put("ausgabe_token", out);
        r.put("ms", ms);
        r.put("kosten_eur", actual / 1e6);
        r.put("format", via);
        return r;
    }

    private static MessageCreateParams planParams(String model, String system, List<Turn> turns,
            OutputConfig.Effort effort, long tokens, Object schema, boolean schemaInPrompt) {
        OutputConfig.Builder oc = OutputConfig.builder().effort(effort);
        String sys = system == null ? "" : system;
        if (schema != null && !schemaInPrompt) {
            com.anthropic.models.messages.JsonOutputFormat.Schema.Builder sb =
                    com.anthropic.models.messages.JsonOutputFormat.Schema.builder();
            ((Map<?, ?>) schema).forEach((k, v) -> sb.putAdditionalProperty(String.valueOf(k), JsonValue.from(v)));
            oc.format(com.anthropic.models.messages.JsonOutputFormat.builder().schema(sb.build()).build());
        } else if (schema != null) {
            sys = sys + "\n\nAntworte ausschließlich mit einem JSON-Objekt nach diesem JSON-Schema, ohne Text davor "
                    + "oder danach:\n" + Json.write(schema);
        }
        MessageCreateParams.Builder b = MessageCreateParams.builder()
                .model(model)
                .maxTokens(tokens)
                .outputConfig(oc.build())
                .putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
                .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"));
        if (!sys.isBlank()) {
            b.system(sys);
        }
        for (Turn t : turns) {
            if (t.role().equals("user")) {
                b.addUserMessage(t.text());
            } else {
                b.addAssistantMessage(t.text());
            }
        }
        return b.build();
    }

    /**
     * Schema des Plugins → einfache Java-Objekte für Structured Outputs: unbekannte Schlüssel weg (UNSUPPORTED),
     * minItems über 1 weg, jedes Objekt mit properties bekommt additionalProperties:false. Rein, testbar.
     */
    static Object sanitize(Json.Value v) {
        if (v instanceof Json.Obj o) {
            Map<String, Object> m = new LinkedHashMap<>();
            o.fields().forEach((k, x) -> {
                if (UNSUPPORTED.contains(k)) {
                    return;
                }
                if (k.equals("minItems") && x instanceof Json.Num n && n.exactLong().orElse(0) > 1) {
                    return;
                }
                m.put(k, sanitize(x));
            });
            if (m.containsKey("properties") && !m.containsKey("additionalProperties")) {
                m.put("additionalProperties", false);
            }
            return m;
        }
        if (v instanceof Json.Arr a) {
            return a.items().stream().map(ClaudeService::sanitize).toList();
        }
        if (v instanceof Json.Str s) {
            return s.value();
        }
        if (v instanceof Json.Num n) {
            return n.exactLong().isPresent() ? (Object) n.exactLong().getAsLong() : Double.parseDouble(n.text());
        }
        if (v instanceof Json.Bool b) {
            return b.value();
        }
        return null;
    }

    Map<String, Object> status() throws IOException {
        Map<String, Object> m = new LinkedHashMap<>(budget.status());
        m.put("schlüssel", keyPresent());
        m.put("modelle", Budget.PRICES.keySet().stream().sorted().toList());
        m.put("vorgabe", DEFAULT_MODEL);
        return m;
    }
}
