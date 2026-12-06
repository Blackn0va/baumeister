package com.blackn0va.baumeister;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Was jeder Rechenknoten geleistet hat (2026-12-06, Nutzer: „erweiter noch viel mehr“): fertige, nachgebesserte und
 * verworfene Pläne, Token, Rechenzeit und die Serie verworfener Pläne in Folge.
 *
 * Warum: Ein Knoten ist der PC eines Mitspielers, oft mit kleinem Modell oder integrierter Grafik. Vorher wusste das
 * Plugin nicht einmal, WER gerechnet hatte – weder ein Dank an den Besitzer noch das Aussortieren eines PCs, der nur
 * Unbrauchbares liefert, war möglich. Die Serie zählt nur „verworfen“ (PlanReview.GiveUp); eine Nachbesserungsrunde
 * passiert auch der eigenen Grafikkarte und ist kein Makel.
 *
 * Datei: eine Zeile je Knoten „name=fertig,nachgebessert,verworfen,token,millis,serie“; Kommentare mit #. Unlesbare
 * Zeilen werden übersprungen (Statistik, keine Sicherheitsgrenze – die zieht das Relay).
 *
 * Threads: Hauptthread (BuildService.handleReply und Befehle). Fehler: IOException beim Speichern an den Aufrufer.
 */
final class NodeLedger {

    enum Outcome { ACCEPTED, REPAIRED, REJECTED }

    record Stats(long accepted, long repaired, long rejected, long tokens, long millis, int streak) {

        static final Stats EMPTY = new Stats(0, 0, 0, 0, 0, 0);

        Stats plus(Outcome o, int addTokens, long addMillis) {
            long t = tokens + Math.max(0, addTokens);
            long m = millis + Math.max(0, addMillis);
            return switch (o) {
                case ACCEPTED -> new Stats(accepted + 1, repaired, rejected, t, m, 0);
                case REPAIRED -> new Stats(accepted, repaired + 1, rejected, t, m, streak);
                case REJECTED -> new Stats(accepted, repaired, rejected + 1, t, m, streak + 1);
            };
        }

        /** Token je Sekunde über alle Antworten; 0 ohne Messung. */
        double tokensPerSecond() {
            return millis <= 0 ? 0 : tokens * 1000.0 / millis;
        }
    }

    private final Map<String, Stats> stats = new LinkedHashMap<>();

    Stats get(String name) {
        return stats.getOrDefault(name, Stats.EMPTY);
    }

    /** Ergebnis verbuchen; liefert den neuen Stand. */
    Stats record(String name, Outcome o, int tokens, long millis) {
        Stats next = get(name).plus(o, tokens, millis);
        stats.put(name, next);
        return next;
    }

    /** Serie auf 0 – nach einem Entzug, damit eine neue Freigabe nicht beim ersten Fehlschlag wieder fällt. */
    void clearStreak(String name) {
        Stats s = get(name);
        stats.put(name, new Stats(s.accepted(), s.repaired(), s.rejected(), s.tokens(), s.millis(), 0));
    }

    void forget(String name) {
        stats.remove(name);
    }

    /** Die fleißigsten zuerst (fertige Pläne, dann Token), höchstens limit. */
    List<Map.Entry<String, Stats>> top(int limit) {
        List<Map.Entry<String, Stats>> all = new ArrayList<>(stats.entrySet());
        all.sort(Comparator.comparingLong((Map.Entry<String, Stats> e) -> e.getValue().accepted()).reversed()
                .thenComparing(Comparator.comparingLong((Map.Entry<String, Stats> e) -> e.getValue().tokens())
                        .reversed())
                .thenComparing(Map.Entry::getKey));
        return all.subList(0, Math.min(limit, all.size()));
    }

    /**
     * Entziehen? Nur bei „verworfen“ und erreichter Serie; limit ≤ 0 = nie (fernverbindung.knoten.entzug-nach-
     * fehlschlägen). Rein, testbar.
     */
    static boolean revoke(Outcome o, Stats after, int limit) {
        return limit > 0 && o == Outcome.REJECTED && after.streak() >= limit;
    }

    static NodeLedger parse(String text) {
        NodeLedger l = new NodeLedger();
        for (String raw : text.split("\n")) {
            String line = raw.strip();
            int eq = line.indexOf('=');
            if (line.isEmpty() || line.startsWith("#") || eq <= 0) {
                continue;
            }
            String name = line.substring(0, eq);
            String[] f = line.substring(eq + 1).split(",");
            if (!NodeAdmin.NAME.matcher(name).matches() || f.length != 6) {
                continue;
            }
            try {
                l.stats.put(name, new Stats(Long.parseLong(f[0]), Long.parseLong(f[1]), Long.parseLong(f[2]),
                        Long.parseLong(f[3]), Long.parseLong(f[4]), Integer.parseInt(f[5])));
            } catch (NumberFormatException e) {
                // Statistik, keine Grenze: eine kaputte Zeile kostet nur diesen Knoten seine Zählung.
                continue;
            }
        }
        return l;
    }

    String render() {
        StringBuilder b = new StringBuilder("# Rechenknoten-Statistik (Baumeister-Plugin): "
                + "name=fertig,nachgebessert,verworfen,token,millis,serie\n");
        stats.forEach((n, s) -> b.append(n).append('=').append(s.accepted()).append(',').append(s.repaired())
                .append(',').append(s.rejected()).append(',').append(s.tokens()).append(',').append(s.millis())
                .append(',').append(s.streak()).append('\n'));
        return b.toString();
    }

    static NodeLedger load(Path file) throws IOException {
        return file == null || !Files.exists(file) ? new NodeLedger()
                : parse(Files.readString(file, StandardCharsets.UTF_8));
    }

    void save(Path file) throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".neu");
        Files.writeString(tmp, render(), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
