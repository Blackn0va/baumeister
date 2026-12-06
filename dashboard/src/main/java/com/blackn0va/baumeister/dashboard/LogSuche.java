package com.blackn0va.baumeister.dashboard;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * Suche in den Server-Logs (logs/latest.log und die gepackten Vortage *.log.gz), ohne Groß/Klein, als Text – bewusst
 * kein regulärer Ausdruck: Ein Muster von einer KI könnte katastrophal zurückspringen (ReDoS) und den Dienst hängen.
 * Höchstens {@link #MAX_HITS} Treffer und {@link #MAX_FILES} Dateien, neueste zuerst.
 *
 * Threads: zustandslos. Fehler: unlesbare Einzeldateien werden übersprungen.
 */
final class LogSuche {

    static final int MAX_HITS = 200;
    static final int MAX_FILES = 60;

    private LogSuche() {
    }

    static Map<String, Object> search(Path logs, String text, int days) throws Dashboard.UserError {
        String q = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
        if (q.length() < 3 || q.length() > 200) {
            throw new Dashboard.UserError(400, "Suchtext mit 3 bis 200 Zeichen.");
        }
        int d = Math.max(0, Math.min(90, days));
        long cutoff = System.currentTimeMillis() - d * 86_400_000L;
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(logs)) {
            for (Path p : ds) {
                String n = p.getFileName().toString();
                if (n.equals("latest.log") || (n.endsWith(".log.gz") && d > 0
                        && Files.getLastModifiedTime(p).toMillis() >= cutoff)) {
                    files.add(p);
                }
            }
        } catch (IOException e) {
            throw new Dashboard.UserError(502, "Log-Ordner nicht lesbar.");
        }
        files.sort(Comparator.comparing((Path p) -> {
            try {
                return Files.getLastModifiedTime(p).toMillis();
            } catch (IOException e) {
                return 0L;
            }
        }).reversed());
        List<Object> hits = new ArrayList<>();
        int scanned = 0;
        for (Path f : files.subList(0, Math.min(MAX_FILES, files.size()))) {
            scanned++;
            try (InputStream raw = Files.newInputStream(f);
                    InputStream in = f.getFileName().toString().endsWith(".gz") ? new GZIPInputStream(raw) : raw;
                    BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                int no = 0;
                while ((line = r.readLine()) != null && hits.size() < MAX_HITS) {
                    no++;
                    if (line.toLowerCase(Locale.ROOT).contains(q)) {
                        hits.add(List.of(f.getFileName().toString(), no, line.length() > 400
                                ? line.substring(0, 400) + "…" : line));
                    }
                }
            } catch (IOException e) {
                continue; // kaputte oder gerade rotierte Datei
            }
            if (hits.size() >= MAX_HITS) {
                break;
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("treffer", hits);
        m.put("dateien", scanned);
        m.put("abgeschnitten", hits.size() >= MAX_HITS);
        return m;
    }
}
