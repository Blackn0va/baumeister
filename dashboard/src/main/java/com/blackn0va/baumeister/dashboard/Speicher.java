package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeMap;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Speicherbelegung des Minecraft-Ordners (2026-12-08): Wo liegen die Gigabytes, was darf weg?
 *
 * Vorher zeigte das Dashboard nur „Platte zu 3 % voll“. Gemessen auf dev01 am 2026-12-08: Welt 2,55 GB, logs 897 MB –
 * davon 895 MB eine einzige absturz-2026-10-30-1659.log –, 25 Ordner plugins-backup-* mit zusammen ~0,5 GB. Das sah
 * man nur per SSH mit du. Jetzt: Bereiche, Welten je Dimension, die 15 größten Dateien und was das Aufräumen freigäbe.
 *
 * Gelesen wird als Dienstbenutzer (Ordner 0755, gemessen: du über /srv/minecraft in 0,2 s). Symlinks werden nicht
 * verfolgt – sonst zählte ein Link auf / die ganze Platte mit. Ergebnis 10 min im Zwischenspeicher.
 *
 * Aufräumen löscht als root über den Helfer (Dateien gehören root) und nur zwei feste Arten mit Mindestalter:
 * - logs: *.log.gz und absturz-*.log, älter als N Tage (latest.log, gc.log bleiben immer)
 * - plugin-sicherungen: plugins-backup-JJJJ-MM-TT, Datum im Namen älter als N Tage; der neueste Ordner bleibt immer,
 *   weil „Vorige Fassung“ (plugin zurueck) aus ihm holt. (umlaut-ok: Helferprotokoll nur ASCII)
 * N mindestens 7: Wer das kleiner macht, löscht womöglich die Sicherung des Deploys von gestern.
 * Gegenstück: baumeister-dashboard-helfer, „aufraeumen …“ (umlaut-ok). Die Regeln hier und dort müssen gleich sein,
 * sonst zeigt die Seite eine andere Menge an, als der Helfer löscht.
 *
 * Threads: von HTTP-Threads und MCP; Zwischenspeicher synchronized. Fehler: unlesbare Teile werden gezählt, nicht
 * geworfen; Aufräumen meldet Helferfehler als Dashboard.UserError.
 */
final class Speicher {

    static final int MIN_TAGE = 7;
    static final int MAX_TAGE = 365;
    static final int LOG_TAGE = 30;
    static final int SICHERUNG_TAGE = 14;
    static final Pattern BACKUP = Pattern.compile("plugins-backup-(\\d{4}-\\d{2}-\\d{2})");
    static final Pattern ALTLOG = Pattern.compile(".+\\.log\\.gz|absturz-.+\\.log");
    private static final long TTL_MS = 10 * 60_000L;
    private static final int TOP = 15;
    private static final Logger LOG = Logger.getLogger("dashboard");

    private final Path dir;
    private final Clock clock;
    private final Commands.Privileged helper;
    private final ZoneId zone;
    private Map<String, Object> cached;
    private long until;

    Speicher(Path minecraftDir, Clock clock, Commands.Privileged helper, ZoneId zone) {
        this.dir = minecraftDir;
        this.clock = clock;
        this.helper = helper;
        this.zone = zone;
    }

    synchronized Map<String, Object> scan(boolean fresh) throws IOException {
        long now = clock.millis();
        if (!fresh && cached != null && now < until) {
            return cached;
        }
        cached = measure(now);
        until = now + TTL_MS;
        return cached;
    }

    synchronized void invalidate() {
        cached = null;
    }

    private Map<String, Object> measure(long now) throws IOException {
        long t0 = System.nanoTime();
        String levelName = ServerEigenschaften.levelName(dir.resolve("server.properties"));
        Map<String, long[]> top = new TreeMap<>();      // Ordner/Datei der obersten Ebene → [bytes, dateien]
        Map<String, long[]> dims = new TreeMap<>();     // namespace:name → [bytes, dateien]
        Map<String, long[]> backups = new TreeMap<>();  // plugins-backup-<datum> → [bytes, dateien]
        long[] oldLogs = new long[2];
        long[] unreadable = new long[1];
        long logCut = now - LOG_TAGE * 86_400_000L;
        PriorityQueue<Object[]> biggest = new PriorityQueue<>(Comparator.comparingLong(o -> (Long) o[1]));
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes a) {
                if (!a.isRegularFile()) {
                    return FileVisitResult.CONTINUE; // Symlinks, Sockets: nicht mitzählen
                }
                Path rel = dir.relativize(file);
                long size = a.size();
                String first = rel.getName(0).toString();
                add(top, first, size);
                if (first.equals(levelName) && rel.getNameCount() > 4 && rel.getName(1).toString().equals("dimensions")) {
                    add(dims, rel.getName(2) + ":" + rel.getName(3), size);
                }
                if (BACKUP.matcher(first).matches()) {
                    add(backups, first, size);
                }
                if (first.equals("logs") && rel.getNameCount() == 2 && ALTLOG.matcher(rel.getName(1).toString())
                        .matches() && a.lastModifiedTime().toMillis() < logCut) {
                    oldLogs[0]++;
                    oldLogs[1] += size;
                }
                biggest.add(new Object[] {rel.toString().replace('\\', '/'), size, a.lastModifiedTime().toMillis()});
                if (biggest.size() > TOP) {
                    biggest.poll();
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                unreadable[0]++;
                return FileVisitResult.CONTINUE; // ohne Leserecht: weiterzählen, Anzahl steht in der Antwort
            }
        });

        long total = 0;
        List<Map<String, Object>> areas = new ArrayList<>();
        long backupBytes = 0;
        long backupFiles = 0;
        for (Map.Entry<String, long[]> e : top.entrySet()) {
            total += e.getValue()[0];
            if (BACKUP.matcher(e.getKey()).matches()) {
                backupBytes += e.getValue()[0];
                backupFiles += e.getValue()[1];
                continue;
            }
            areas.add(area(e.getKey(), kind(e.getKey(), levelName), e.getValue()[0], e.getValue()[1]));
        }
        if (!backups.isEmpty()) {
            areas.add(area("plugins-backup-* (" + backups.size() + " Ordner)", "Plugin-Sicherungen", backupBytes,
                    backupFiles));
        }
        areas.sort(Comparator.comparingLong((Map<String, Object> m) -> (Long) m.get("bytes")).reversed());

        List<Map<String, Object>> worlds = new ArrayList<>();
        for (Map.Entry<String, long[]> e : dims.entrySet()) {
            worlds.add(area(e.getKey(), "Dimension", e.getValue()[0], e.getValue()[1]));
        }
        worlds.sort(Comparator.comparingLong((Map<String, Object> m) -> (Long) m.get("bytes")).reversed());

        List<Object[]> big = new ArrayList<>(biggest);
        big.sort(Comparator.comparingLong((Object[] o) -> (Long) o[1]).reversed());
        List<Map<String, Object>> files = new ArrayList<>();
        for (Object[] o : big) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("pfad", o[0]);
            m.put("bytes", o[1]);
            m.put("zeit_ms", o[2]);
            files.add(m);
        }

        long[] oldBackups = oldBackups(backups, LocalDate.ofInstant(java.time.Instant.ofEpochMilli(now), zone),
                SICHERUNG_TAGE);
        Map<String, Object> cleanup = new LinkedHashMap<>();
        cleanup.put("logs", Map.of("tage", LOG_TAGE, "anzahl", oldLogs[0], "bytes", oldLogs[1]));
        cleanup.put("plugin-sicherungen", Map.of("tage", SICHERUNG_TAGE, "anzahl", oldBackups[0], "bytes",
                oldBackups[1]));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ordner", dir.toString().replace('\\', '/'));
        out.put("gesamt", total);
        out.put("platte", disk());
        out.put("bereiche", areas);
        out.put("welten", worlds);
        out.put("größte", files);
        out.put("aufräumbar", cleanup);
        out.put("unlesbar", unreadable[0]);
        out.put("dauer_ms", (System.nanoTime() - t0) / 1_000_000);
        out.put("stand_ms", now);
        return out;
    }

    /**
     * Welche plugins-backup-Ordner fielen beim Aufräumen weg: Datum im Namen vor heute − tage, der neueste bleibt.
     * Paketprivat für den Test; dieselbe Regel steht im Helfer.
     */
    static long[] oldBackups(Map<String, long[]> backups, LocalDate today, int days) {
        LocalDate cut = today.minusDays(days);
        String newest = backups.keySet().stream().max(Comparator.naturalOrder()).orElse("");
        long[] r = new long[2];
        for (Map.Entry<String, long[]> e : backups.entrySet()) {
            Matcher m = BACKUP.matcher(e.getKey());
            if (!m.matches() || e.getKey().equals(newest)) {
                continue;
            }
            LocalDate d;
            try {
                d = LocalDate.parse(m.group(1));
            } catch (java.time.format.DateTimeParseException ex) {
                continue; // „2026-13-40“: kein Datum, der Helfer vergleicht als Text und ließe ihn auch nicht weg
            }
            if (d.isBefore(cut)) {
                r[0]++;
                r[1] += e.getValue()[0];
            }
        }
        return r;
    }

    private Map<String, Object> disk() {
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            FileStore fs = Files.getFileStore(dir);
            m.put("gesamt", fs.getTotalSpace());
            m.put("frei", fs.getUsableSpace());
        } catch (IOException e) {
            m.put("fehler", "Platte nicht lesbar");
        }
        return m;
    }

    private static void add(Map<String, long[]> m, String key, long size) {
        long[] v = m.computeIfAbsent(key, k -> new long[2]);
        v[0] += size;
        v[1]++;
    }

    private static Map<String, Object> area(String name, String kind, long bytes, long files) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("art", kind);
        m.put("bytes", bytes);
        m.put("dateien", files);
        return m;
    }

    static String kind(String name, String levelName) {
        if (name.equals(levelName) || name.startsWith(levelName + "_")) {
            return "Welt";
        }
        return switch (name) {
            case "logs" -> "Logs";
            case "plugins" -> "Plugins";
            case "crash-reports" -> "Absturzberichte";
            case "libraries", "versions", "bundler", "cache" -> "Laufzeit";
            default -> name.endsWith(".jar") ? "Serverprogramm" : "Sonstiges";
        };
    }

    /** Aufräumen über den Helfer. Nur die zwei Arten, Tage 7–365 (Grenzen gleich im Helfer). */
    String cleanup(String art, int days, String by) throws Dashboard.UserError, IOException {
        if (!"logs".equals(art) && !"plugin-sicherungen".equals(art)) {
            throw new Dashboard.UserError(400, "Aufräumen kennt nur logs und plugin-sicherungen.");
        }
        if (days < MIN_TAGE || days > MAX_TAGE) {
            throw new Dashboard.UserError(400, "Mindestalter " + MIN_TAGE + "–" + MAX_TAGE + " Tage.");
        }
        LOG.info("dashboard | aufräumen | von=" + by + " art=" + art + " tage=" + days);
        Commands.Result r = helper.call("aufraeumen " + art + " " + days); // umlaut-ok: Helferprotokoll ASCII
        invalidate();
        if (!r.ok()) {
            throw new Dashboard.UserError(502, "Helfer meldet Fehler: " + r.output().strip());
        }
        return r.output().strip();
    }
}
