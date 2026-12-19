package com.blackn0va.baumeister;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.scheduler.BukkitTask;

/**
 * Die Stadtwelt wächst von selbst (2026-12-19, Nutzer: „nur der Stadtbau soll autonom stattfinden, bis die ganze Welt
 * gebaut ist, wenn der Server keine Last hat“).
 *
 * Ist der Server leer und ruhig, baut der Baumeister die nächste freie Kachel am Rand der gebauten Städte als echten
 * Anschluss (CityNeighbour, CityStages.Extension): dieselbe Karte, maßstabgetreu, nahtlos – Ring für Ring, bis zum
 * Weltrand. Kommt jemand online, pausiert der selbst gestartete Bau und läuft weiter, sobald der Server wieder leer ist.
 *
 * Kachelraster: Quadrate mit {@link #side} Seite, Mitten auf Vielfachen der Seite (vom Weltursprung aus). Eine Kachel
 * gilt als gebaut, wenn alle vier Ecken in einer gebauten Fläche liegen (Ort = Kreis um die Basis, Anschluss = Quadrat
 * um seine Mitte). Nur die Mitte zu prüfen ließe an runden Städten Ecken für immer leer. Gewählt wird die freie Kachel
 * mit der kleinsten Lücke zur nächsten Stadt, bei Gleichstand die näher an der Ursprungsstadt – so wächst es in Ringen.
 *
 * Fehlschläge (Kartendienst weg, Bau gestoppt) zählen je Kachel; nach {@link #MAX_TRIES} wird sie übersprungen, damit
 * eine Kachel im Meer ohne Daten das Wachsen nicht für immer anhält. Zustand in stadt/wachstum.json.
 *
 * Threads: tick und Befehle auf dem Hauptthread; next ist rein. Fehler: Zustandsdatei unlesbar → leer beginnen und
 * loggen; ein Fehlschlag beim Start zählt als Versuch der Kachel.
 */
final class CityGrowth {

    private static final Logger LOG = Logger.getLogger("Baumeister");
    /** Nach so vielen gescheiterten Versuchen bleibt eine Kachel liegen. */
    static final int MAX_TRIES = 2;
    /** Mindestabstand zwischen zwei selbst gestarteten Bauten – Luft für Speichern und Minikarte. */
    private static final long COOLDOWN_MS = 60_000;

    record Tile(int x, int z) {
        String key() {
            return x + "," + z;
        }
    }

    private final BaumeisterPlugin plugin;
    private final CityService city;
    private final Path file;
    private final Map<String, Integer> tries = new HashMap<>();
    private BukkitTask task;
    /** Name des selbst gestarteten Baus („Hepberg Anschluss Ost“); leer = keiner. Übersteht Neustarts. */
    private String ownPlace = "";
    private Tile ownTile;
    private boolean pausedByUs;
    private boolean waitingForStart;
    private long lastStartMs;
    private String status = "noch nicht geprüft";

    CityGrowth(BaumeisterPlugin plugin, CityService city, Path file) {
        this.plugin = plugin;
        this.city = city;
        this.file = file;
        load();
    }

    void start() {
        stop();
        // Alle 30 s: schnell genug, dass ein Spieler beim Betreten nicht lange neben einem laufenden Bau steht.
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 600L, 600L);
    }

    void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    boolean enabled() {
        return plugin.getConfig().getBoolean("stadt.wachsen.an", true);
    }

    int side() {
        return Math.max(512, Math.min(8192, plugin.getConfig().getInt("stadt.wachsen.kachel", 2048)));
    }

    double minTps() {
        return Math.max(10.0, Math.min(20.0, plugin.getConfig().getDouble("stadt.wachsen.mindest-tps", 19.0)));
    }

    String status() {
        return status;
    }

    boolean own(String place) {
        return !ownPlace.isEmpty() && ownPlace.equals(place);
    }

    // ------------------------------------------------------------------ Takt

    private void tick() {
        try {
            step();
        } catch (RuntimeException e) {
            // Grenze des Takts: Ein Fehler hier darf den Server-Thread nicht stören – loggen, beim nächsten Takt neu.
            LOG.log(Level.WARNING, "stadt | wachsen_fehler", e);
        }
    }

    private void step() {
        boolean empty = Bukkit.getOnlinePlayers().isEmpty();
        double tps = tps();
        String running = city.runningPlace();
        if (running != null) {
            waitingForStart = false;
            if (!own(running)) {
                status = "wartet – ein anderer Stadtbau läuft (" + running + ")";
                return;
            }
            if (!empty && !city.paused()) {
                city.control(Bukkit.getConsoleSender(), "pause", null);
                pausedByUs = true;
                LOG.info(() -> "stadt | wachsen_pause | ort=" + running + " grund=spieler_online");
            } else if (empty && pausedByUs && city.paused() && tps >= minTps()) {
                city.control(Bukkit.getConsoleSender(), "weiter", null);
                pausedByUs = false;
                LOG.info(() -> "stadt | wachsen_weiter | ort=" + running);
            }
            status = city.paused() ? "pausiert – " + running + (empty ? "" : " (Spieler online)")
                    : "baut " + running;
            return;
        }
        if (!ownPlace.isEmpty() || waitingForStart) {
            if (city.loading() || city.planned()) {
                status = "lädt die Karte für die nächste Kachel …";
                return;
            }
            finishOwn();
        }
        if (!enabled()) {
            status = "aus (/bm stadt wachsen an)";
            return;
        }
        String why = !empty ? "Spieler online"
                : tps < minTps() ? String.format(java.util.Locale.GERMAN, "TPS %.1f unter %.1f", tps, minTps())
                : busyReason();
        if (why != null) {
            status = "wartet – " + why;
            return;
        }
        if (System.currentTimeMillis() - lastStartMs < COOLDOWN_MS) {
            status = "kurze Pause zwischen zwei Kacheln";
            return;
        }
        World w = BaumeisterPlugin.loadCityWorld(false);
        int border = w == null ? 29_000_000 : (int) Math.min(29_000_000, w.getWorldBorder().getSize() / 2);
        List<CityResume.State> all = city.cities().all();
        Optional<Tile> t = next(all, BaumeisterPlugin.CITY_WORLD, side(), tries, border);
        if (t.isEmpty()) {
            status = all.stream().anyMatch(c -> c.world().equals(BaumeisterPlugin.CITY_WORLD))
                    ? "fertig – keine freie Kachel mehr bis zum Weltrand" : "wartet auf eine erste Stadt (/bm stadt <Ort>)";
            return;
        }
        Tile tile = t.get();
        lastStartMs = System.currentTimeMillis();
        ownTile = tile;
        waitingForStart = true;
        LOG.info(() -> "stadt | wachsen_start | x=" + tile.x() + " z=" + tile.z() + " seite=" + side());
        String place = city.prepareGrowth(Bukkit.getConsoleSender(), tile.x(), tile.z(), side() / 2);
        if (place == null) {
            waitingForStart = false;
            fail(tile, "nicht_gestartet");
            return;
        }
        ownPlace = place;
        status = "lädt die Karte für " + place + " …";
        save();
    }

    /** Selbst gestarteter Bau ist vorbei: gebaut oder gescheitert (Kachel dann nicht gedeckt). */
    private void finishOwn() {
        Tile t = ownTile;
        String place = ownPlace;
        ownPlace = "";
        ownTile = null;
        pausedByUs = false;
        waitingForStart = false;
        if (city.endedIncomplete(place)) {
            // Gestoppt oder gescheitert: Der Eintrag im Städteverzeichnis kam schon beim Start (CityService.launch) –
            // bliebe er, gälte die Kachel als gebaut und würde nie fertig. Neu bauen setzt dieselben Blöcke.
            city.forgetCity(place);
            if (t != null) {
                fail(t, "nicht_fertig");
            }
        } else if (t != null && !covered(index(city.cities().all(), BaumeisterPlugin.CITY_WORLD, side()), t, side())) {
            fail(t, "nicht_gedeckt");
        } else {
            LOG.info(() -> "stadt | wachsen_fertig | ort=" + place);
            save();
        }
    }

    private void fail(Tile t, String why) {
        int n = tries.merge(t.key(), 1, Integer::sum);
        LOG.info(() -> "stadt | wachsen_fehlschlag | x=" + t.x() + " z=" + t.z() + " versuch=" + n + " grund=" + why
                + (n >= MAX_TRIES ? " – Kachel wird übersprungen" : ""));
        save();
    }

    private String busyReason() {
        if (city.loading() || city.planned()) {
            return "ein Stadtbau wird gerade geplant";
        }
        WorldPregen p = plugin.pregen();
        if (p != null && p.running()) {
            return "Vorab-Erzeugung läuft";
        }
        WorldBuildService wb = plugin.weltbau();
        if (wb != null && (wb.running() || wb.fetching())) {
            return "Weltbau läuft";
        }
        if (plugin.service() != null && (plugin.service().buildingInWorld() || plugin.service().restoring())) {
            return "ein anderer Bau läuft";
        }
        return null;
    }

    private double tps() {
        TickMonitor m = plugin.ticks();
        return m == null ? 20.0 : m.stats(System.nanoTime()).tps();
    }

    // ------------------------------------------------------------------ Befehl /bm stadt wachsen

    void command(CommandSender sender, String arg) {
        if (arg != null && (arg.equalsIgnoreCase("an") || arg.equalsIgnoreCase("aus"))) {
            boolean on = arg.equalsIgnoreCase("an");
            plugin.getConfig().set("stadt.wachsen.an", on);
            plugin.saveConfig();
            LOG.info(() -> "stadt | wachsen_schalter | an=" + on + " von=" + sender.getName());
            Texts.info(sender, on ? "Die Stadtwelt wächst jetzt von selbst, sobald der Server leer und ruhig ist."
                    : "Automatisches Wachsen aus. Ein laufender Bau läuft zu Ende (/bm stop hält ihn an).");
            return;
        }
        if (arg != null && arg.equalsIgnoreCase("zurücksetzen")) {
            tries.clear();
            save();
            Texts.info(sender, "Übersprungene Kacheln vergessen – sie werden wieder versucht.");
            return;
        }
        Texts.info(sender, "Stadt wächst: " + (enabled() ? "an" : "aus") + " · " + status + " · Kachel " + side()
                + " m · übersprungen " + tries.values().stream().filter(n -> n >= MAX_TRIES).count()
                + ". Schalten: /bm stadt wachsen an|aus|zurücksetzen");
    }

    // ------------------------------------------------------------------ Planung (rein)

    /**
     * Nächste freie Kachel: Mitte auf Vielfachen von side, nicht gedeckt, nicht übersprungen, ganz innerhalb von border,
     * mit einer anschließenden Stadt (CityNeighbour). Kleinste Lücke zuerst, dann die nähere Stadtmitte.
     */
    static Optional<Tile> next(List<CityResume.State> cities, String world, int side, Map<String, Integer> tries,
            int border) {
        int half = side / 2;
        Map<Long, List<CityResume.State>> idx = index(cities, world, side);
        Tile best = null;
        long bestGap = Long.MAX_VALUE;
        double bestDist = Double.MAX_VALUE;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (CityResume.State c : cities) {
            if (!c.world().equals(world)) {
                continue;
            }
            double[] b = bounds(c);
            int i0 = (int) Math.floor((b[0] - side) / side);
            int i1 = (int) Math.ceil((b[2] + side) / side);
            int j0 = (int) Math.floor((b[1] - side) / side);
            int j1 = (int) Math.ceil((b[3] + side) / side);
            for (int i = i0; i <= i1; i++) {
                for (int j = j0; j <= j1; j++) {
                    Tile t = new Tile(i * side, j * side);
                    if (!seen.add(t.key()) || tries.getOrDefault(t.key(), 0) >= MAX_TRIES
                            || Math.abs((long) t.x()) + half > border || Math.abs((long) t.z()) + half > border
                            || covered(idx, t, side)) {
                        continue;
                    }
                    Optional<CityNeighbour.Match> m = CityNeighbour.find(cities, world, t.x(), t.z(), half);
                    if (m.isEmpty()) {
                        continue;
                    }
                    // Abstand zur Basis der Bezugsstadt – bei einem Anschluss ist das die Mitte der Ursprungsstadt.
                    // Vorher die Mitte des Anschlusses selbst: Die Stadt wuchs dann in Strängen nach außen, bevor der
                    // innere Ring voll war (CityGrowthTest, Gegenprobe).
                    CityResume.State ref = m.get().city();
                    double dist = Math.hypot((double) t.x() - ref.x(), (double) t.z() - ref.z());
                    if (m.get().gap() < bestGap || m.get().gap() == bestGap && dist < bestDist) {
                        best = t;
                        bestGap = m.get().gap();
                        bestDist = dist;
                    }
                }
            }
        }
        return Optional.ofNullable(best);
    }

    /** Alle vier Ecken (1 Block nach innen) liegen in einer gebauten Fläche. */
    static boolean covered(Map<Long, List<CityResume.State>> idx, Tile t, int side) {
        int h = side / 2 - 1;
        int[][] corners = {{t.x() - h, t.z() - h}, {t.x() + h, t.z() - h}, {t.x() - h, t.z() + h},
            {t.x() + h, t.z() + h}};
        for (int[] p : corners) {
            boolean in = false;
            for (CityResume.State c : idx.getOrDefault(cell(p[0], p[1], side), List.of())) {
                if (inside(c, p[0], p[1])) {
                    in = true;
                    break;
                }
            }
            if (!in) {
                return false;
            }
        }
        return true;
    }

    /** Städte nach Rasterzellen, die ihre Fläche berührt – damit covered nicht jede Stadt prüft. */
    static Map<Long, List<CityResume.State>> index(List<CityResume.State> cities, String world, int side) {
        Map<Long, List<CityResume.State>> idx = new HashMap<>();
        for (CityResume.State c : cities) {
            if (!c.world().equals(world)) {
                continue;
            }
            double[] b = bounds(c);
            for (long i = Math.floorDiv((long) Math.floor(b[0]), side); i <= Math.floorDiv((long) Math.ceil(b[2]), side);
                    i++) {
                for (long j = Math.floorDiv((long) Math.floor(b[1]), side);
                        j <= Math.floorDiv((long) Math.ceil(b[3]), side); j++) {
                    idx.computeIfAbsent(i * 4_000_000_000L + j, k -> new ArrayList<>()).add(c);
                }
            }
        }
        return idx;
    }

    private static long cell(int x, int z, int side) {
        return Math.floorDiv(x, side) * 4_000_000_000L + Math.floorDiv(z, side);
    }

    /** {minX, minZ, maxX, maxZ} der Fläche. */
    private static double[] bounds(CityResume.State c) {
        CityStages.Extension e = c.extension();
        double r = e == null ? c.radius() : e.half();
        return new double[] {centreX(c) - r, centreZ(c) - r, centreX(c) + r, centreZ(c) + r};
    }

    private static boolean inside(CityResume.State c, int x, int z) {
        CityStages.Extension e = c.extension();
        double dx = x - centreX(c);
        double dz = z - centreZ(c);
        if (e == null) {
            return dx * dx + dz * dz <= (double) c.radius() * c.radius();
        }
        return Math.abs(dx) <= e.half() && Math.abs(dz) <= e.half();
    }

    private static double centreX(CityResume.State c) {
        return (double) c.x() + (c.extension() == null ? 0 : c.extension().x());
    }

    private static double centreZ(CityResume.State c) {
        return (double) c.z() + (c.extension() == null ? 0 : c.extension().z());
    }

    // ------------------------------------------------------------------ Zustand

    private void load() {
        if (!Files.exists(file)) {
            return;
        }
        try {
            JsonObject o = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            ownPlace = o.has("eigener_bau") ? o.get("eigener_bau").getAsString() : "";
            if (o.has("versuche")) {
                o.getAsJsonObject("versuche").entrySet().forEach(e -> tries.put(e.getKey(), e.getValue().getAsInt()));
            }
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "stadt | wachstum_unlesbar | datei=" + file + " – beginne leer", e);
        }
    }

    private void save() {
        JsonObject o = new JsonObject();
        o.addProperty("eigener_bau", ownPlace);
        JsonObject t = new JsonObject();
        tries.forEach(t::addProperty);
        o.add("versuche", t);
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, o.toString(), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOG.log(Level.WARNING, "stadt | wachstum_nicht_gespeichert | datei=" + file, e);
        }
    }
}
