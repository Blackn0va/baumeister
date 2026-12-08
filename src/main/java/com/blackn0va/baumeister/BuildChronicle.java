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
 * dabei Claude Geld gekostet hat, stand nur im Server-Log. Seit dem zweiten Tag (2026-12-08 23:22) übersteht sie
 * Neustarts: dashboard-chronik.json im Plugin-Ordner (load beim Start, save bei Änderung) – direkt nach dem ersten
 * Neustart war sie leer, obwohl kurz vorher drei große Bauten gelaufen waren.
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

    /** Aus dashboard-chronik.json (Hauptthread beim Start). Kaputte Datei: leer anfangen, nicht abbrechen. */
    static void load(java.nio.file.Path file) {
        if (!java.nio.file.Files.exists(file)) {
            return;
        }
        try {
            com.google.gson.JsonArray a = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(file,
                    java.nio.charset.StandardCharsets.UTF_8)).getAsJsonArray();
            List<Map<String, Object>> loaded = new ArrayList<>();
            for (com.google.gson.JsonElement el : a) {
                com.google.gson.JsonObject o = el.getAsJsonObject();
                Map<String, Object> m = new LinkedHashMap<>();
                for (String k : o.keySet()) {
                    com.google.gson.JsonElement v = o.get(k);
                    // Zahlen als long zurück: Gson liest sonst 1.79E12 als Double, und die Seite zeigte Exponenten.
                    m.put(k, v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber() ? (Object) v.getAsLong()
                            : v.isJsonPrimitive() ? v.getAsString() : null);
                }
                loaded.add(m);
            }
            synchronized (RING) {
                RING.clear();
                loaded.stream().limit(KEEP).forEach(RING::addLast);
            }
        } catch (java.io.IOException | RuntimeException e) {
            java.util.logging.Logger.getLogger("Baumeister").warning(() -> "chronik | unlesbar | grund="
                    + e.getMessage() + " – beginnt leer");
        }
    }

    /** In dashboard-chronik.json (asynchron vom Aufrufer). */
    static String json() {
        return new com.google.gson.GsonBuilder().disableHtmlEscaping().create().toJson(list());
    }

    /** Für Tests. */
    static void clear() {
        synchronized (RING) {
            RING.clear();
        }
    }
}
