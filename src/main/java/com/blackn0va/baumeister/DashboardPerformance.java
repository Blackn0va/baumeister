package com.blackn0va.baumeister;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

/**
 * Leistungsdatei für das Server-Dashboard (2026-12-09, Wunsch: „mega server … geiles dashboard“):
 * plugins/Baumeister/dashboard-leistung.json, alle 5 s.
 *
 * Warum eine eigene Datei neben dashboard-status.json: Die Statusdatei wird nur bei Änderung geschrieben (DashboardStatus),
 * Tickwerte ändern sich aber jedes Mal – sie dort hineinzumischen hieße, die Statusdatei alle 5 s neu zu schreiben und
 * im Dashboard jedes Mal Vera und Chronik neu zu lesen. Vorher sah das Dashboard nur, was RCON („tps“) und /proc
 * hergeben: keine Tickdauer, keine Chunks je Welt und nicht, WO sich Objekte stauen (der übliche Grund für Lag).
 *
 * Inhalt: Tickwerte der letzten Minute aus dem TickMonitor (TPS, Rechenzeit des Hauptthreads je Tick = MSPT, Lücken),
 * Heap und GC, je Welt Chunks/Objekte/Spieler samt Dimensionsschlüssel (für „execute in“ im Dashboard) und – alle 30 s –
 * die Chunks mit den meisten Objekten („Hotspots“) und die häufigsten Objektarten. Keine Namen, keine Chatinhalte.
 *
 * Kosten: Der Hotspot-Lauf geht einmal über alle Objekte (gemessen wird die Dauer und steht als scan_ms in der Datei).
 * Er läuft nur jedes 6. Mal, damit ein Server mit vielen Objekten nicht alle 5 s einen langen Tick bekommt.
 *
 * Threads: snapshot() im Hauptthread (liest Welten und Objekte), Schreiben asynchron. Fehler: nur ins Log.
 */
final class DashboardPerformance {

    static final String FILE = "dashboard-leistung.json";
    static final int HOTSPOTS = 12;
    static final int TYPES = 10;
    /** Hotspots nur jedes 6. Mal (alle 30 s). */
    static final int SCAN_EVERY = 6;
    private static final long MB = 1024L * 1024;
    private static final Logger LOG = Logger.getLogger("Baumeister");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final BaumeisterPlugin plugin;
    private final java.nio.file.Path file;
    private int round;
    private Map<String, Object> scan = Map.of("hotspots", List.of(), "typen", List.of(), "scan_ms", -1.0);

    DashboardPerformance(BaumeisterPlugin plugin) {
        this.plugin = plugin;
        this.file = plugin.getDataFolder().toPath().resolve(FILE);
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 120L, 100L);
    }

    private void tick() {
        String text;
        try {
            text = GSON.toJson(snapshot());
        } catch (RuntimeException e) {
            // Taktgrenze: Eine entladene Welt mitten im Lesen soll den Takt nicht beenden.
            LOG.log(Level.FINE, "dashboard_leistung | lesefehler", e);
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> DashboardStatus.write(file, text));
    }

    /** Hauptthread. */
    Map<String, Object> snapshot() {
        long now = System.nanoTime();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("zeit_ms", System.currentTimeMillis());
        TickMonitor monitor = plugin.ticks();
        m.put("tick", monitor == null ? null : tick(monitor.stats(now), monitor.gcDelta()));
        Runtime rt = Runtime.getRuntime();
        Map<String, Object> heap = new LinkedHashMap<>();
        heap.put("belegt_mb", (rt.totalMemory() - rt.freeMemory()) / MB);
        heap.put("reserviert_mb", rt.totalMemory() / MB);
        heap.put("max_mb", rt.maxMemory() / MB);
        m.put("heap", heap);
        m.put("threads", ManagementFactory.getThreadMXBean().getThreadCount());
        m.put("laufzeit_s", ManagementFactory.getRuntimeMXBean().getUptime() / 1000);
        boolean full = round++ % SCAN_EVERY == 0;
        List<Map<String, Object>> worlds = new ArrayList<>();
        List<Hit> hits = full ? new ArrayList<>() : null;
        long t0 = System.nanoTime();
        for (World w : Bukkit.getWorlds()) {
            List<Entity> entities = w.getEntities();
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("name", w.getName());
            o.put("schlüssel", w.getKey().toString());
            o.put("chunks", w.getLoadedChunks().length);
            o.put("objekte", entities.size());
            o.put("spieler", w.getPlayers().size());
            worlds.add(o);
            if (hits != null) {
                for (Entity e : entities) {
                    if (e instanceof Player) {
                        continue; // Spieler sind keine Lagquelle, und ihre Position gehört nicht in eine Rangliste
                    }
                    org.bukkit.Location l = e.getLocation();
                    hits.add(new Hit(w.getName(), l.getBlockX() >> 4, l.getBlockZ() >> 4,
                            e.getType().name().toLowerCase(Locale.ROOT)));
                }
            }
        }
        m.put("welten", worlds);
        WorldPregen pregen = plugin.pregen();
        m.put("vorgenerierung", pregen == null ? null : pregen.status());
        // Ping je Spieler (2026-12-09): Bei Spielern aus dem Internet ist die Leitung oft der Grund für „es ruckelt“ –
        // nicht der Server. Nur Name, Welt und Ping (Player#getPing, gleitender Mittelwert des Servers); keine Adresse.
        List<Map<String, Object>> pings = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            pings.add(ping(p.getName(), p.getWorld().getName(), p.getPing()));
        }
        pings.sort(java.util.Comparator.comparingInt((Map<String, Object> x) -> -(int) x.get("ping_ms")));
        m.put("verbindungen", pings);
        if (hits != null) {
            Map<String, Object> s = new LinkedHashMap<>(rank(hits, HOTSPOTS, TYPES));
            s.put("scan_ms", Math.round((System.nanoTime() - t0) / 1e4) / 100.0);
            s.put("scan_zeit_ms", System.currentTimeMillis());
            scan = s;
        }
        m.putAll(scan);
        return m;
    }

    /** Eine Verbindung: Ping unter 0 (noch keine Messung) zählt als -1. Rein, testbar. */
    static Map<String, Object> ping(String name, String world, int pingMs) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("name", name);
        o.put("welt", world);
        o.put("ping_ms", Math.max(-1, pingMs));
        o.put("stufe", pingMs < 0 ? "unbekannt" : pingMs <= 80 ? "gut" : pingMs <= 200 ? "mittel" : "schlecht");
        return o;
    }

    /** Tickteil, rein und testbar. -1 = nicht messbar. */
    static Map<String, Object> tick(TickMonitor.Stats s, long[] gc) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("ticks", s.ticks());
        t.put("tps", round(s.tps()));
        t.put("mspt", round(s.cpuMeanMs()));
        t.put("mspt_p95", round(s.cpuP95Ms()));
        t.put("mspt_max", round(s.cpuMaxMs()));
        t.put("abstand_p95", round(s.gapP95Ms()));
        t.put("abstand_max", round(s.gapMaxMs()));
        t.put("lücken_100", s.over100());
        t.put("lücken_1000", s.over1000());
        t.put("pausen", s.pauses());
        t.put("gc_anzahl", gc[0]);
        t.put("gc_ms", gc[1]);
        return t;
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }

    /** Ein Objekt: Welt, Chunk, Art. */
    record Hit(String world, int cx, int cz, String type) {
    }

    /**
     * Rangliste: die Chunks mit den meisten Objekten (je mit der häufigsten Art darin) und die häufigsten Arten
     * insgesamt. Rein und testbar; bei Gleichstand entscheidet Welt, dann x, dann z (stabile Anzeige).
     */
    static Map<String, Object> rank(List<Hit> hits, int topChunks, int topTypes) {
        record Key(String world, int cx, int cz) {
        }
        Map<Key, Map<String, Integer>> perChunk = new HashMap<>();
        Map<String, Integer> perType = new HashMap<>();
        for (Hit h : hits) {
            perChunk.computeIfAbsent(new Key(h.world(), h.cx(), h.cz()), k -> new HashMap<>()).merge(h.type(), 1,
                    Integer::sum);
            perType.merge(h.type(), 1, Integer::sum);
        }
        List<Map<String, Object>> spots = new ArrayList<>();
        perChunk.entrySet().stream()
                .map(e -> Map.entry(e.getKey(), e.getValue().values().stream().mapToInt(Integer::intValue).sum()))
                .sorted(Comparator.<Map.Entry<Key, Integer>>comparingInt(Map.Entry::getValue).reversed()
                        .thenComparing(e -> e.getKey().world()).thenComparingInt(e -> e.getKey().cx())
                        .thenComparingInt(e -> e.getKey().cz()))
                .limit(topChunks)
                .forEach(e -> {
                    Map.Entry<String, Integer> top = perChunk.get(e.getKey()).entrySet().stream()
                            .max(Map.Entry.<String, Integer>comparingByValue()
                                    .thenComparing(Map.Entry.comparingByKey(Comparator.reverseOrder())))
                            .orElseThrow();
                    Map<String, Object> o = new LinkedHashMap<>();
                    o.put("welt", e.getKey().world());
                    o.put("cx", e.getKey().cx());
                    o.put("cz", e.getKey().cz());
                    o.put("anzahl", e.getValue());
                    o.put("art", top.getKey());
                    o.put("art_anzahl", top.getValue());
                    spots.add(o);
                });
        List<List<Object>> types = new ArrayList<>();
        perType.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(topTypes)
                .forEach(e -> types.add(List.of(e.getKey(), e.getValue())));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hotspots", spots);
        out.put("typen", types);
        out.put("objekte_gesamt", hits.size());
        return out;
    }
}
