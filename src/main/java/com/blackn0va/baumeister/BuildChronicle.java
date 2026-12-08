package com.blackn0va.baumeister;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.bukkit.Location;

/**
 * Bauchronik für das Server-Dashboard (2026-12-08): die letzten Aufträge mit Ergebnis, Ort und wer den Plan gerechnet
 * hat (lokales Modell, Claude, Rechenknoten, ohne KI).
 *
 * Vorher sah man im Dashboard nur den gerade laufenden Bau; was eine Stunde vorher gebaut oder abgesagt wurde und ob
 * dabei Claude Geld gekostet hat, stand nur im Server-Log. Nur im Speicher (DashboardStatus schreibt sie in die
 * Statusdatei), nach einem Neustart leer – das Baubuch (BuildLedger) bleibt die dauerhafte Quelle.
 *
 * Threads: Hauptthread schreibt, DashboardStatus liest im Hauptthread; synchronized trotzdem (billig, sicher).
 */
final class BuildChronicle {

    static final int KEEP = 30;
    private static final Deque<Map<String, Object>> RING = new ArrayDeque<>();

    private BuildChronicle() {
    }

    /**
     * @param result gebaut, abgebrochen, verworfen, abgesagt
     * @param source wer den Plan rechnete: lokal, claude, knoten:&lt;name&gt;, ohne KI; leer = unbekannt
     */
    static void add(long when, String owner, String order, String result, long blocks, Location at, String source) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("zeit_ms", when);
        m.put("besitzer", owner == null ? "-" : owner);
        String o = order == null ? "" : order.strip();
        m.put("auftrag", o.length() > 160 ? o.substring(0, 160) + "…" : o);
        m.put("ergebnis", result);
        m.put("blöcke", blocks);
        if (at != null && at.getWorld() != null) {
            m.put("welt", at.getWorld().getName());
            m.put("x", at.getBlockX());
            m.put("y", at.getBlockY());
            m.put("z", at.getBlockZ());
        }
        m.put("rechner", source == null ? "" : source);
        synchronized (RING) {
            RING.addFirst(m);
            while (RING.size() > KEEP) {
                RING.removeLast();
            }
        }
    }

    /** Neueste zuerst. */
    static List<Map<String, Object>> list() {
        synchronized (RING) {
            return new ArrayList<>(RING);
        }
    }

    /** Wer hat gerechnet? Aus LlmClient.Reply.computedBy: leer = eigene App/llama-server, „claude“, sonst Knotenname. */
    static String source(String computedBy) {
        if (computedBy == null || computedBy.isEmpty()) {
            return "lokal";
        }
        return ClaudeRoute.COMPUTED_BY.equals(computedBy) ? "claude" : "knoten:" + computedBy;
    }

    /** Für Tests. */
    static void clear() {
        synchronized (RING) {
            RING.clear();
        }
    }
}
