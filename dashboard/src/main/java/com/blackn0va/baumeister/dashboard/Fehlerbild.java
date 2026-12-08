package com.blackn0va.baumeister.dashboard;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Fehlerbild (2026-12-08): Absturzberichte und die Warnungen/Fehler im Server-Log, gebündelt.
 *
 * Vorher sah man Fehler nur einzeln im Live-Feed (und nur ab Start des Dashboards) oder über log_suchen, wenn man den
 * Text schon kannte. Die Frage „was meckert der Server ständig?“ blieb offen. Jetzt werden WARN/ERROR/FATAL aus
 * latest.log und den gepackten Logs der letzten Tage zu Mustern zusammengefasst: Zahlen, UUIDs, Hex-Werte und Text in
 * Anführungszeichen werden zu Platzhaltern, gleiche Muster gezählt. Gemessen auf dev01 (2026-12-08): 2 Fehler am
 * 07.12., beide „Username '…' tried to join with an invalid session“ – also ein Muster mit Anzahl 2.
 *
 * Absturzberichte: crash-reports/*.txt mit Zeit, Beschreibung und Ausnahme aus dem Kopf (die ersten 60 Zeilen).
 *
 * Grenzen, damit eine Riesen-Datei den 48-MiB-Heap nicht sprengt: latest.log höchstens die letzten 8 MiB, je .log.gz
 * höchstens 32 MiB entpackt, Bericht lesen höchstens 256 KiB, höchstens 7 Tage zurück. Spielerchat ist INFO und
 * kommt nicht vor.
 *
 * Threads: zustandslos. Fehler: unlesbare Dateien werden übersprungen und gezählt.
 */
final class Fehlerbild {

    static final int MAX_TAGE = 7;
    static final long LATEST_MAX = 8L * 1024 * 1024;
    static final long GZ_MAX = 32L * 1024 * 1024;
    static final int REPORT_MAX = 256 * 1024;
    static final Pattern REPORT = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,120}\\.txt");
    private static final Pattern LINE = Pattern.compile("^\\[(\\d\\d:\\d\\d:\\d\\d)] \\[([^\\]]+)/(WARN|ERROR|FATAL)]: (.*)$");
    private static final Pattern GZ = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})-\\d+\\.log\\.gz");
    private static final Pattern UUID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern HEX = Pattern.compile("0x[0-9a-fA-F]+|\\b[0-9a-f]{12,}\\b");
    private static final Pattern QUOTED = Pattern.compile("'[^']{0,80}'|\"[^\"]{0,80}\"");
    private static final Pattern DIGITS = Pattern.compile("-?\\d+(?:[.,]\\d+)?");

    private final Path dir;

    Fehlerbild(Path minecraftDir) {
        this.dir = minecraftDir;
    }

    // ---------------------------------------------------------------- Absturzberichte

    List<Map<String, Object>> reports() throws IOException {
        Path cr = dir.resolve("crash-reports");
        List<Map<String, Object>> out = new ArrayList<>();
        if (!Files.isDirectory(cr)) {
            return out;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(cr, "*.txt")) {
            for (Path p : ds) {
                if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", p.getFileName().toString());
                m.put("bytes", Files.size(p));
                m.put("zeit_ms", Files.getLastModifiedTime(p).toMillis());
                m.putAll(head(p));
                out.add(m);
            }
        }
        out.sort(Comparator.comparingLong((Map<String, Object> m) -> (Long) m.get("zeit_ms")).reversed());
        return out;
    }

    /** Zeit, Beschreibung und erste Ausnahme aus dem Kopf eines Absturzberichts. Paketprivat für Tests. */
    static Map<String, Object> head(Path p) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("beschreibung", "");
        m.put("ausnahme", "");
        try (BufferedReader r = reader(Files.newInputStream(p))) {
            boolean afterDescription = false;
            String line;
            for (int i = 0; i < 60 && (line = r.readLine()) != null; i++) {
                if (line.startsWith("Time: ")) {
                    m.put("zeit", line.substring(6).strip());
                } else if (line.startsWith("Description: ")) {
                    m.put("beschreibung", cut(line.substring(13).strip(), 200));
                    afterDescription = true;
                } else if (afterDescription && !line.isBlank()) {
                    m.put("ausnahme", cut(line.strip(), 300));
                    break;
                }
            }
        }
        return m;
    }

    String report(String name) throws IOException, Dashboard.UserError {
        if (name == null || !REPORT.matcher(name).matches()) {
            throw new Dashboard.UserError(400, "Ungültiger Berichtsname.");
        }
        Path p = dir.resolve("crash-reports").resolve(name);
        // Nur eine echte Datei direkt im Ordner: kein Symlink (der könnte auf /etc zeigen – lesbar wäre es für den
        // Dienstbenutzer zwar ohnehin, aber das Dashboard soll nur Absturzberichte ausliefern).
        if (!p.getParent().equals(dir.resolve("crash-reports")) || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
            throw new Dashboard.UserError(404, "Bericht nicht gefunden.");
        }
        try (InputStream in = Files.newInputStream(p)) {
            byte[] b = in.readNBytes(REPORT_MAX);
            String text = new String(b, StandardCharsets.UTF_8);
            return b.length == REPORT_MAX ? text + "\n… (gekürzt auf 256 KiB)" : text;
        }
    }

    // ---------------------------------------------------------------- Log-Muster

    /** Muster aus latest.log und den .log.gz der letzten {@code days} Tage bis {@code today}. */
    Map<String, Object> patterns(int days, LocalDate today) throws IOException {
        int d = Math.max(0, Math.min(MAX_TAGE, days));
        Map<String, Map<String, Object>> groups = new LinkedHashMap<>();
        int[] lines = new int[1];
        List<String> sources = new ArrayList<>();
        int skipped = 0;
        Path logs = dir.resolve("logs");
        if (d > 0 && Files.isDirectory(logs)) {
            List<Path> gz = new ArrayList<>();
            LocalDate from = today.minusDays(d);
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(logs, "*.log.gz")) {
                for (Path p : ds) {
                    Matcher m = GZ.matcher(p.getFileName().toString());
                    if (!m.matches() || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                        continue;
                    }
                    try {
                        if (!LocalDate.parse(m.group(1)).isBefore(from)) {
                            gz.add(p);
                        }
                    } catch (java.time.format.DateTimeParseException e) {
                        skipped++; // „2026-13-40-1.log.gz“ – kein Datum
                    }
                }
            }
            gz.sort(Comparator.comparing(p -> p.getFileName().toString()));
            for (Path p : gz) {
                String date = p.getFileName().toString().substring(0, 10);
                try (BufferedReader r = reader(new LimitedStream(new GZIPInputStream(Files.newInputStream(p)), GZ_MAX))) {
                    scan(r, date, groups, lines);
                    sources.add(p.getFileName().toString());
                } catch (IOException e) {
                    skipped++; // kaputtes Archiv (Server beim Packen abgestürzt): überspringen
                }
            }
        }
        Path latest = logs.resolve("latest.log");
        if (Files.isRegularFile(latest, LinkOption.NOFOLLOW_LINKS)) {
            try (InputStream in = Files.newInputStream(latest)) {
                long size = Files.size(latest);
                if (size > LATEST_MAX) {
                    in.skipNBytes(size - LATEST_MAX);
                }
                try (BufferedReader r = reader(in)) {
                    if (size > LATEST_MAX) {
                        r.readLine(); // angeschnittene erste Zeile
                    }
                    scan(r, LocalDate.ofInstant(Files.getLastModifiedTime(latest).toInstant(),
                            java.time.ZoneId.systemDefault()).toString(), groups, lines);
                    sources.add("latest.log");
                }
            }
        }
        List<Map<String, Object>> list = new ArrayList<>(groups.values());
        list.sort(Comparator.comparingInt((Map<String, Object> m) -> (Integer) m.get("anzahl")).reversed());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("muster", list.size() > 50 ? new ArrayList<>(list.subList(0, 50)) : list);
        out.put("muster_gesamt", list.size());
        out.put("meldungen", lines[0]);
        out.put("quellen", sources);
        out.put("übersprungen", skipped);
        out.put("tage", d);
        return out;
    }

    private static void scan(BufferedReader r, String date, Map<String, Map<String, Object>> groups, int[] lines)
            throws IOException {
        String line;
        while ((line = r.readLine()) != null) {
            Matcher m = LINE.matcher(line);
            if (!m.matches()) {
                continue;
            }
            lines[0]++;
            String level = m.group(3);
            String thread = DIGITS.matcher(m.group(2)).replaceAll("#");
            String msg = Rcon.stripColors(m.group(4));
            String key = level + "|" + thread + "|" + normalize(msg);
            Map<String, Object> g = groups.get(key);
            String when = date + " " + m.group(1);
            if (g == null) {
                if (groups.size() >= 2000) {
                    continue; // Schutz gegen ein Log aus lauter verschiedenen Zeilen
                }
                g = new LinkedHashMap<>();
                g.put("stufe", level);
                g.put("quelle", cut(thread, 60));
                g.put("muster", normalize(msg));
                g.put("beispiel", cut(msg, 300));
                g.put("anzahl", 0);
                g.put("erstes", when);
                groups.put(key, g);
            }
            g.put("anzahl", (Integer) g.get("anzahl") + 1);
            g.put("letztes", when);
        }
    }

    /** Zahlen, UUIDs, Hex und Zitate zu Platzhaltern – gleiche Ursache, gleiches Muster. Paketprivat für Tests. */
    static String normalize(String msg) {
        String s = UUID.matcher(msg).replaceAll("<uuid>");
        s = HEX.matcher(s).replaceAll("<hex>");
        s = QUOTED.matcher(s).replaceAll("'…'");
        s = DIGITS.matcher(s).replaceAll("#");
        return cut(s, 200);
    }

    private static String cut(String s, int max) {
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    private static BufferedReader reader(InputStream in) {
        // Kaputte Bytes ersetzen statt werfen: Ein Log mit einer halben UTF-8-Folge soll nicht das ganze Bild kosten.
        return new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)));
    }

    /** Liest höchstens {@code max} Bytes, danach Ende (Schutz vor gzip-Bomben und Riesen-Logs). */
    private static final class LimitedStream extends java.io.FilterInputStream {
        private long left;

        LimitedStream(InputStream in, long max) {
            super(in);
            this.left = max;
        }

        @Override
        public int read() throws IOException {
            if (left <= 0) {
                return -1;
            }
            int b = super.read();
            if (b >= 0) {
                left--;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) {
                return -1;
            }
            int n = super.read(b, off, (int) Math.min(len, left));
            if (n > 0) {
                left -= n;
            }
            return n;
        }
    }
}
