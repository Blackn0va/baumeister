package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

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

    synchronized int size() {
        return points.size();
    }
}
