package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Verlauf über 8 Tage: je Minute CPU %, RAM %, Spieler, TPS (1 min). Vorher gab es nur 30 Minuten im Speicher
 * (HostStats) – „war heute Nacht jemand online, und lief der Server dabei rund?“ ließ sich nicht beantworten.
 *
 * 11 520 Punkte zu je 5 Zahlen; gespeichert alle 10 Minuten als Textdatei (eine Zeile je Minute, ~460 KB), atomar
 * ersetzt. Acht statt sieben Tage (2026-12-13): Der Vergleich „heute gegenüber demselben Wochentag letzte Woche“
 * braucht den Tag vor sieben Tagen ab Mitternacht – mit genau sieben Tagen fehlte dessen Vormittag immer. Nach einem Neustart des Dashboards geht höchstens das letzte 10-Minuten-Stück verloren.
 * Abfrage verdichtet auf höchstens 600 Punkte (Mittelwert je Fach), damit die Seite auch für 7 Tage schnell zeichnet.
 *
 * Threads: record() aus dem Takt (1 × je Minute), query() von HTTP-Threads; synchronized.
 * Fehler: Speichern wird nach außen gegeben (Takt protokolliert), eine kaputte Zeile beim Laden übersprungen.
 */
final class Metriken {

    static final int KEEP = 8 * 24 * 60;
    /** Die Heatmap zeigt genau eine Woche – jede Zelle steht für einen Tag, nicht für einen Durchschnitt. */
    static final long HEATMAP_MS = 7 * 86_400_000L;
    /** Ein Vergleichsfenster mit weniger Messminuten taugt nicht für einen Trend (Dashboard lief da nicht). */
    static final int MIN_VERGLEICH_MIN = 30;
    static final int MAX_POINTS = 600;

    /** zeit_ms, cpu, ram, spieler, tps – fehlend = -1. */
    record Point(long time, double cpu, double ram, double players, double tps) {
    }

    private final Path file;
    private final Deque<Point> points = new ArrayDeque<>();

    Metriken(Path file) throws IOException {
        this.file = file;
        if (Files.exists(file)) {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String[] f = line.split(";");
                if (f.length != 5) {
                    continue;
                }
                try {
                    points.addLast(new Point(Long.parseLong(f[0]), Double.parseDouble(f[1]),
                            Double.parseDouble(f[2]), Double.parseDouble(f[3]), Double.parseDouble(f[4])));
                } catch (NumberFormatException e) {
                    continue; // kaputte Zeile: Punkt fehlt, Rest bleibt
                }
            }
            while (points.size() > KEEP) {
                points.removeFirst();
            }
        }
    }

    synchronized void record(Point p) {
        points.addLast(p);
        while (points.size() > KEEP) {
            points.removeFirst();
        }
    }

    synchronized void save() throws IOException {
        StringBuilder b = new StringBuilder(points.size() * 40);
        for (Point p : points) {
            b.append(p.time).append(';').append(r(p.cpu)).append(';').append(r(p.ram)).append(';')
                    .append(r(p.players)).append(';').append(r(p.tps)).append('\n');
        }
        Path tmp = file.resolveSibling(file.getFileName() + ".neu");
        Files.writeString(tmp, b, StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static double r(double v) {
        return Math.round(v * 10) / 10.0;
    }

    /** Punkte der letzten {@code minutes} Minuten bis {@code now}, verdichtet auf höchstens MAX_POINTS. */
    synchronized List<Object> query(long now, int minutes) {
        long from = now - minutes * 60_000L;
        List<Point> sel = new ArrayList<>();
        for (Point p : points) {
            if (p.time >= from) {
                sel.add(p);
            }
        }
        List<Object> out = new ArrayList<>();
        int bucket = Math.max(1, (int) Math.ceil(sel.size() / (double) MAX_POINTS));
        for (int i = 0; i < sel.size(); i += bucket) {
            List<Point> part = sel.subList(i, Math.min(sel.size(), i + bucket));
            out.add(List.of(part.get(part.size() - 1).time, avg(part, 0), avg(part, 1), max(part), avg(part, 3)));
        }
        return out;
    }

    /**
     * Rohpunkte ab {@code from} (Kopie). Für die Wochenbilanz: Sie braucht jede Minute (Spielerminuten, Stunden ohne
     * Antwort), die verdichtete Abfrage oben mittelt diese Einzelheiten weg.
     */
    synchronized List<Point> since(long from) {
        List<Point> out = new ArrayList<>();
        for (Point p : points) {
            if (p.time >= from) {
                out.add(p);
            }
        }
        return out;
    }

    private static double avg(List<Point> part, int which) {
        double sum = 0;
        int n = 0;
        for (Point p : part) {
            double v = switch (which) {
                case 0 -> p.cpu;
                case 1 -> p.ram;
                default -> p.tps;
            };
            if (v >= 0) {
                sum += v;
                n++;
            }
        }
        return n == 0 ? -1 : Math.round(sum / n * 10) / 10.0;
    }

    /** Spieler: Höchstwert im Fach (ein kurzer Besuch soll im 7-Tage-Bild nicht verschwinden). */
    private static double max(List<Point> part) {
        double m = -1;
        for (Point p : part) {
            m = Math.max(m, p.players);
        }
        return m;
    }

    /**
     * Aktivität je Wochentag und Stunde aus dem 7-Tage-Verlauf (2026-12-08): „Wann wird gespielt, und wann ist ein
     * Neustart am wenigsten störend?“ – vorher nur aus der Kurve zu erraten. Je Zelle [wochentag 1–7 (Mo–So), stunde,
     * gemessene Minuten, Minuten mit Spielern, Spieler im Mittel, Spitze, TPS im Mittel]; Zellen ohne Messung fehlen.
     * Sieben Tage heißt: jede Zelle steht für genau einen Tag – die Karte zeigt die letzte Woche, keinen Durchschnitt.
     */
    synchronized Map<String, Object> heatmap(ZoneId zone) {
        // Seit es acht Tage Verlauf gibt, fiele der älteste Tag sonst auf dieselben Zellen wie heute.
        long from = points.isEmpty() ? 0 : points.getLast().time - HEATMAP_MS;
        double[][] cell = new double[7 * 24][6]; // minuten, mit_spielern, summe_spieler, spitze, summe_tps, n_tps
        int counted = 0;
        for (Point p : points) {
            if (p.time <= from) {
                continue;
            }
            counted++;
            ZonedDateTime t = Instant.ofEpochMilli(p.time).atZone(zone);
            double[] c = cell[(t.getDayOfWeek().getValue() - 1) * 24 + t.getHour()];
            c[0]++;
            if (p.players > 0) {
                c[1]++;
            }
            if (p.players >= 0) {
                c[2] += p.players;
                c[3] = Math.max(c[3], p.players);
            }
            if (p.tps >= 0) {
                c[4] += p.tps;
                c[5]++;
            }
        }
        List<Object> cells = new ArrayList<>();
        double busiest = -1;
        int busiestIdx = -1;
        for (int i = 0; i < cell.length; i++) {
            double[] c = cell[i];
            if (c[0] == 0) {
                continue;
            }
            double avg = Math.round(c[2] / c[0] * 100) / 100.0;
            cells.add(List.of(i / 24 + 1, i % 24, (long) c[0], (long) c[1], avg, (long) c[3],
                    c[5] == 0 ? -1 : Math.round(c[4] / c[5] * 10) / 10.0));
            if (avg > busiest) {
                busiest = avg;
                busiestIdx = i;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("zellen", cells);
        out.put("zeitzone", zone.getId());
        out.put("minuten", counted);
        out.put("voll", busiestIdx < 0 ? List.of() : List.of(busiestIdx / 24 + 1, busiestIdx % 24));
        return out;
    }

    /** Heute seit Mitternacht (Zone): Spitze Spieler, Minuten mit Spielern, TPS-Mittel, CPU-Mittel. */
    synchronized Map<String, Object> today(long now, ZoneId zone) {
        long from = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli();
        double peak = 0;
        int withPlayers = 0;
        double tpsSum = 0;
        int tpsN = 0;
        double cpuSum = 0;
        int cpuN = 0;
        int minutes = 0;
        for (Point p : points) {
            if (p.time < from || p.time > now) {
                continue;
            }
            minutes++;
            peak = Math.max(peak, p.players);
            if (p.players > 0) {
                withPlayers++;
            }
            if (p.tps >= 0) {
                tpsSum += p.tps;
                tpsN++;
            }
            if (p.cpu >= 0) {
                cpuSum += p.cpu;
                cpuN++;
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("gemessen_min", minutes);
        m.put("spitze_spieler", (long) peak);
        m.put("minuten_mit_spielern", withPlayers);
        m.put("tps_mittel", tpsN == 0 ? -1 : Math.round(tpsSum / tpsN * 10) / 10.0);
        m.put("cpu_mittel", cpuN == 0 ? -1 : Math.round(cpuSum / cpuN * 10) / 10.0);
        return m;
    }

    /**
     * Heute gegenüber gestern und demselben Wochentag letzte Woche (2026-12-13, Ausbau „Übersicht“): je dasselbe
     * Fenster von Mitternacht bis zur jetzigen Uhrzeit – sonst stünde ein halber Tag gegen einen ganzen, und um 9 Uhr
     * sähe jeder Tag wie ein Einbruch aus. Tage über die Zone gerechnet (Sommerzeit: 23 oder 25 Stunden).
     *
     * Ergebnis: heute/gestern/vorwoche je {@link #fenster}, dazu „trend“ je Kennzahl mit Unterschied zu gestern und
     * Vorwoche (null, wenn eines der Fenster kaum gemessen ist – kein Trend aus Lücken).
     */
    synchronized Map<String, Object> vergleich(long now, ZoneId zone) {
        ZonedDateTime jetzt = Instant.ofEpochMilli(now).atZone(zone);
        ZonedDateTime mitternacht = jetzt.toLocalDate().atStartOfDay(zone);
        Map<String, Object> heute = fenster(mitternacht.toInstant().toEpochMilli(), now);
        Map<String, Object> gestern = fenster(mitternacht.minusDays(1).toInstant().toEpochMilli(),
                jetzt.minusDays(1).toInstant().toEpochMilli());
        Map<String, Object> vorwoche = fenster(mitternacht.minusDays(7).toInstant().toEpochMilli(),
                jetzt.minusDays(7).toInstant().toEpochMilli());
        Map<String, Object> trend = new LinkedHashMap<>();
        for (String k : List.of("spielerstunden", "spitze_spieler", "tps_mittel", "cpu_mittel", "antwort_prozent")) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("gestern", trend(heute, gestern, k));
            t.put("vorwoche", trend(heute, vorwoche, k));
            trend.put(k, t);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("heute", heute);
        out.put("gestern", gestern);
        out.put("vorwoche", vorwoche);
        out.put("trend", trend);
        return out;
    }

    /**
     * Kennzahlen eines Zeitfensters [from, to]: gemessene Minuten, Spielerstunden, Spitze, Minuten mit Spielern, TPS-
     * und CPU-Mittel, Anteil der Minuten, in denen der Server antwortete (TPS bekannt). Fehlend = -1.
     */
    synchronized Map<String, Object> fenster(long from, long to) {
        int minutes = 0;
        int answered = 0;
        int withPlayers = 0;
        double playerMinutes = 0;
        double peak = 0;
        double tpsSum = 0;
        int tpsN = 0;
        double cpuSum = 0;
        int cpuN = 0;
        for (Point p : points) {
            if (p.time < from || p.time > to) {
                continue;
            }
            minutes++;
            if (p.tps >= 0) {
                answered++;
                tpsSum += p.tps;
                tpsN++;
            }
            if (p.players > 0) {
                withPlayers++;
                playerMinutes += p.players;
            }
            peak = Math.max(peak, p.players);
            if (p.cpu >= 0) {
                cpuSum += p.cpu;
                cpuN++;
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("gemessen_min", minutes);
        m.put("spielerstunden", Math.round(playerMinutes / 60.0 * 10) / 10.0);
        m.put("spitze_spieler", (long) peak);
        m.put("minuten_mit_spielern", withPlayers);
        m.put("tps_mittel", tpsN == 0 ? -1 : Math.round(tpsSum / tpsN * 10) / 10.0);
        m.put("cpu_mittel", cpuN == 0 ? -1 : Math.round(cpuSum / cpuN * 10) / 10.0);
        m.put("antwort_prozent", minutes == 0 ? -1 : Math.round(1000.0 * answered / minutes) / 10.0);
        return m;
    }

    /**
     * Unterschied einer Kennzahl zwischen zwei Fenstern: {differenz, prozent (oder null bei 0 vorher), richtung
     * hoch/runter/gleich}. null, wenn eines der Fenster unter {@link #MIN_VERGLEICH_MIN} gemessenen Minuten liegt oder
     * der Wert fehlt (-1). „gleich“ unter 2 % bzw. 0,05 – sonst flackerten Pfeile bei Rundungsrauschen. Rein, testbar.
     */
    static Map<String, Object> trend(Map<String, Object> jetzt, Map<String, Object> vorher, String key) {
        if (((Number) jetzt.get("gemessen_min")).intValue() < MIN_VERGLEICH_MIN
                || ((Number) vorher.get("gemessen_min")).intValue() < MIN_VERGLEICH_MIN) {
            return null;
        }
        double a = ((Number) jetzt.get(key)).doubleValue();
        double b = ((Number) vorher.get(key)).doubleValue();
        if (a < 0 || b < 0) {
            return null;
        }
        double diff = Math.round((a - b) * 10) / 10.0;
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("differenz", diff);
        t.put("prozent", b == 0 ? null : Math.round((a - b) / b * 1000) / 10.0);
        boolean gleich = Math.abs(a - b) < 0.05 || b != 0 && Math.abs(a - b) / b < 0.02;
        t.put("richtung", gleich ? "gleich" : a > b ? "hoch" : "runter");
        return t;
    }

    synchronized int size() {
        return points.size();
    }
}
