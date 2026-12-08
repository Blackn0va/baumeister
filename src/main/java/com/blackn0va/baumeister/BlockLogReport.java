package com.blackn0va.baumeister;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;

/**
 * Grief-Wache (2026-12-09): wer in den letzten Stunden wie viel abgebaut, gesetzt und aus Kisten genommen hat, und wo –
 * aus der Datenbank von CoreProtect, nur lesend. /bm protokoll [stunden], Ergebnis im Chat und in
 * plugins/Baumeister/dashboard-protokoll.json für das Server-Dashboard (Seite „Schutz“, dort auch Rollback).
 *
 * Warum nicht /co lookup über RCON: CoreProtect sucht asynchron und schickt das Ergebnis an den Absender – bei RCON ist
 * der dann schon weg (gemessen 2026-12-09: nur „Lookup searching. Please wait...“, danach nichts, auch nicht im Log).
 * Seine API (performLookup) liefert alle Einzeleinträge als Liste – bei 1,05 Mio. Einträgen auf dev01 zu viel Speicher
 * für eine Zusammenfassung. Hier rechnet SQLite die Summen: 7 Tage über 1,05 Mio. Zeilen in 481 ms (gemessen an einer
 * Kopie auf dev01).
 *
 * Nur lesend (open_mode=1, SQLITE_OPEN_READONLY) und nur, wenn CoreProtect SQLite nutzt (use-mysql: false). Der Treiber
 * org.sqlite.JDBC kommt mit Paper/CraftBukkit (CoreProtect nutzt denselben). Ein Lauf zur Zeit.
 *
 * Gezählt wird nur, was nicht schon zurückgesetzt ist (rolled_back = 0): Nach einem Rollback aus dem Dashboard fällt der
 * Spieler so aus der Liste – das ist die sichtbare Bestätigung, denn auch /co rollback antwortet über RCON nur
 * asynchron.
 *
 * CoreProtect-Aktionen (co_block): 0 abgebaut, 1 gesetzt, 2 benutzt (Tür, Knopf …), 3 getötet; co_container: 0
 * genommen, 1 hineingelegt. Nutzer mit „#“ (#water, #fire …) sind keine Spieler und fehlen hier.
 *
 * Threads: SQL im Hintergrund (Bukkit async), Chat-Ausgabe zurück im Hauptthread. Fehler: Meldung an den Aufrufer und
 * in die Datei („fehler“), nie eine Ausnahme nach außen.
 */
final class BlockLogReport {

    static final String FILE = "dashboard-protokoll.json";
    static final int MAX_HOURS = 24 * 30;
    static final int PLACES_PER_PLAYER = 6;
    /** Orte zusammenfassen: Raster von 32 Blöcken (zwei Chunks). */
    static final int CELL_SHIFT = 5;
    private static final Logger LOG = Logger.getLogger("Baumeister");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final Plugin plugin;
    private final AtomicBoolean busy = new AtomicBoolean();

    BlockLogReport(Plugin plugin) {
        this.plugin = plugin;
    }

    /** Zeile aus co_block bzw. co_container, nach Spieler und Aktion gruppiert. */
    record Count(String player, String table, int action, long count, long lastSec) {
    }

    /** Ort: Spieler, Welt, Rasterzelle, Anzahl. */
    record Place(String player, String world, int cellX, int cellZ, long count) {
    }

    void command(CommandSender sender, String label, String[] args) {
        int hours = 24;
        if (args.length >= 2) {
            try {
                hours = Integer.parseInt(args[1]);
            } catch (NumberFormatException e) {
                Texts.info(sender, "/" + label + " protokoll [stunden 1–" + MAX_HOURS + "]");
                return;
            }
        }
        if (hours < 1 || hours > MAX_HOURS) {
            Texts.info(sender, "Stunden 1 bis " + MAX_HOURS + ".");
            return;
        }
        Path db = database();
        if (db == null) {
            Texts.info(sender, "CoreProtect mit SQLite nicht gefunden – keine Auswertung möglich.");
            return;
        }
        if (!busy.compareAndSet(false, true)) {
            Texts.info(sender, "Eine Auswertung läuft schon.");
            return;
        }
        int h = hours;
        Texts.info(sender, "Werte CoreProtect aus (letzte " + h + " h) …");
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            Map<String, Object> out;
            try {
                out = run(db, h, System.currentTimeMillis());
            } catch (SQLException | ReflectiveOperationException | RuntimeException e) {
                // Threadgrenze: Fehler gehen in Datei und Chat, nicht in den Scheduler.
                out = new LinkedHashMap<>();
                out.put("zeit_ms", System.currentTimeMillis());
                out.put("stunden", h);
                out.put("fehler", e.getClass().getSimpleName() + ": " + e.getMessage());
                LOG.warning("protokoll | fehler | grund=" + e);
            } finally {
                busy.set(false);
            }
            Map<String, Object> result = out;
            DashboardStatus.write(plugin.getDataFolder().toPath().resolve(FILE), GSON.toJson(result));
            Bukkit.getScheduler().runTask(plugin, () -> {
                for (String line : chatLines(result)) {
                    Texts.info(sender, line);
                }
            });
        });
    }

    /** CoreProtect-Datenbank, wenn CoreProtect geladen ist und SQLite nutzt; sonst null. */
    private Path database() {
        Plugin cp = Bukkit.getPluginManager().getPlugin("CoreProtect");
        if (cp == null || cp.getConfig().getBoolean("use-mysql", false)) {
            return null;
        }
        Path db = cp.getDataFolder().toPath().resolve("database.db");
        return Files.isRegularFile(db) ? db : null;
    }

    private static Map<String, Object> run(Path db, int hours, long nowMs) throws SQLException,
            ReflectiveOperationException {
        Class.forName("org.sqlite.JDBC");
        Properties p = new Properties();
        p.setProperty("open_mode", "1");   // SQLITE_OPEN_READONLY
        p.setProperty("busy_timeout", "5000");
        long since = nowMs / 1000 - hours * 3600L;
        long t0 = System.nanoTime();
        List<Count> counts = new ArrayList<>();
        List<Place> places = new ArrayList<>();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath(), p)) {
            for (String table : List.of("co_block", "co_container")) {
                String sum = table.equals("co_container") ? "SUM(b.amount)" : "COUNT(*)";
                try (PreparedStatement s = c.prepareStatement("SELECT u.user, b.action, " + sum + ", MAX(b.time) FROM "
                        + table + " b JOIN co_user u ON u.id = b.user WHERE b.time >= ? AND b.rolled_back = 0 AND "
                        + "u.user NOT LIKE '#%' GROUP BY b.user, b.action")) {
                    s.setLong(1, since);
                    try (ResultSet r = s.executeQuery()) {
                        while (r.next()) {
                            counts.add(new Count(r.getString(1), table, r.getInt(2), r.getLong(3), r.getLong(4)));
                        }
                    }
                }
            }
            try (PreparedStatement s = c.prepareStatement("SELECT u.user, w.world, b.x >> " + CELL_SHIFT + ", b.z >> "
                    + CELL_SHIFT + ", COUNT(*) FROM co_block b JOIN co_user u ON u.id = b.user JOIN co_world w ON "
                    + "w.id = b.wid WHERE b.time >= ? AND b.action IN (0, 1) AND b.rolled_back = 0 AND u.user NOT LIKE '#%' "
                    + "GROUP BY 1, 2, 3, 4 ORDER BY 5 DESC LIMIT 400")) {
                s.setLong(1, since);
                try (ResultSet r = s.executeQuery()) {
                    while (r.next()) {
                        places.add(new Place(r.getString(1), r.getString(2), r.getInt(3), r.getInt(4), r.getLong(5)));
                    }
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("zeit_ms", nowMs);
        out.put("stunden", hours);
        out.put("dauer_ms", Math.round((System.nanoTime() - t0) / 1e6));
        out.put("spieler", summarize(counts, places));
        return out;
    }

    /**
     * Je Spieler: abgebaut, gesetzt, benutzt, getötet, aus Kisten genommen/hineingelegt, zuletzt aktiv, die Orte mit den
     * meisten Änderungen (Mitte der 32er-Zelle). Sortiert nach Abbau + Bau, dann Name. Rein, testbar.
     */
    static List<Map<String, Object>> summarize(List<Count> counts, List<Place> places) {
        Map<String, Map<String, Object>> by = new LinkedHashMap<>();
        for (Count c : counts) {
            Map<String, Object> m = by.computeIfAbsent(c.player(), BlockLogReport::empty);
            String key = c.table().equals("co_container") ? (c.action() == 0 ? "genommen" : "hineingelegt")
                    : switch (c.action()) {
                        case 0 -> "abgebaut";
                        case 1 -> "gesetzt";
                        case 2 -> "benutzt";
                        case 3 -> "getötet";
                        default -> null;
                    };
            if (key != null) {
                m.put(key, (long) m.get(key) + c.count());
            }
            m.put("zuletzt_ms", Math.max((long) m.get("zuletzt_ms"), c.lastSec() * 1000));
        }
        for (Place p : places) {
            Map<String, Object> m = by.get(p.player());
            if (m == null) {
                continue;
            }
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> list = (List<Map<String, Object>>) m.get("orte");
            if (list.size() >= PLACES_PER_PLAYER) {
                continue;
            }
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("welt", p.world());
            o.put("x", (p.cellX() << CELL_SHIFT) + (1 << (CELL_SHIFT - 1)));
            o.put("z", (p.cellZ() << CELL_SHIFT) + (1 << (CELL_SHIFT - 1)));
            o.put("anzahl", p.count());
            list.add(o);
        }
        List<Map<String, Object>> out = new ArrayList<>(by.values());
        out.sort(Comparator.<Map<String, Object>>comparingLong(m -> -((long) m.get("abgebaut") + (long) m.get("gesetzt")))
                .thenComparing(m -> (String) m.get("name")));
        return out;
    }

    private static Map<String, Object> empty(String name) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        for (String k : List.of("abgebaut", "gesetzt", "benutzt", "getötet", "genommen", "hineingelegt")) {
            m.put(k, 0L);
        }
        m.put("zuletzt_ms", 0L);
        m.put("orte", new ArrayList<Map<String, Object>>());
        return m;
    }

    /** Kurzfassung für den Chat: die fünf aktivsten Spieler. Rein, testbar. */
    @SuppressWarnings("unchecked")
    static List<String> chatLines(Map<String, Object> result) {
        List<String> out = new ArrayList<>();
        if (result.get("fehler") != null) {
            out.add("Auswertung fehlgeschlagen: " + result.get("fehler"));
            return out;
        }
        List<Map<String, Object>> players = (List<Map<String, Object>>) result.get("spieler");
        out.add(String.format(Locale.GERMANY, "CoreProtect, letzte %s h: %d Spieler aktiv (%s ms).",
                result.get("stunden"), players.size(), result.get("dauer_ms")));
        for (Map<String, Object> m : players.subList(0, Math.min(5, players.size()))) {
            List<Map<String, Object>> places = (List<Map<String, Object>>) m.get("orte");
            String where = places.isEmpty() ? "" : String.format(Locale.GERMANY, " · meist bei %s %d / %d",
                    places.get(0).get("welt"), (int) places.get(0).get("x"), (int) places.get(0).get("z"));
            out.add(String.format(Locale.GERMANY, "%s: %,d abgebaut, %,d gesetzt, %,d aus Kisten%s", m.get("name"),
                    (long) m.get("abgebaut"), (long) m.get("gesetzt"), (long) m.get("genommen"), where));
        }
        return out;
    }
}
