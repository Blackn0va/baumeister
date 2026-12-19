package com.blackn0va.baumeister;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;

/**
 * Welt vorab erzeugen (2026-12-09, Nachtschicht „mega server“): /bm vorgenerieren &lt;welt&gt; &lt;radius&gt; [x z].
 *
 * Warum: Auf dev01 (Celeron J4125) kostet ein neu erzeugter Chunk ein Vielfaches eines geladenen – wer als Spieler
 * aus dem Internet in unerkundetes Gebiet läuft, sieht Nachlader und bringt den Takt aller anderen ins Stocken. Was
 * schon erzeugt ist, lädt nur noch von der Platte. Seit dem 2026-12-08 ist der Server von außen erreichbar.
 *
 * Wie: Chunks in einer Spirale um die Mitte (erst das Nahe, dann außen – bricht man ab, ist das Wichtigste fertig),
 * je Chunk World.getChunkAtAsync (Paper, über Reflexion wie ChunkHolder; erzeugt abseits des Hauptthreads), höchstens
 * MAX_IN_FLIGHT gleichzeitig, kein Ticket – Paper entlädt die Chunks danach von selbst. Schon erzeugte überspringt
 * isChunkGenerated. Unter Spigot (keine asynchrone Methode) startet es gar nicht: synchrones Erzeugen hielte den
 * Hauptthread je Chunk an (gemessen in ChunkHolder: bis 3,6 s) – das wäre schlimmer als das Problem.
 *
 * Rücksicht: Standard nur, solange niemand online ist. Pause auch, wenn der letzte Tick länger als LAG_MS dauerte oder
 * der Heap über HEAP_SHARE belegt ist. Der Fortschritt steht in plugins/Baumeister/vorgenerierung.json und läuft nach
 * einem Neustart weiter.
 *
 * Threads: alles im Hauptthread; Paper erfüllt die Futures von getChunkAtAsync im Hauptthread. Fehler: ein Chunk, der
 * nicht erzeugt werden kann, zählt als Fehler und wird übersprungen; Dateifehler nur ins Log.
 */
final class WorldPregen {

    static final String FILE = "vorgenerierung.json";
    static final int MAX_IN_FLIGHT = 8;
    /** Höchstens so viele isChunkGenerated-Abfragen je Tick (jede kann den Regionskopf lesen). */
    static final int CHECKS_PER_TICK = 64;
    static final int MIN_RADIUS = 16;
    static final int MAX_RADIUS = 10_000;
    static final double LAG_MS = 60;
    static final double HEAP_SHARE = 0.85;
    private static final Logger LOG = Logger.getLogger("Baumeister");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    /** Was der Lauf von der Welt braucht – im Test ein Fake. */
    interface Chunks {
        boolean isGenerated(int cx, int cz);

        /** Erzeugt bzw. lädt abseits des Hauptthreads; null = geht nicht (Spigot). */
        CompletableFuture<?> loadAsync(int cx, int cz);
    }

    /** Ein Lauf. Zustand, Spirale und Takt – ohne Bukkit, testbar. */
    static final class Run {
        final String world;
        final int centerX;
        final int centerZ;
        final int radiusChunks;
        final long total;
        long next;
        long done;
        long generated;
        long skipped;
        long failed;
        int inFlight;
        boolean running = true;
        boolean withPlayers;
        String waiting = "";
        long startedMs;
        long finishedMs;
        private final ArrayDeque<long[]> rate = new ArrayDeque<>();

        Run(String world, int centerX, int centerZ, int radiusChunks, boolean withPlayers, long startedMs) {
            this.world = world;
            this.centerX = centerX;
            this.centerZ = centerZ;
            this.radiusChunks = radiusChunks;
            this.total = (2L * radiusChunks + 1) * (2L * radiusChunks + 1);
            this.withPlayers = withPlayers;
            this.startedMs = startedMs;
        }

        /** Ein Takt. Gibt zurück, ob der Lauf damit fertig wurde. */
        boolean tick(Chunks chunks, boolean playersOnline, double lastTickMs, double heapShare, long nowMs) {
            if (!running) {
                return false;
            }
            if (playersOnline && !withPlayers) {
                waiting = "spieler";
                return false;
            }
            if (lastTickMs > LAG_MS) {
                waiting = "last";
                return false;
            }
            if (heapShare > HEAP_SHARE) {
                waiting = "speicher";
                return false;
            }
            waiting = "";
            int checks = 0;
            while (inFlight < MAX_IN_FLIGHT && next < total && checks < CHECKS_PER_TICK) {
                int[] o = spiral(next++);
                int cx = centerX + o[0];
                int cz = centerZ + o[1];
                checks++;
                if (chunks.isGenerated(cx, cz)) {
                    skipped++;
                    done++;
                    continue;
                }
                CompletableFuture<?> f = chunks.loadAsync(cx, cz);
                if (f == null) {
                    // Kein asynchrones Erzeugen: anhalten statt den Hauptthread zu blockieren (siehe Klassenkopf).
                    next--;
                    running = false;
                    waiting = "kein_async";
                    return false;
                }
                inFlight++;
                f.whenComplete((c, e) -> {
                    inFlight--;
                    done++;
                    if (e != null) {
                        failed++;
                    } else {
                        generated++;
                    }
                    rate.addLast(new long[] {System.currentTimeMillis(), 1});
                });
            }
            while (!rate.isEmpty() && nowMs - rate.peekFirst()[0] > 30_000) {
                rate.removeFirst();
            }
            if (next >= total && inFlight == 0) {
                running = false;
                finishedMs = nowMs;
                return true;
            }
            return false;
        }

        /** Erzeugte Chunks je Sekunde über die letzten 30 s. */
        double perSecond(long nowMs) {
            if (rate.isEmpty()) {
                return 0;
            }
            long span = Math.max(1000, nowMs - rate.peekFirst()[0]);
            return rate.size() * 1000.0 / span;
        }

        Map<String, Object> status(long nowMs) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("welt", world);
            m.put("mitte_x", centerX * 16 + 8);
            m.put("mitte_z", centerZ * 16 + 8);
            m.put("radius_blöcke", radiusChunks * 16);
            m.put("gesamt", total);
            m.put("fertig", done);
            m.put("erzeugt", generated);
            m.put("übersprungen", skipped);
            m.put("fehler", failed);
            m.put("läuft", running);
            m.put("wartet", waiting);
            m.put("mit_spielern", withPlayers);
            double ps = perSecond(nowMs);
            m.put("je_sekunde", Math.round(ps * 10) / 10.0);
            m.put("rest_s", ps > 0 ? Math.round((total - done) / ps) : -1);
            m.put("start_ms", startedMs);
            m.put("ende_ms", finishedMs);
            return m;
        }
    }

    /**
     * n-ter Punkt einer quadratischen Spirale um (0, 0): 0 → (0, 0), dann Ring für Ring nach außen. Die ersten
     * (2r+1)² Punkte sind genau das Quadrat mit Radius r. Rein, testbar.
     */
    static int[] spiral(long n) {
        if (n <= 0) {
            return new int[] {0, 0};
        }
        long k = (long) Math.ceil((Math.sqrt(n + 1.0) - 1) / 2);
        // Gleitkomma-Rand: k so korrigieren, dass (2k-1)² <= n < (2k+1)².
        while ((2 * k + 1) * (2 * k + 1) <= n) {
            k++;
        }
        while (k > 0 && (2 * k - 1) * (2 * k - 1) > n) {
            k--;
        }
        long side = 2 * k;
        long start = (2 * k - 1) * (2 * k - 1);
        long p = n - start;
        long x;
        long z;
        if (p < side) {            // rechte Kante, von unten nach oben
            x = k;
            z = -k + 1 + p;
        } else if (p < 2 * side) { // obere Kante, von rechts nach links
            x = k - 1 - (p - side);
            z = k;
        } else if (p < 3 * side) { // linke Kante, von oben nach unten
            x = -k;
            z = k - 1 - (p - 2 * side);
        } else {                   // untere Kante, von links nach rechts
            x = -k + 1 + (p - 3 * side);
            z = -k;
        }
        return new int[] {(int) x, (int) z};
    }

    private final Plugin plugin;
    private final Path file;
    private final java.util.function.Supplier<TickMonitor> ticks;
    private Run run;
    private int saveCountdown;

    WorldPregen(Plugin plugin, java.util.function.Supplier<TickMonitor> ticks) {
        this.plugin = plugin;
        this.file = plugin.getDataFolder().toPath().resolve(FILE);
        this.ticks = ticks;
    }

    /** Ein Lauf ist gerade aktiv (CityGrowth wartet dann). Hauptthread. */
    boolean running() {
        return run != null && run.running;
    }

    void start() {
        load();
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 200L, 1L);
    }

    Run current() {
        return run;
    }

    /** Für die Leistungsdatei des Dashboards; null ohne Lauf. */
    Map<String, Object> status() {
        return run == null ? null : run.status(System.currentTimeMillis());
    }

    private void tick() {
        Run r = run;
        if (r == null || !r.running) {
            return;
        }
        World w = Bukkit.getWorld(r.world);
        if (w == null) {
            r.waiting = "welt_fehlt";
            return;
        }
        Runtime rt = Runtime.getRuntime();
        double heap = (rt.totalMemory() - rt.freeMemory()) / (double) rt.maxMemory();
        TickMonitor m = ticks.get();
        double last = m == null ? 0 : m.lastGapMs();
        boolean finished;
        try {
            finished = r.tick(chunks(w), !Bukkit.getOnlinePlayers().isEmpty(), last, heap, System.currentTimeMillis());
        } catch (RuntimeException e) {
            // Taktgrenze: Ein Fehler beim Erzeugen hält den Lauf an, statt jeden Tick neu zu werfen.
            r.running = false;
            r.waiting = "fehler";
            LOG.log(Level.WARNING, "vorgenerierung | abbruch | welt=" + r.world, e);
            save();
            return;
        }
        if (finished) {
            LOG.info(() -> String.format(Locale.ROOT, "vorgenerierung | fertig | welt=%s chunks=%d erzeugt=%d "
                    + "übersprungen=%d fehler=%d sekunden=%d", r.world, r.total, r.generated, r.skipped, r.failed,
                    (r.finishedMs - r.startedMs) / 1000));
            save();
        } else if (--saveCountdown <= 0) {
            saveCountdown = 600;
            save();
        }
    }

    private Chunks chunks(World w) {
        java.lang.reflect.Method async = ChunkHolder.asyncMethod(w);
        return new Chunks() {
            @Override
            public boolean isGenerated(int cx, int cz) {
                return w.isChunkGenerated(cx, cz);
            }

            @Override
            public CompletableFuture<?> loadAsync(int cx, int cz) {
                if (async == null) {
                    return null;
                }
                try {
                    return (CompletableFuture<?>) async.invoke(w, cx, cz);
                } catch (ReflectiveOperationException | ClassCastException e) {
                    LOG.log(Level.WARNING, "vorgenerierung | async_fehler | grund=" + e, e);
                    return null;
                }
            }
        };
    }

    /** /bm vorgenerieren [status|stopp|weiter|&lt;welt&gt; &lt;radius&gt; [x z] [mitspielern]]. Nur Admins (Aufrufer). */
    void command(CommandSender sender, String label, String[] args) {
        String a = args.length < 2 ? "status" : args[1].toLowerCase(Locale.ROOT);
        switch (a) {
            case "status" -> Texts.info(sender, statusLine());
            case "stopp", "stop", "pause" -> {
                if (run == null || !run.running) {
                    Texts.info(sender, "Es läuft keine Vorgenerierung.");
                    return;
                }
                run.running = false;
                run.waiting = "angehalten";
                save();
                Texts.info(sender, "Vorgenerierung angehalten – weiter mit /" + label + " vorgenerieren weiter.");
            }
            case "weiter", "resume" -> {
                if (run == null || run.next >= run.total && run.inFlight == 0) {
                    Texts.info(sender, "Nichts fortzusetzen.");
                    return;
                }
                run.running = true;
                run.waiting = "";
                save();
                Texts.info(sender, "Vorgenerierung läuft weiter. " + statusLine());
            }
            default -> begin(sender, label, args);
        }
    }

    private void begin(CommandSender sender, String label, String[] args) {
        if (args.length < 3) {
            Texts.info(sender, "/" + label + " vorgenerieren <welt> <radius in Blöcken> [x z] [mitspielern] · status · "
                    + "stopp · weiter");
            return;
        }
        World w = Bukkit.getWorld(args[1]);
        if (w == null) {
            Texts.info(sender, "Welt „" + args[1] + "“ ist nicht geladen.");
            return;
        }
        if (ChunkHolder.asyncMethod(w) == null) {
            Texts.info(sender, "Dieser Server kann Chunks nicht im Hintergrund erzeugen (Paper nötig) – "
                    + "Vorgenerierung bleibt aus.");
            return;
        }
        int radius;
        int x;
        int z;
        try {
            radius = Integer.parseInt(args[2]);
            Location spawn = w.getSpawnLocation();
            x = args.length >= 5 ? Integer.parseInt(args[3]) : spawn.getBlockX();
            z = args.length >= 5 ? Integer.parseInt(args[4]) : spawn.getBlockZ();
        } catch (NumberFormatException e) {
            Texts.info(sender, "Radius und Mitte als ganze Zahlen (Blöcke).");
            return;
        }
        if (radius < MIN_RADIUS || radius > MAX_RADIUS) {
            Texts.info(sender, "Radius " + MIN_RADIUS + " bis " + MAX_RADIUS + " Blöcke.");
            return;
        }
        if (Math.abs(x) > 29_000_000 || Math.abs(z) > 29_000_000) {
            Texts.info(sender, "Mitte außerhalb der Welt.");
            return;
        }
        boolean withPlayers = args[args.length - 1].equalsIgnoreCase("mitspielern");
        if (run != null && run.running) {
            Texts.info(sender, "Vorheriger Lauf (" + run.world + ") wird ersetzt.");
        }
        run = new Run(w.getName(), x >> 4, z >> 4, (radius + 15) / 16, withPlayers, System.currentTimeMillis());
        save();
        LOG.info(() -> "vorgenerierung | start | von=" + sender.getName() + " welt=" + run.world + " mitte=" + x + ","
                + z + " radius=" + radius + " chunks=" + run.total + " mit_spielern=" + withPlayers);
        Texts.info(sender, String.format(Locale.GERMANY, "Vorgenerierung gestartet: %s, Mitte %d / %d, Radius %d "
                + "Blöcke = %,d Chunks%s.", run.world, x, z, radius, run.total,
                withPlayers ? "" : " (läuft nur, solange niemand online ist)"));
    }

    String statusLine() {
        if (run == null) {
            return "Keine Vorgenerierung.";
        }
        Map<String, Object> s = run.status(System.currentTimeMillis());
        long rest = (long) s.get("rest_s");
        String w = switch (run.waiting) {
            case "spieler" -> " · wartet, bis niemand online ist";
            case "last" -> " · wartet auf ruhigen Takt";
            case "speicher" -> " · wartet auf Speicher";
            case "welt_fehlt" -> " · Welt nicht geladen";
            case "kein_async" -> " · aus: kein Erzeugen im Hintergrund";
            case "angehalten" -> " · angehalten";
            case "fehler" -> " · abgebrochen (siehe Log)";
            default -> "";
        };
        return String.format(Locale.GERMANY, "Vorgenerierung %s: %,d / %,d Chunks (%.1f %%), neu erzeugt %,d, "
                + "schon vorhanden %,d%s%s%s", run.world, run.done, run.total, 100.0 * run.done / run.total,
                run.generated, run.skipped, run.failed > 0 ? ", Fehler " + run.failed : "",
                run.running && rest >= 0 ? String.format(Locale.GERMANY, " · %.1f/s, noch ~%s",
                        (double) s.get("je_sekunde"), rest(rest)) : run.running ? "" : " · fertig/aus", w);
    }

    /** Restzeit lesbar: unter einer Minute in Sekunden (vorher stand dort „~0 min“), sonst Minuten bzw. Stunden. */
    static String rest(long seconds) {
        if (seconds < 60) {
            return seconds + " s";
        }
        if (seconds < 3600) {
            return (seconds / 60) + " min";
        }
        return String.format(Locale.GERMANY, "%d h %02d min", seconds / 3600, seconds % 3600 / 60);
    }

    void save() {
        Run r = run;
        if (r == null) {
            return;
        }
        JsonObject o = new JsonObject();
        o.addProperty("welt", r.world);
        o.addProperty("cx", r.centerX);
        o.addProperty("cz", r.centerZ);
        o.addProperty("radius_chunks", r.radiusChunks);
        // Was gerade in Arbeit ist, gilt als nicht erledigt: nach einem Neustart prüft isChunkGenerated es erneut.
        o.addProperty("next", Math.max(0, r.next - r.inFlight));
        o.addProperty("done", Math.max(0, r.done));
        o.addProperty("generated", r.generated);
        o.addProperty("skipped", r.skipped);
        o.addProperty("failed", r.failed);
        o.addProperty("running", r.running);
        o.addProperty("with_players", r.withPlayers);
        o.addProperty("started_ms", r.startedMs);
        o.addProperty("finished_ms", r.finishedMs);
        String text = GSON.toJson(o);
        DashboardStatus.write(file, text);
    }

    private void load() {
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            JsonObject o = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            Run r = new Run(o.get("welt").getAsString(), o.get("cx").getAsInt(), o.get("cz").getAsInt(),
                    Math.max(1, Math.min(MAX_RADIUS / 16 + 1, o.get("radius_chunks").getAsInt())),
                    o.get("with_players").getAsBoolean(), o.get("started_ms").getAsLong());
            r.next = Math.max(0, Math.min(r.total, o.get("next").getAsLong()));
            r.done = r.next;
            r.generated = o.get("generated").getAsLong();
            r.skipped = o.get("skipped").getAsLong();
            r.failed = o.get("failed").getAsLong();
            r.running = o.get("running").getAsBoolean() && r.next < r.total;
            r.finishedMs = o.get("finished_ms").getAsLong();
            run = r;
            if (r.running) {
                LOG.info(() -> "vorgenerierung | fortsetzen | welt=" + r.world + " ab=" + r.next + "/" + r.total);
            }
        } catch (IOException | RuntimeException e) {
            // Kaputte Datei: kein Lauf. Nicht fail-closed nötig – es geht nur um Vorarbeit, nicht um Rechte.
            LOG.warning(() -> "vorgenerierung | datei_unlesbar | grund=" + e.getMessage());
        }
    }
}
