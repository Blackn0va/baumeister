package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Anmeldeprotokoll (2026-12-08): wer hat sich wann, von wo und womit angemeldet – und was ist gescheitert.
 *
 * Vorher stand das nur im Journal („anmeldung_fehlgeschlagen“), das niemand liest. Jetzt sieht man unter Konto die
 * letzten 300 Versuche (ASVS V7.1.3/V7.2.1: Authentifizierungsereignisse protokollieren, ohne Geheimnisse). Gespeichert
 * wird Zeit, Adresse, Art (passwort, schlüssel, gerät, bestätigung) und Ergebnis – nie ein Passwort, nie ein Zeichen.
 *
 * Datei anmeldungen.txt im Zustandsordner (eine Zeile je Versuch, nach jedem Eintrag atomar ersetzt; 300 Zeilen,
 * ~20 KB). Ein Schreibfehler hält die Anmeldung nicht auf (fail-open fürs Protokoll, nicht für den Zugang).
 *
 * Threads: synchronized. Fehler: Schreibfehler nur ins Log.
 */
final class Anmeldungen {

    static final int KEEP = 300;
    private static final Logger LOG = Logger.getLogger("dashboard");

    record Eintrag(long time, String address, String method, boolean ok, String reason) {
    }

    private final Path file;
    private final Clock clock;
    private final Deque<Eintrag> ring = new ArrayDeque<>();

    Anmeldungen(Path file, Clock clock) {
        this.file = file;
        this.clock = clock;
        if (file != null && Files.exists(file)) {
            try {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    String[] f = line.split("\t", 5);
                    if (f.length == 5) {
                        ring.addLast(new Eintrag(Long.parseLong(f[0]), f[1], f[2], f[3].equals("ok"), f[4]));
                    }
                }
            } catch (IOException | NumberFormatException e) {
                LOG.warning("dashboard | anmeldeprotokoll_unlesbar | grund=" + e.getMessage());
            }
            while (ring.size() > KEEP) {
                ring.removeFirst();
            }
        }
    }

    synchronized void add(String address, String method, boolean ok, String reason) {
        ring.addLast(new Eintrag(clock.millis(), clean(address), clean(method), ok, clean(reason)));
        while (ring.size() > KEEP) {
            ring.removeFirst();
        }
        if (file == null) {
            return;
        }
        StringBuilder b = new StringBuilder();
        for (Eintrag e : ring) {
            b.append(e.time()).append('\t').append(e.address()).append('\t').append(e.method()).append('\t')
                    .append(e.ok() ? "ok" : "fehler").append('\t').append(e.reason()).append('\n');
        }
        try {
            Path tmp = file.resolveSibling(file.getFileName() + ".neu");
            Files.writeString(tmp, b, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOG.warning("dashboard | anmeldeprotokoll_schreibfehler | grund=" + e.getMessage());
        }
    }

    /** Neueste zuerst; dazu die Zahl der Fehlversuche in den letzten 24 h. */
    synchronized Map<String, Object> recent(int max) {
        List<Object> list = new ArrayList<>();
        long day = clock.millis() - 86_400_000L;
        int fails = 0;
        var it = ring.descendingIterator();
        while (it.hasNext()) {
            Eintrag e = it.next();
            if (!e.ok() && e.time() >= day) {
                fails++;
            }
            if (list.size() < max) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("zeit_ms", e.time());
                m.put("adresse", e.address());
                m.put("art", e.method());
                m.put("ok", e.ok());
                m.put("grund", e.reason());
                list.add(m);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("einträge", list);
        out.put("fehlversuche_24h", fails);
        return out;
    }

    /** Tabulator und Zeilenumbruch würden die Datei zerlegen; Länge begrenzt. */
    private static String clean(String s) {
        String t = s == null ? "-" : s.replaceAll("[\\t\\r\\n]", " ");
        return t.length() > 80 ? t.substring(0, 80) : t;
    }
}
