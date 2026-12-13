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
 * Verlauf über 7 Tage: je Minute CPU %, RAM %, Spieler, TPS (1 min). Vorher gab es nur 30 Minuten im Speicher
 * (HostStats) – „war heute Nacht jemand online, und lief der Server dabei rund?“ ließ sich nicht beantworten.
 *
 * 10 080 Punkte zu je 5 Zahlen; gespeichert alle 10 Minuten als Textdatei (eine Zeile je Minute, ~400 KB), atomar
 * ersetzt. Nach einem Neustart des Dashboards geht höchstens das letzte 10-Minuten-Stück verloren.
 * Abfrage verdichtet auf höchstens 600 Punkte (Mittelwert je Fach), damit die Seite auch für 7 Tage schnell zeichnet.
 *
 * Threads: record() aus dem Takt (1 × je Minute), query() von HTTP-Threads; synchronized.
 * Fehler: Speichern wird nach außen gegeben (Takt protokolliert), eine kaputte Zeile beim Laden übersprungen.
 */
final class Metriken {

    static final int KEEP = 7 * 24 * 60;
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
        double[][] cell = new double[7 * 24][6]; // minuten, mit_spielern, summe_spieler, spitze, summe_tps, n_tps
        for (Point p : points) {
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
        out.put("minuten", points.size());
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

    synchronized int size() {
        return points.size();
    }
}
