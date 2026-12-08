package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Bewegungsspuren der Spieler (2026-12-07): Wo war jemand in den letzten 24 Stunden?
 *
 * Gespeist aus denselben Positionen wie die Karte (Leitstand.positions, RCON „data get entity“), alle 15 s, solange
 * jemand online ist. Ein Punkt kommt nur dazu, wenn sich der Spieler mindestens {@link #MIN_STEP} Blöcke bewegt oder
 * die Welt gewechselt hat – wer AFK steht, füllt die Spur nicht. Höchstens {@link #MAX_PER_PLAYER} Punkte je Spieler
 * (24 h × 4 je Minute), ältere als {@link #KEEP_MS} fallen weg.
 *
 * Datei „spuren.txt“ im Zustandsordner, eine Zeile je Punkt „name;zeit;welt;x;y;z“, kaputte Zeilen werden übersprungen.
 * Keine IP, keine UUID – nur, was die Karte ohnehin zeigt.
 *
 * Threads: record() aus dem Takt, query() von HTTP-Threads; synchronized. Fehler: save() wirft IOException.
 */
final class Spuren {

    static final long KEEP_MS = 24L * 3600 * 1000;
    static final int MAX_PER_PLAYER = 24 * 60 * 4;
    static final int MIN_STEP = 2;
    private static final Pattern WORLD = Weltkarte.WORLD;

    record Punkt(long t, String welt, int x, int y, int z) {
    }

    private final Path file;
    private final Map<String, Deque<Punkt>> byName = new HashMap<>();

    Spuren(Path file) {
        this.file = file;
        load();
    }

    private void load() {
        if (file == null || !Files.exists(file)) {
            return;
        }
        int skipped = 0;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String[] p = line.split(";");
                if (p.length != 6 || !Dashboard.PLAYER.matcher(p[0]).matches() || !WORLD.matcher(p[2]).matches()) {
                    continue;
                }
                try {
                    add(p[0], new Punkt(Long.parseLong(p[1]), p[2], Integer.parseInt(p[3]), Integer.parseInt(p[4]),
                            Integer.parseInt(p[5])));
                } catch (NumberFormatException e) {
                    skipped++; // kaputte Zeile: überspringen, der Rest der Spur bleibt brauchbar
                }
            }
            if (skipped > 0) {
                java.util.logging.Logger.getLogger("dashboard").warning("dashboard | spuren_zeilen_übersprungen | anzahl="
                        + skipped);
            }
        } catch (IOException e) {
            // Ohne lesbare Datei beginnt die Spur leer – sie ist Komfort, kein Beleg.
            java.util.logging.Logger.getLogger("dashboard").warning("dashboard | spuren_lesen_fehler | grund="
                    + e.getMessage());
        }
    }

    private void add(String name, Punkt p) {
        Deque<Punkt> d = byName.computeIfAbsent(name, k -> new ArrayDeque<>());
        d.addLast(p);
        while (d.size() > MAX_PER_PLAYER) {
            d.removeFirst();
        }
    }

    /** Positionen wie aus Leitstand.positions (Maps mit name, welt, x, y, z). */
    synchronized void record(long now, List<Object> positions) {
        for (Object o : positions) {
            if (!(o instanceof Map<?, ?> m) || !(m.get("name") instanceof String name)
                    || !(m.get("welt") instanceof String welt) || !(m.get("x") instanceof Number x)
                    || !(m.get("y") instanceof Number y) || !(m.get("z") instanceof Number z)) {
                continue;
            }
            Deque<Punkt> d = byName.get(name);
            Punkt last = d == null ? null : d.peekLast();
            if (last != null && last.welt().equals(welt) && Math.abs(last.x() - x.intValue()) < MIN_STEP
                    && Math.abs(last.z() - z.intValue()) < MIN_STEP && Math.abs(last.y() - y.intValue()) < MIN_STEP) {
                continue;
            }
            add(name, new Punkt(now, welt, x.intValue(), y.intValue(), z.intValue()));
        }
        prune(now);
    }

    private void prune(long now) {
        byName.values().forEach(d -> {
            while (!d.isEmpty() && now - d.peekFirst().t() > KEEP_MS) {
                d.removeFirst();
            }
        });
        byName.values().removeIf(Deque::isEmpty);
    }

    /** Spur eines Spielers der letzten {@code ms} Millisekunden: Punkte als [zeit, welt, x, y, z], dazu die Strecke. */
    synchronized Map<String, Object> query(String name, long now, long ms) throws Dashboard.UserError {
        if (name == null || !Dashboard.PLAYER.matcher(name).matches()) {
            throw new Dashboard.UserError(400, "Ungültiger Spielername.");
        }
        List<Object> pts = new ArrayList<>();
        double strecke = 0;
        Punkt prev = null;
        for (Punkt p : byName.getOrDefault(name, new ArrayDeque<>())) {
            if (now - p.t() > ms) {
                continue;
            }
            pts.add(List.of(p.t(), p.welt(), p.x(), p.y(), p.z()));
            // Strecke nur innerhalb einer Welt: ein Portalwechsel ist kein Weg über die Karte.
            if (prev != null && prev.welt().equals(p.welt())) {
                strecke += Math.hypot(p.x() - prev.x(), p.z() - prev.z());
            }
            prev = p;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("punkte", pts);
        m.put("strecke_blöcke", Math.round(strecke));
        return m;
    }

    /**
     * Heatmap (2026-12-08): Wo halten sich Spieler auf? Punkte einer Welt der letzten {@code ms} Millisekunden, gezählt
     * je Feld von {@code cell} Blöcken. Ein Punkt entsteht nur bei Bewegung (MIN_STEP) – das Bild zeigt also, wo gelaufen,
     * gebaut und gekämpft wird, nicht, wo jemand AFK steht. Ergebnis [feld_x, feld_z, anzahl], höchstens 4000 Felder.
     */
    synchronized Map<String, Object> heat(String world, long now, long ms, int cell) {
        Map<Long, int[]> cells = new HashMap<>();
        int total = 0;
        for (Deque<Punkt> d : byName.values()) {
            for (Punkt p : d) {
                if (now - p.t() > ms || !p.welt().equals(world)) {
                    continue;
                }
                int cx = Math.floorDiv(p.x(), cell);
                int cz = Math.floorDiv(p.z(), cell);
                cells.computeIfAbsent(((long) cx << 32) ^ (cz & 0xffffffffL), k -> new int[] {cx, cz, 0})[2]++;
                total++;
            }
        }
        List<Object> out = new ArrayList<>();
        cells.values().stream().sorted((a, b) -> b[2] - a[2]).limit(4000)
                .forEach(c -> out.add(List.of(c[0], c[1], c[2])));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("feld", cell);
        m.put("felder", out);
        m.put("punkte", total);
        return m;
    }

    /** Wer hat seit {@code since} (ms) eine Spur hinterlassen? */
    synchronized List<String> namesSince(long since) {
        List<String> n = new ArrayList<>();
        byName.forEach((name, d) -> {
            if (!d.isEmpty() && d.peekLast().t() >= since) {
                n.add(name);
            }
        });
        n.sort(String.CASE_INSENSITIVE_ORDER);
        return n;
    }

    synchronized List<String> names() {
        List<String> n = new ArrayList<>(byName.keySet());
        n.sort(String.CASE_INSENSITIVE_ORDER);
        return n;
    }

    synchronized int size() {
        return byName.values().stream().mapToInt(Deque::size).sum();
    }

    synchronized void save() throws IOException {
        StringBuilder b = new StringBuilder();
        byName.forEach((name, d) -> d.forEach(p -> b.append(name).append(';').append(p.t()).append(';').append(p.welt())
                .append(';').append(p.x()).append(';').append(p.y()).append(';').append(p.z()).append('\n')));
        Path tmp = file.resolveSibling(file.getFileName() + ".neu");
        Files.writeString(tmp, b, StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
