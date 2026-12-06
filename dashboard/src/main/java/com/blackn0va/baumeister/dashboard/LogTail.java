package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Liest logs/latest.log des Minecraft-Servers stückweise für die Live-Konsole der Seite.
 *
 * Die Seite fragt mit dem Versatz der letzten Antwort nach; geliefert werden nur ganze Zeilen (bis zum letzten
 * Zeilenumbruch), damit kein UTF-8-Zeichen mitten durchgeschnitten wird. Ist die Datei kürzer als der Versatz, hat
 * Paper sie beim Start neu angelegt – dann beginnt die Antwort mit den letzten Zeilen der neuen Datei.
 * Je Abfrage höchstens {@link #MAX_CHUNK} Byte: Nach einer langen Pause bekommt die Seite die jüngsten Zeilen, nicht
 * die ganze Datei (latest.log hatte am 2026-12-06 1,3 MB).
 *
 * Threads: zustandslos. Fehler: IOException nach außen nur, wenn die Datei da, aber nicht lesbar ist.
 */
final class LogTail {

    static final int MAX_CHUNK = 128 * 1024;
    static final int MAX_LINES = 400;

    record Chunk(long offset, List<String> lines, boolean reset) {
    }

    private LogTail() {
    }

    /** {@code from} &lt; 0: die letzten Zeilen. Sonst ab diesem Versatz. */
    static Chunk read(Path file, long from) throws IOException {
        if (!Files.exists(file)) {
            return new Chunk(0, List.of(), true);
        }
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            long size = raf.length();
            boolean reset = from < 0 || from > size;
            long start = reset ? Math.max(0, size - MAX_CHUNK) : Math.max(from, size - MAX_CHUNK);
            if (!reset && start > from) {
                reset = true; // Lücke: Die Seite soll neu beginnen, statt Zeilen zu verschweigen.
            }
            int length = (int) (size - start);
            byte[] buf = new byte[length];
            raf.seek(start);
            raf.readFully(buf);
            int begin = 0;
            if (start > 0 && (reset || start != from)) {
                // Mitten in einer Zeile begonnen: bis hinter den ersten Umbruch springen.
                while (begin < buf.length && buf[begin] != '\n') {
                    begin++;
                }
                begin = Math.min(buf.length, begin + 1);
            }
            int end = buf.length;
            while (end > begin && buf[end - 1] != '\n') {
                end--;
            }
            String text = new String(buf, begin, end - begin, StandardCharsets.UTF_8);
            List<String> lines = new ArrayList<>();
            for (String line : text.split("\n", -1)) {
                if (!line.isEmpty()) {
                    lines.add(line.endsWith("\r") ? line.substring(0, line.length() - 1) : line);
                }
            }
            if (lines.size() > MAX_LINES) {
                lines = new ArrayList<>(lines.subList(lines.size() - MAX_LINES, lines.size()));
            }
            return new Chunk(start + end, lines, reset);
        }
    }
}
