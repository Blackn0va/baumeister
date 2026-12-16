package com.blackn0va.baumeister.dashboard;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Aufrufprotokoll und Schreibbremse des MCP-Servers (Ausbau 2026-12-16).
 *
 * Warum: Mit über hundert Werkzeugen ruft ein Agent viel auf, oft in Schleifen. Vorher stand davon nur eine Zeile je
 * Aufruf im Dienst-Log und bei schreibenden Werkzeugen ein Ereignis – welcher Zugang was wie oft aufrief, wie lange es
 * dauerte und was scheiterte, sah man im Dashboard nicht. Und ein Agent, der sich verrennt, konnte ungebremst hundert
 * Konsolenbefehle oder Chatnachrichten je Minute schicken.
 *
 * - Protokoll: die letzten {@link #KEEP} Aufrufe (Zeit, Zugang, Werkzeug, Stufe, Dauer, Ergebnis, kurzer Fehlertext)
 *   und Zähler je Werkzeug seit dem Start. Argumente werden bewusst NICHT gespeichert – darin stehen Notizen,
 *   Konsolenbefehle, manchmal Geheimnisse. Nur im Speicher: Nach einem Neustart beginnt es leer.
 * - Bremse: höchstens {@link #SCHREIBEN_JE_MINUTE} Aufrufe schreibender Werkzeuge (Stufe verwalten/voll) je Zugang in
 *   gleitenden 60 s. Lesen bremst sie nicht (Netzprüfungen haben ihre eigene Bremse in {@link Netzwerk}). Wer die
 *   Grenze anhebt, gibt einem entgleisten Agenten mehr Schaden je Minute.
 *
 * Threads: alles synchronized (HTTP-Threads). Fehler: keine.
 */
final class McpProtokoll {

    static final int KEEP = 300;
    static final int SCHREIBEN_JE_MINUTE = 30;
    private static final long FENSTER_MS = 60_000;

    private final Clock clock;
    private final ArrayDeque<Map<String, Object>> aufrufe = new ArrayDeque<>();
    private final Map<String, ArrayDeque<Long>> schreiben = new HashMap<>();
    /** Werkzeug → [Aufrufe, Fehler, Summe ms]. */
    private final Map<String, long[]> zähler = new TreeMap<>();
    private final long seit;

    McpProtokoll(Clock clock) {
        this.clock = clock;
        this.seit = clock.millis();
    }

    /** Darf dieser Zugang jetzt schreiben? Zählt den Aufruf mit, wenn ja. */
    synchronized boolean schreibenErlaubt(String zugang) {
        long now = clock.millis();
        ArrayDeque<Long> d = schreiben.computeIfAbsent(zugang, k -> new ArrayDeque<>());
        while (!d.isEmpty() && now - d.peekFirst() >= FENSTER_MS) {
            d.removeFirst();
        }
        if (d.size() >= SCHREIBEN_JE_MINUTE) {
            return false;
        }
        d.addLast(now);
        return true;
    }

    /** Sekunden, bis der Zugang wieder schreiben darf (für die Fehlermeldung). */
    synchronized long wartenS(String zugang) {
        ArrayDeque<Long> d = schreiben.get(zugang);
        if (d == null || d.isEmpty()) {
            return 0;
        }
        return Math.max(1, (FENSTER_MS - (clock.millis() - d.peekFirst()) + 999) / 1000);
    }

    synchronized void merke(String zugang, String werkzeug, String stufe, long ms, boolean ok, String fehler) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("zeit_ms", clock.millis());
        e.put("zugang", zugang);
        e.put("werkzeug", werkzeug);
        e.put("stufe", stufe);
        e.put("ms", ms);
        e.put("ok", ok);
        if (!ok) {
            String f = fehler == null ? "" : fehler.replaceAll("[\\r\\n\\t]+", " ");
            e.put("fehler", f.length() > 160 ? f.substring(0, 160) + "…" : f);
        }
        aufrufe.addLast(e);
        while (aufrufe.size() > KEEP) {
            aufrufe.removeFirst();
        }
        long[] z = zähler.computeIfAbsent(werkzeug, k -> new long[3]);
        z[0]++;
        z[1] += ok ? 0 : 1;
        z[2] += ms;
    }

    /** Neueste zuerst, höchstens {@code max}; {@code zugang} leer oder null = alle. */
    synchronized List<Map<String, Object>> letzte(int max, String zugang) {
        List<Map<String, Object>> out = new ArrayList<>();
        var it = aufrufe.descendingIterator();
        while (it.hasNext() && out.size() < max) {
            Map<String, Object> e = it.next();
            if (zugang == null || zugang.isBlank() || zugang.equals(e.get("zugang"))) {
                out.add(new LinkedHashMap<>(e));
            }
        }
        return out;
    }

    /** Je Werkzeug Aufrufe, Fehler und mittlere Dauer seit dem Start, häufigste zuerst. */
    synchronized Map<String, Object> statistik() {
        List<Map<String, Object>> je = new ArrayList<>();
        long summe = 0;
        long fehler = 0;
        for (Map.Entry<String, long[]> z : zähler.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("werkzeug", z.getKey());
            m.put("aufrufe", z.getValue()[0]);
            m.put("fehler", z.getValue()[1]);
            m.put("mittel_ms", z.getValue()[2] / Math.max(1, z.getValue()[0]));
            je.add(m);
            summe += z.getValue()[0];
            fehler += z.getValue()[1];
        }
        je.sort((a, b) -> Long.compare((Long) b.get("aufrufe"), (Long) a.get("aufrufe")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("seit_ms", seit);
        out.put("aufrufe", summe);
        out.put("fehler", fehler);
        out.put("schreiben_je_minute", SCHREIBEN_JE_MINUTE);
        out.put("je_werkzeug", je);
        return out;
    }
}
