package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Alarmverlauf (2026-12-13, Ausbau „Automatik und Alarme“): jedes Eintreten und jede Erholung eines Alarms mit Zeit,
 * Schlüssel, lesbarem Namen und Text – auch über Neustarts des Dashboards hinweg.
 *
 * Warum: Vorher standen Alarme nur im Live-Feed (500 Ereignisse im Speicher, nach einem Neustart weg) und als Liste der
 * gerade aktiven. „Wie oft war die Platte diese Woche voll, und wie lange?“ oder „seit wann steht dieser Alarm?“ ließ
 * sich nicht beantworten; ein Alarm, der nachts kam und ging, war morgens unsichtbar.
 *
 * Datei alarmverlauf.json im Zustandsordner (höchstens {@link #MAX} Einträge, atomar ersetzt). Ohne Datei (Tests) nur
 * im Speicher. Threads: synchronized. Fehler: Lesefehler = leer beginnen (kaputte Datei beiseite), Schreibfehler
 * schluckt add() nicht – der Aufrufer (Automatik) protokolliert sie.
 */
final class Alarmverlauf {

    static final int MAX = 300;

    private final Path file;
    private final ArrayDeque<Map<String, Object>> einträge = new ArrayDeque<>();

    Alarmverlauf(Path file) throws IOException {
        this.file = file;
        if (file == null || !Files.exists(file)) {
            return;
        }
        try {
            if (KiLink.plain(Json.parse(Files.readString(file, StandardCharsets.UTF_8), 4)) instanceof List<?> l) {
                for (Object o : l) {
                    if (o instanceof Map<?, ?> m && m.get("zeit_ms") instanceof Number && m.get("schlüssel") instanceof String
                            && m.get("an") instanceof Boolean) {
                        Map<String, Object> e = new LinkedHashMap<>();
                        m.forEach((k, v) -> e.put(String.valueOf(k), v));
                        einträge.addLast(e);
                    }
                }
            }
        } catch (Json.JsonException e) {
            Files.move(file, file.resolveSibling(file.getFileName() + ".kaputt"), StandardCopyOption.REPLACE_EXISTING);
            einträge.clear();
        }
    }

    synchronized void add(long zeitMs, String schlüssel, boolean an, String text) throws IOException {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("zeit_ms", zeitMs);
        e.put("schlüssel", schlüssel);
        e.put("name", Ampel.alarmName(schlüssel));
        e.put("an", an);
        e.put("text", text == null ? "" : text.length() > 300 ? text.substring(0, 300) : text);
        einträge.addLast(e);
        while (einträge.size() > MAX) {
            einträge.removeFirst();
        }
        if (file != null) {
            Path tmp = file.resolveSibling(file.getFileName() + ".neu");
            Files.writeString(tmp, Json.write(new ArrayList<>(einträge)), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
    }

    /**
     * Neueste zuerst. Erholungen tragen „dauer_s“ (seit dem passenden Eintreten), noch offene Alarme „offen_s“ bis
     * {@code now}. Ein Eintreten ohne spätere Erholung, das nicht mehr aktiv ist (Dashboard neu gestartet, Alarm
     * verschwand still), bekommt weder noch – keine erfundene Dauer.
     */
    synchronized List<Map<String, Object>> list(long now, java.util.Collection<String> aktiv, int max) {
        Map<String, Long> offen = new HashMap<>();
        List<Map<String, Object>> chronologisch = new ArrayList<>();
        for (Map<String, Object> e : einträge) {
            Map<String, Object> c = new LinkedHashMap<>(e);
            String k = (String) e.get("schlüssel");
            long t = ((Number) e.get("zeit_ms")).longValue();
            if (Boolean.TRUE.equals(e.get("an"))) {
                offen.put(k, t);
            } else if (offen.containsKey(k)) {
                c.put("dauer_s", Math.max(0, (t - offen.remove(k)) / 1000));
            }
            chronologisch.add(c);
        }
        for (Map<String, Object> c : chronologisch) {
            String k = (String) c.get("schlüssel");
            if (Boolean.TRUE.equals(c.get("an")) && aktiv.contains(k) && offen.containsKey(k)
                    && offen.get(k) == ((Number) c.get("zeit_ms")).longValue()) {
                c.put("offen_s", Math.max(0, (now - offen.get(k)) / 1000));
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = chronologisch.size() - 1; i >= 0 && out.size() < max; i--) {
            out.add(chronologisch.get(i));
        }
        return out;
    }

    /**
     * Je lesbarem Alarmnamen in den letzten {@code tage} Tagen: wie oft eingetreten und wie lange insgesamt (nur
     * abgeschlossene), häufigste zuerst. Rein auf dem Verlauf, testbar.
     */
    synchronized List<Map<String, Object>> statistik(long now, int tage) {
        long ab = now - tage * 86_400_000L;
        Map<String, long[]> je = new TreeMap<>();
        for (Map<String, Object> e : list(now, List.of(), MAX)) {
            if (((Number) e.get("zeit_ms")).longValue() < ab) {
                continue;
            }
            long[] s = je.computeIfAbsent((String) e.get("name"), k -> new long[2]);
            if (Boolean.TRUE.equals(e.get("an"))) {
                s[0]++;
            } else if (e.get("dauer_s") instanceof Number d) {
                s[1] += d.longValue();
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        je.forEach((name, s) -> {
            if (s[0] > 0) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", name);
                m.put("anzahl", s[0]);
                m.put("dauer_s", s[1]);
                out.add(m);
            }
        });
        out.sort((a, b) -> Long.compare((Long) b.get("anzahl"), (Long) a.get("anzahl")));
        return out;
    }
}
