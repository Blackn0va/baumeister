package com.blackn0va.baumeister.dashboard;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Weltkarte im Browser aus den Übersichtsdaten der Plugin-Minikarte (plugins/Baumeister/minikarte/&lt;welt&gt;/
 * r.&lt;x&gt;.&lt;z&gt;.bin.gz, Format „BMK1“ aus OverviewStore im Plugin).
 *
 * Die Daten lädt das Plugin ohnehin für seine Minikarte – das Dashboard liest nur die Dateien, lädt nie einen Chunk und
 * stört den Server deshalb nicht. Je Region 32 × 32 Chunks mit 4 × 4 Stichproben (alle 4 Blöcke eine): 128 × 128
 * Punkte, ein Punkt = 4 × 4 Blöcke. Aus jeder Stichprobe wird ein Palettenbyte wie bei Vanilla-Karten
 * (Grundfarbe × 4 + Helligkeit), die Helligkeit aus dem Höhenunterschied zum nördlichen Nachbarn – so sehen Hänge
 * plastisch aus wie auf einer Karte im Spiel. Die Farben setzt die Seite aus der Vanilla-Palette (app.js).
 *
 * Gegenstück im Plugin: OverviewStore.pack/base/height (src/main/java/…/minimap/OverviewStore.java). Wer dort das
 * Format ändert, ändert es hier mit – sonst zeigt die Karte Rauschen (MAGIC-Prüfung bricht dann ab).
 *
 * Threads: zustandslos. Fehler: IOException bei fremden/kaputten Dateien.
 */
final class Weltkarte {

    static final int MAGIC = 0x424D4B31;
    static final int REGION = 32;
    static final int PER_CHUNK = 16;
    static final int SIZE = REGION * 4;
    static final Pattern WORLD = Pattern.compile("[A-Za-z0-9_.-]{1,64}");
    static final Pattern FILE = Pattern.compile("r\\.(-?\\d{1,6})\\.(-?\\d{1,6})\\.bin\\.gz");
    private static final int PRESENT = 1 << 24;
    private static final int ROAD = 0x80;

    private final Path root;
    /** Verkleinerte Regionen je Welt, gültig solange Größe und Änderungszeit der Datei gleich bleiben. */
    private final Map<String, Map<String, Thumb>> thumbs = new java.util.concurrent.ConcurrentHashMap<>();

    /** Kleinbild einer Region: Stichprobe jedes 8. Punkts, 16 × 16 Palettenbytes (1 Punkt = 32 Blöcke). */
    private record Thumb(long stamp, byte[] px) {
    }

    /** Punkte je Region im Kleinbild – 1 Punkt = 512 / THUMB = 32 Blöcke. */
    static final int THUMB = 16;
    /**
     * Höchstens so viele Bildpunkte hat die Gesamtübersicht (8 MB). Hat eine Welt mehr Regionen, wird je Region gröber
     * gerechnet (8 × 8, 4 × 4 …) statt den Speicher zu sprengen.
     */
    static final long MAX_OVERVIEW_PIXELS = 8L << 20;

    Weltkarte(Path minecraftDir) {
        this.root = minecraftDir.resolve("plugins/Baumeister/minikarte");
    }

    List<String> worlds() throws IOException {
        List<String> out = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return out;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(root)) {
            for (Path p : ds) {
                String n = p.getFileName().toString();
                if (Files.isDirectory(p) && WORLD.matcher(n).matches()) {
                    out.add(n);
                }
            }
        }
        out.sort(null);
        return out;
    }

    /** Regionen einer Welt als [x, z] (Regionskoordinaten, 1 Region = 512 Blöcke). */
    List<int[]> regions(String world) throws IOException, Dashboard.UserError {
        Path dir = worldDir(world);
        List<int[]> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "r.*.bin.gz")) {
            for (Path p : ds) {
                Matcher m = FILE.matcher(p.getFileName().toString());
                if (m.matches()) {
                    out.add(new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))});
                }
            }
        }
        return out;
    }

    private Path worldDir(String world) throws Dashboard.UserError {
        if (world == null || !WORLD.matcher(world).matches() || world.startsWith(".")) {
            throw new Dashboard.UserError(400, "Ungültiger Weltname.");
        }
        return root.resolve(world);
    }

    /** 128 × 128 Palettenbytes (0 = unbekannt) einer Region, Zeile für Zeile von Nord nach Süd. */
    /**
     * Kennung des Stands einer Region für ETag/304 (2026-12-13): Größe und Änderungszeit der Datei. Vorher lieferte
     * jede Anfrage nach 60 s die Region neu – entpacken, 16 384 Stichproben schattieren, 16 KB senden –, obwohl das
     * Plugin eine Region nur beim Entladen ihrer Chunks neu schreibt. Wer sie aus dem Inhalt rechnete, müsste die Datei
     * jedes Mal lesen und spart nichts.
     */
    String regionTag(String world, int rx, int rz) throws IOException, Dashboard.UserError {
        Path f = worldDir(world).resolve("r." + rx + "." + rz + ".bin.gz");
        if (!Files.exists(f)) {
            throw new Dashboard.UserError(404, "Region nicht gescannt.");
        }
        java.nio.file.attribute.BasicFileAttributes a = Files.readAttributes(f,
                java.nio.file.attribute.BasicFileAttributes.class);
        return "\"r" + Long.toHexString(a.lastModifiedTime().toMillis()) + "-" + Long.toHexString(a.size()) + "\"";
    }

    byte[] regionImage(String world, int rx, int rz) throws IOException, Dashboard.UserError {
        Path f = worldDir(world).resolve("r." + rx + "." + rz + ".bin.gz");
        if (!Files.exists(f)) {
            throw new Dashboard.UserError(404, "Region nicht gescannt.");
        }
        int[] data;
        try (InputStream in = Files.newInputStream(f)) {
            data = decode(in);
        }
        return render(data);
    }

    /**
     * Ganze Welt auf einmal (2026-12-18, Nutzer: „soweit raus zoomen, dass ich die gesamte Minecraft-Karte sehe“).
     * Vorher lud die Seite jede Region einzeln (16 KB, höchstens 8 zugleich) und ließ nur bis 1:32 heraus – die
     * Hauptwelt hat nach der Vorgenerierung über 1 500 Regionen, das wären 25 MB und Minuten Wartezeit gewesen.
     * Jetzt: je Region ein Kleinbild (jeder 8. Punkt), im Speicher gehalten, bis das Plugin die Datei neu schreibt.
     *
     * Bewusst eine Liste statt eines Rechtecks: Auf dev01 lagen 2026-12-18 neben 1 175 Regionen um den Spawn 17 am
     * Weltrand (Region 58 594 ≈ 30 Mio. Blöcke). Ein Rechteck um alles hätte 58 600² Regionen umfasst.
     *
     * Antwort: 2 × int (Big Endian) Anzahl, Punkte je Region p; dann je Region int rx, int rz und p × p Palettenbytes
     * (Zeile für Zeile von Nord nach Süd, 0 = unbekannt).
     */
    byte[] overview(String world) throws IOException, Dashboard.UserError {
        return overview(world, MAX_OVERVIEW_PIXELS);
    }

    /** Wie {@link #overview(String)} mit einstellbarer Obergrenze – für den Test der Vergröberung. */
    byte[] overview(String world, long maxPixels) throws IOException, Dashboard.UserError {
        Path dir = worldDir(world);
        List<int[]> regions = regions(world);
        Map<String, Thumb> cache = thumbs.computeIfAbsent(world, w -> new java.util.concurrent.ConcurrentHashMap<>());
        int p = THUMB;
        while (p > 1 && (long) regions.size() * p * p > maxPixels) {
            p /= 2;
        }
        int step = THUMB / p;
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(8 + regions.size() * (8 + p * p));
        java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
        java.util.List<int[]> kept = new ArrayList<>();
        java.util.List<Thumb> pics = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int[] r : regions) {
            String key = r[0] + "," + r[1];
            seen.add(key);
            Thumb t = thumb(dir.resolve("r." + r[0] + "." + r[1] + ".bin.gz"), key, cache);
            if (t != null) {
                kept.add(r);
                pics.add(t);
            }
        }
        cache.keySet().retainAll(seen);
        out.writeInt(kept.size());
        out.writeInt(p);
        for (int i = 0; i < kept.size(); i++) {
            out.writeInt(kept.get(i)[0]);
            out.writeInt(kept.get(i)[1]);
            byte[] px = pics.get(i).px();
            for (int z = 0; z < p; z++) {
                for (int x = 0; x < p; x++) {
                    out.writeByte(px[z * step * THUMB + x * step]);
                }
            }
        }
        out.flush();
        return bytes.toByteArray();
    }

    /** Kleinbild aus dem Speicher oder frisch gerechnet; null bei kaputter Datei (die Region bleibt dann leer). */
    private Thumb thumb(Path f, String key, Map<String, Thumb> cache) throws IOException {
        java.nio.file.attribute.BasicFileAttributes a;
        try {
            a = Files.readAttributes(f, java.nio.file.attribute.BasicFileAttributes.class);
        } catch (java.nio.file.NoSuchFileException e) {
            return null;  // zwischen Auflisten und Lesen gelöscht
        }
        long stamp = a.lastModifiedTime().toMillis() * 31 + a.size();
        Thumb t = cache.get(key);
        if (t != null && t.stamp() == stamp) {
            return t;
        }
        byte[] full;
        try (InputStream in = Files.newInputStream(f)) {
            full = render(decode(in));
        } catch (IOException e) {
            // Eine kaputte Region soll nicht die ganze Übersicht verhindern – sie bleibt einfach leer.
            return null;
        }
        int step = SIZE / THUMB;
        byte[] px = new byte[THUMB * THUMB];
        for (int z = 0; z < THUMB; z++) {
            for (int x = 0; x < THUMB; x++) {
                px[z * THUMB + x] = full[(z * step + step / 2) * SIZE + x * step + step / 2];
            }
        }
        t = new Thumb(stamp, px);
        cache.put(key, t);
        return t;
    }

    static int[] decode(InputStream raw) throws IOException {
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(raw))) {
            if (in.readInt() != MAGIC) {
                throw new IOException("Keine Minikarten-Region (BMK1 fehlt).");
            }
            int n = in.readInt();
            if (n != REGION * REGION * PER_CHUNK) {
                throw new IOException("Region mit falscher Länge " + n + ".");
            }
            int[] data = new int[n];
            for (int i = 0; i < n; i++) {
                data[i] = in.readInt();
            }
            return data;
        }
    }

    /** Stichprobe an Punkt (px, pz) der Region (0..127). */
    static int at(int[] data, int px, int pz) {
        int chunk = (pz >> 2) * REGION + (px >> 2);
        return data[chunk * PER_CHUNK + (pz & 3) * 4 + (px & 3)];
    }

    static byte[] render(int[] data) {
        byte[] out = new byte[SIZE * SIZE];
        for (int pz = 0; pz < SIZE; pz++) {
            for (int px = 0; px < SIZE; px++) {
                int v = at(data, px, pz);
                if ((v & PRESENT) == 0) {
                    continue;
                }
                int base = v & 0xFF;
                boolean road = (base & ROAD) != 0;
                base &= 0x7F;
                if (road) {
                    base = 8; // Straßen wie im Plugin weiß (Vanilla SNOW)
                }
                if (base == 0 || base > 61) {
                    continue;
                }
                int h = ((v >> 8) & 0xFFFF) - 32768;
                int north = pz > 0 ? at(data, px, pz - 1) : 0;
                int shade = 1;
                if ((north & PRESENT) != 0 && base != 12) {
                    int hn = ((north >> 8) & 0xFFFF) - 32768;
                    shade = h > hn ? 2 : h < hn ? 0 : 1;
                } else if (base == 12) {
                    shade = h % 2 == 0 ? 1 : 2; // Wasser leicht gemustert statt Höhenschatten
                }
                out[pz * SIZE + px] = (byte) (base * 4 + shade);
            }
        }
        return out;
    }

    /** Antwort von „data get entity &lt;name&gt; Pos“: „… entity data: [12.5d, 64.0d, -3.2d]“ → {x, y, z}. */
    static double[] parsePos(String answer) {
        // Mit Exponent (2026-12-18): Ab 10 Mio. schreibt Minecraft „2.999987746371664E7d“. Vorher passte das Muster
        // nicht, und ein Spieler am Weltrand verschwand von der Karte und ließ sich nicht verfolgen (Nutzer bei
        // x/z ≈ 30 Mio.). Wer den Exponenten wieder streicht, verliert genau diese Spieler.
        String n = "(-?[0-9.]+(?:E-?[0-9]+)?)d";
        Matcher m = Pattern.compile("\\[" + n + ", " + n + ", " + n + "\\]").matcher(answer);
        if (!m.find()) {
            return null;
        }
        return new double[] {Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2)),
                Double.parseDouble(m.group(3))};
    }

    /** Wie {@link #parseDimension(String, String)} mit Hauptwelt „world“. */
    static String parseDimension(String answer) {
        return parseDimension(answer, "world");
    }

    /**
     * „… entity data: "baumeister:erde"“ → Bukkit-Weltname, so wie die Minikarte ihre Ordner nennt.
     *
     * Vorher (bis 2026-12-07) zählte nur der Teil nach dem Doppelpunkt: Aus „baumeister:erde“ wurde „erde“, die Karte
     * kennt die Welt aber als „world_baumeister_erde“. Der Spieler am Grand Canyon (Erdwelt) erschien deshalb nie auf
     * der Karte, und der Klick auf seinen Namen sprang in eine Welt, die es nicht gibt (Meldung des Nutzers).
     * Regel wie in Bukkit/Spigot (EarthService.WORLD_SUFFIX im Plugin, dort an der Geländewelt gemessen):
     * minecraft:overworld → Hauptwelt, minecraft:the_nether/the_end → Hauptwelt_nether/_the_end, minecraft:&lt;name&gt;
     * → &lt;name&gt; (per WorldCreator angelegt, z. B. stadtwelt), &lt;ns&gt;:&lt;pfad&gt; → Hauptwelt_&lt;ns&gt;_&lt;pfad&gt;
     * (Datapack-Dimensionen wie baumeister:erde). Wer wieder nur den Pfad nimmt, verliert Erd- und Geländewelt.
     */
    static String parseDimension(String answer, String mainWorld) {
        Matcher m = Pattern.compile("\"([a-z0-9_.-]+):([a-z0-9_./-]+)\"").matcher(answer);
        if (!m.find()) {
            return "";
        }
        String ns = m.group(1);
        String path = m.group(2).replace('/', '_');
        if (!ns.equals("minecraft")) {
            return mainWorld + "_" + ns + "_" + path;
        }
        return switch (path) {
            case "overworld" -> mainWorld;
            case "the_nether" -> mainWorld + "_nether";
            case "the_end" -> mainWorld + "_the_end";
            default -> path;
        };
    }

    /** level-name aus server.properties (Vorgabe „world“) – der Name der Hauptwelt. */
    static String mainWorld(Path minecraftDir) {
        java.util.Properties p = new java.util.Properties();
        try (var r = Files.newBufferedReader(minecraftDir.resolve("server.properties"),
                java.nio.charset.StandardCharsets.UTF_8)) {
            p.load(r);
        } catch (IOException e) {
            return "world"; // keine server.properties lesbar: Minecraft-Vorgabe
        }
        String v = p.getProperty("level-name", "world").strip();
        return WORLD.matcher(v).matches() ? v : "world";
    }

    static Map<String, Object> player(String name, double[] pos, String world) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("x", Math.round(pos[0]));
        m.put("y", Math.round(pos[1]));
        m.put("z", Math.round(pos[2]));
        m.put("welt", world);
        return m;
    }
}
