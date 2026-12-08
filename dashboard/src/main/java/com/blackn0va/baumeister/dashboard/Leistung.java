package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Leistung aus Sicht des Plugins (2026-12-09): plugins/Baumeister/dashboard-leistung.json, die das Plugin alle 5 s
 * schreibt (DashboardPerformance) – Tickwerte der letzten Minute, Heap, je Welt Chunks/Objekte/Spieler, die Chunks
 * mit den meisten Objekten. Dazu ein Verlauf der letzten Stunde, den das Dashboard selbst mitschreibt (poll alle 5 s,
 * nur im Speicher: nach einem Neustart des Dashboards beginnt er leer – der Tagesverlauf steht in Metriken).
 *
 * Vorher kannte das Dashboard nur die TPS über RCON. Ob ein Lag von zu vielen Objekten an einer Stelle kommt (Farm,
 * liegengebliebene Gegenstände nach einem Bau) oder vom Weltbau, sah man nur im Spiel mit /bm leistung.
 *
 * Eingriff: Gegenstände (nur minecraft:item) in einem Hotspot-Chunk entfernen, über RCON mit festem Befehl. Welt und
 * Dimension kommen aus der Datei des Plugins und werden trotzdem geprüft, ebenso die Chunk-Zahlen – ein freier Text
 * käme nie in die Konsole (OWASP A03, wie BaumeisterLink).
 *
 * Threads: poll() im Takt des Dashboards, status()/clearItems() aus HTTP-Threads – alles über this synchronisiert.
 * Fehler: unlesbare Datei = „vorhanden: false“ mit Grund; Eingriffe werfen Dashboard.UserError.
 */
final class Leistung {

    static final String FILE = "plugins/Baumeister/dashboard-leistung.json";
    static final int MAX_FILE = 64 * 1024;
    /** 720 Proben à 5 s = 1 h. */
    static final int HISTORY = 720;
    /** Älter als das: Plugin schreibt nicht mehr (Server aus oder hängt). */
    static final long STALE_S = 20;
    static final Pattern WORLD = BaumeisterLink.WORLD;
    static final Pattern DIMENSION = Pattern.compile("[a-z0-9_.-]{1,64}:[a-z0-9_./-]{1,64}");
    static final int MAX_CHUNK = 1_875_000;
    private static final Logger LOG = Logger.getLogger("dashboard");

    private final Path file;
    private final Clock clock;
    private final BaumeisterLink.Console console;
    private final ArrayDeque<double[]> history = new ArrayDeque<>();
    private Map<String, Object> current;
    private String error = "";
    private long lastStamp = -1;

    Leistung(Path minecraftDir, Clock clock, BaumeisterLink.Console console) {
        this.file = minecraftDir.resolve(FILE);
        this.clock = clock;
        this.console = console;
    }

    /** Datei lesen; neue Probe in den Verlauf, wenn das Plugin seit dem letzten Mal geschrieben hat. */
    synchronized void poll() {
        Map<String, Object> m;
        try {
            m = read();
        } catch (IOException e) {
            error = e.getMessage();
            current = null;
            return;
        }
        error = "";
        current = m;
        if (m == null) {
            return;
        }
        long stamp = num(m.get("zeit_ms"), -1);
        if (stamp <= lastStamp) {
            return;
        }
        lastStamp = stamp;
        history.addLast(sample(m));
        while (history.size() > HISTORY) {
            history.removeFirst();
        }
    }

    /** Eine Verlaufsprobe: Zeit, TPS, MSPT, MSPT max, Heap MB, Objekte, Chunks, längster Abstand. Rein, testbar. */
    static double[] sample(Map<String, Object> m) {
        Map<?, ?> t = m.get("tick") instanceof Map<?, ?> x ? x : Map.of();
        Map<?, ?> h = m.get("heap") instanceof Map<?, ?> x ? x : Map.of();
        double objects = 0;
        double chunks = 0;
        if (m.get("welten") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> w) {
                    objects += num(w.get("objekte"), 0);
                    chunks += num(w.get("chunks"), 0);
                }
            }
        }
        return new double[] {num(m.get("zeit_ms"), 0), dbl(t.get("tps")), dbl(t.get("mspt")), dbl(t.get("mspt_max")),
                num(h.get("belegt_mb"), 0), objects, chunks, dbl(t.get("abstand_max"))};
    }

    synchronized Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("vorhanden", current != null);
        if (!error.isEmpty()) {
            out.put("fehler", error);
        }
        if (current != null) {
            long age = Math.max(0, (clock.millis() - num(current.get("zeit_ms"), 0)) / 1000);
            out.put("alter_s", age);
            out.put("veraltet", age > STALE_S);
            out.put("aktuell", current);
        }
        // Als Listen: Json.write kennt keine Arrays primitiver Typen (gemessen 2026-12-09: HTTP 500 „double[]“).
        List<List<Double>> v = new ArrayList<>(history.size());
        for (double[] d : history) {
            List<Double> row = new ArrayList<>(d.length);
            for (double x : d) {
                row.add(x);
            }
            v.add(row);
        }
        out.put("verlauf", v);
        out.put("verlauf_felder", List.of("zeit_ms", "tps", "mspt", "mspt_max", "heap_mb", "objekte", "chunks",
                "abstand_max"));
        return out;
    }

    /**
     * Welt vorab erzeugen (Plugin: WorldPregen, /bm vorgenerieren). aktion: start, stopp, weiter. Bei start Welt und
     * Radius (Blöcke, 16–10 000), Mitte optional (sonst Weltspawn), mitSpielern = auch laufen, wenn jemand online ist.
     */
    String pregen(String action, String world, String radius, String x, String z, boolean withPlayers, String by)
            throws Dashboard.UserError {
        String a = action == null ? "" : action.strip();
        String command = switch (a) {
            case "stopp" -> "bm vorgenerieren stopp";
            case "weiter" -> "bm vorgenerieren weiter";
            case "start" -> {
                String w = world == null ? "" : world.strip();
                if (!WORLD.matcher(w).matches()) {
                    throw new Dashboard.UserError(400, "Ungültiger Weltname.");
                }
                long r = number(radius, 16, 10_000, "Radius 16 bis 10 000 Blöcke.");
                String at = "";
                boolean hasX = x != null && !x.isBlank();
                boolean hasZ = z != null && !z.isBlank();
                if (hasX != hasZ) {
                    throw new Dashboard.UserError(400, "Mitte mit x und z angeben – oder beide leer (Weltspawn).");
                }
                if (hasX) {
                    at = " " + number(x, -29_000_000, 29_000_000, "Ungültige Mitte.") + " "
                            + number(z, -29_000_000, 29_000_000, "Ungültige Mitte.");
                }
                yield "bm vorgenerieren " + w + " " + r + at + (withPlayers ? " mitspielern" : "");
            }
            default -> throw new Dashboard.UserError(400, "Unbekannte Aktion.");
        };
        LOG.info("dashboard | vorgenerierung | von=" + by + " befehl=" + command);
        return console.run(command);
    }

    private static long number(String v, long min, long max, String message) throws Dashboard.UserError {
        try {
            long n = Long.parseLong(v == null ? "" : v.strip());
            if (n >= min && n <= max) {
                return n;
            }
        } catch (NumberFormatException e) {
            // fällt unten in die Meldung
        }
        throw new Dashboard.UserError(400, message);
    }

    /** Gegenstände in einem Chunk entfernen (nur minecraft:item). */
    String clearItems(String world, String cx, String cz, String by) throws Dashboard.UserError {
        String w = world == null ? "" : world.strip();
        if (!WORLD.matcher(w).matches()) {
            throw new Dashboard.UserError(400, "Ungültiger Weltname.");
        }
        long x = chunk(cx);
        long z = chunk(cz);
        String dim = dimension(w);
        String command = command(dim, x, z);
        LOG.info("dashboard | gegenstände_entfernen | von=" + by + " welt=" + w + " chunk=" + x + "," + z);
        String answer = console.run(command);
        return answer == null || answer.isBlank() ? "Keine Gegenstände in Chunk " + x + " / " + z + "." : answer;
    }

    /**
     * Der feste Befehl; ganzer Chunk, ganze Höhe. Rein, testbar. „minecraft:kill“ mit Namensraum: EssentialsX
     * überschreibt „kill“ (gemessen 2026-12-09 auf dev01: „Fehler: Spieler nicht gefunden.“ statt „No entity was
     * found“). Wer den Namensraum streicht, löscht nie etwas.
     */
    static String command(String dimension, long cx, long cz) throws Dashboard.UserError {
        if (!DIMENSION.matcher(dimension).matches()) {
            throw new Dashboard.UserError(400, "Ungültige Dimension.");
        }
        return "execute in " + dimension + " run minecraft:kill @e[type=minecraft:item,x=" + cx * 16 + ",y=-64,z=" + cz * 16
                + ",dx=15,dy=383,dz=15]";
    }

    private synchronized String dimension(String world) throws Dashboard.UserError {
        if (current != null && current.get("welten") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m && world.equals(m.get("name")) && m.get("schlüssel") instanceof String s) {
                    return s;
                }
            }
        }
        throw new Dashboard.UserError(404, "Welt „" + world + "“ ist gerade nicht geladen.");
    }

    static long chunk(String v) throws Dashboard.UserError {
        try {
            long n = Long.parseLong(v == null ? "" : v.strip());
            if (Math.abs(n) <= MAX_CHUNK) {
                return n;
            }
        } catch (NumberFormatException e) {
            // fällt unten in die Meldung
        }
        throw new Dashboard.UserError(400, "Ungültige Chunk-Koordinate.");
    }

    private Map<String, Object> read() throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        byte[] raw;
        try (InputStream in = Files.newInputStream(file)) {
            raw = in.readNBytes(MAX_FILE + 1);
        }
        if (raw.length > MAX_FILE) {
            throw new IOException("Leistungsdatei des Plugins zu groß");
        }
        Json.Value v;
        try {
            v = Json.parse(new String(raw, StandardCharsets.UTF_8), 8);
        } catch (Json.JsonException e) {
            throw new IOException("Leistungsdatei des Plugins unlesbar");
        }
        if (!(v instanceof Json.Obj o)) {
            throw new IOException("Leistungsdatei des Plugins unlesbar");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        o.fields().forEach((k, x) -> out.put(k, KiLink.plain(x)));
        return out;
    }

    private static long num(Object o, long fallback) {
        return o instanceof Number n ? n.longValue() : fallback;
    }

    private static double dbl(Object o) {
        return o instanceof Number n ? n.doubleValue() : -1;
    }
}
