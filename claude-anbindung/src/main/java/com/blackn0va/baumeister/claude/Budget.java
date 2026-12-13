package com.blackn0va.baumeister.claude;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;

/**
 * Monatsbudget für die Claude API (Wunsch 2026-12-06: „monatlich 100 € Guthaben“).
 *
 * Fail-closed: Vor JEDER Anfrage wird der schlimmste Fall reserviert – geschätzte Eingabe (Zeichen ÷ 3, also eher
 * zu viel) plus volle max_tokens als Ausgabe. Passt das nicht mehr unter das Limit, geht die Anfrage gar nicht erst
 * raus. Nach der Antwort wird die Reservierung durch die echten Zahlen aus usage ersetzt. Bricht eine Anfrage ab,
 * bleibt die Reservierung stehen (lieber zu teuer gerechnet als über das Guthaben).
 *
 * Preise in US-Dollar je Million Token (Stand der Preisliste 2026-11-03); Denken wird als Ausgabe abgerechnet und
 * steckt in output_tokens. Euro = Dollar × kurs. Vorgabe kurs = 1,0: Der Dollar war 2026 schwächer als der Euro, so
 * zählt das Budget eher zu viel. Wer einen kleineren Kurs einträgt, holt mehr aus dem Guthaben, aber genauer wird es
 * erst mit dem echten Kurs.
 *
 * Gespeichert je Monat (UTC) in einer Datei: monat, mikro_eur (1 € = 1 000 000), anfragen. Ein neuer Monat beginnt
 * bei 0. Threads: alle Methoden synchronized. Fehler: IOException beim Speichern wird nach außen gegeben – ohne
 * gespeicherten Verbrauch keine Anfrage (fail-closed).
 */
final class Budget {

    /** USD je Million Token: {Eingabe, Ausgabe}. Nur diese Modelle sind erlaubt. */
    static final Map<String, double[]> PRICES = Map.of(
            "claude-opus-5-5", new double[] {4.00, 20.00},
            "claude-sonnet-5-5", new double[] {2.00, 10.00},
            "claude-haiku-5-5", new double[] {0.10, 0.50});

    private final Path file;
    private final Clock clock;
    private final long limitMicro;
    private final double rate;
    private YearMonth month;
    private long spentMicro;
    private long requests;
    /**
     * Verbrauch je Tag (UTC) im laufenden Monat (2026-12-08, für das Diagramm im Dashboard). Vorher gab es nur die
     * Monatssumme – ob ein einzelner Abend mit riesigen Bauten 5 € gekostet hat, sah man nicht.
     */
    private final java.util.TreeMap<String, Long> days = new java.util.TreeMap<>();

    Budget(Path file, Clock clock, double limitEur, double rate) throws IOException {
        this.file = file;
        this.clock = clock;
        this.limitMicro = Math.round(limitEur * 1_000_000);
        this.rate = rate;
        load();
    }

    /** Kosten in Mikro-Euro für so viele Token. */
    long cost(String model, long inputTokens, long outputTokens) {
        double[] p = PRICES.get(model);
        if (p == null) {
            throw new IllegalArgumentException("Modell nicht erlaubt: " + model);
        }
        return Math.round((inputTokens * p[0] + outputTokens * p[1]) * rate);
    }

    /** US-Cent (Managed Agents: list_cost, budget) in Mikro-Euro, mit demselben Kurs wie die Tokenpreise. */
    long usdCentsToMicro(long cents) {
        return Math.round(cents * 10_000.0 * rate);
    }

    /** Schätzung der Eingabe: Zeichen ÷ 3 (Deutsch hat eher 3,5–4 Zeichen je Token – so wird zu viel gerechnet). */
    static long estimateTokens(long chars) {
        return chars / 3 + 1;
    }

    /** Reservieren; leer = erlaubt (Kennzahl der Reservierung), sonst der Grund der Ablehnung. */
    synchronized Optional<String> reserve(long micro) throws IOException {
        rollover();
        if (spentMicro + micro > limitMicro) {
            return Optional.of(String.format(java.util.Locale.GERMANY,
                    "Monatsbudget reicht nicht: %.2f € von %.2f € verbraucht, diese Anfrage kann bis zu %.2f € kosten.",
                    spentMicro / 1e6, limitMicro / 1e6, micro / 1e6));
        }
        spentMicro += micro;
        requests++;
        days.merge(today(), micro, Long::sum);
        save();
        return Optional.empty();
    }

    /** Reservierung durch die echten Kosten ersetzen. */
    synchronized void settle(long reservedMicro, long actualMicro) throws IOException {
        rollover();
        spentMicro = Math.max(0, spentMicro - reservedMicro + actualMicro);
        days.merge(today(), actualMicro - reservedMicro, Long::sum);
        days.replaceAll((k, v) -> Math.max(0, v));
        save();
    }

    synchronized Map<String, Object> status() throws IOException {
        rollover();
        Map<String, Object> perDay = new java.util.LinkedHashMap<>();
        days.forEach((k, v) -> perDay.put(k, v / 1e6));
        return Map.of("monat", month.toString(), "ausgegeben_eur", spentMicro / 1e6, "limit_eur", limitMicro / 1e6,
                "anfragen", requests, "kurs_usd_eur", rate, "tage_eur", perDay);
    }

    private String today() {
        return java.time.LocalDate.now(clock.withZone(ZoneOffset.UTC)).toString();
    }

    private void rollover() throws IOException {
        YearMonth now = YearMonth.now(clock.withZone(ZoneOffset.UTC));
        if (!now.equals(month)) {
            month = now;
            spentMicro = 0;
            requests = 0;
            days.clear();
            save();
        }
    }

    private void load() throws IOException {
        month = YearMonth.now(clock.withZone(ZoneOffset.UTC));
        if (!Files.exists(file)) {
            return;
        }
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        if (month.toString().equals(p.getProperty("monat"))) {
            try {
                spentMicro = Long.parseLong(p.getProperty("mikro_eur", "0"));
                requests = Long.parseLong(p.getProperty("anfragen", "0"));
                for (String k : p.stringPropertyNames()) {
                    if (k.startsWith("tag.") && k.substring(4).matches("\\d{4}-\\d{2}-\\d{2}")) {
                        days.put(k.substring(4), Long.parseLong(p.getProperty(k)));
                    }
                }
            } catch (NumberFormatException e) {
                // Kaputte Datei: Nicht bei 0 anfangen (das hieße „Budget wieder voll“), sondern sperren.
                throw new IOException("Verbrauchsdatei kaputt – erst prüfen, dann löschen: " + file, e);
            }
        }
    }

    private void save() throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".neu");
        StringBuilder b = new StringBuilder("monat=" + month + "\nmikro_eur=" + spentMicro + "\nanfragen=" + requests
                + "\n");
        days.forEach((k, v) -> b.append("tag.").append(k).append('=').append(v).append('\n'));
        Files.writeString(tmp, b, StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
