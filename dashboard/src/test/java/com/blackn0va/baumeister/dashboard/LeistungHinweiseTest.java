package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Leistung 2026-12-13: Hinweise mit Handlungsvorschlag und Auswertung des Stundenverlaufs. */
class LeistungHinweiseTest {

    private static Map<String, Object> status(double tps, double mspt, double p95, long hänger, double heapMb,
            List<Object> hotspots, List<Object> welten) {
        Map<String, Object> tick = new HashMap<>();
        tick.put("ticks", 1200);
        tick.put("tps", tps);
        tick.put("mspt", mspt);
        tick.put("mspt_p95", p95);
        tick.put("lücken_1000", hänger);
        tick.put("gc_ms", 100);
        Map<String, Object> akt = new HashMap<>();
        akt.put("tick", tick);
        akt.put("heap", Map.of("belegt_mb", heapMb, "max_mb", 8192));
        akt.put("hotspots", hotspots);
        akt.put("welten", welten);
        Map<String, Object> s = new HashMap<>();
        s.put("vorhanden", true);
        s.put("veraltet", false);
        s.put("aktuell", akt);
        s.put("auswertung", Leistung.auswertung(List.of()));
        return s;
    }

    private static Map<String, Object> hotspot(String art, int anzahl) {
        return Map.of("welt", "world", "cx", 12, "cz", -4, "anzahl", anzahl, "art", art, "art_anzahl", anzahl - 20);
    }

    private static List<String> titel(List<Map<String, Object>> h) {
        return h.stream().map(x -> (String) x.get("titel")).toList();
    }

    @Test
    void allFineSaysNothingToDo() {
        List<Map<String, Object>> h = Leistung.hinweise(status(20, 8, 15, 0, 3000, List.of(),
                List.of(Map.of("name", "world", "chunks", 400, "spieler", 1))));
        assertEquals(List.of("Alles rund"), titel(h));
        assertEquals("gut", h.get(0).get("stufe"));
    }

    @Test
    void lagWithItemHotspotOffersToClearThatChunk() {
        List<Map<String, Object>> h = Leistung.hinweise(status(15.2, 62, 90, 0, 3000,
                List.of(hotspot("item", 900)), List.of()));
        Map<String, Object> first = h.get(0);
        assertEquals("schlecht", first.get("stufe"));
        assertEquals("Server kommt nicht hinterher", first.get("titel"));
        assertTrue(((String) first.get("text")).contains("900 Objekte in world, Chunk 12 / -4, meist item"));
        Map<?, ?> a = (Map<?, ?>) first.get("aktion");
        assertEquals("gegenstände", a.get("art"));
        assertEquals(12, a.get("cx"));
        assertFalse(titel(h).contains("Viele Objekte an einer Stelle"), "nicht doppelt");
        assertFalse(titel(h).contains("Einzelne lange Ticks"), "bei Dauer-Lag kein Spitzen-Hinweis");
    }

    @Test
    void villagerFarmIsShownOnTheMapNotDeleted() {
        List<Map<String, Object>> h = Leistung.hinweise(status(19.9, 20, 30, 0, 3000,
                List.of(hotspot("villager", 300)), List.of()));
        assertEquals("Viele Objekte an einer Stelle", h.get(0).get("titel"));
        assertEquals("warn", h.get(0).get("stufe"));
        assertEquals("karte", ((Map<?, ?>) h.get(0).get("aktion")).get("art"), "Dorfbewohner löscht niemand per Klick");
    }

    @Test
    void spikesFreezesHeapAndChunksEachGetTheirOwnAdvice() {
        List<Map<String, Object>> h = Leistung.hinweise(status(19.8, 20, 75, 2, 7800, List.of(),
                List.of(Map.of("name", "world", "chunks", 2500, "spieler", 2))));
        List<String> t = titel(h);
        assertTrue(t.contains("Einzelne lange Ticks"), t.toString());
        assertTrue(t.contains("2 Hänger über 1 s"), t.toString());
        assertTrue(t.contains("Heap fast voll"), t.toString());
        assertTrue(t.contains("Viele Chunks je Spieler"), t.toString());
        Map<?, ?> chunks = h.stream().filter(x -> "Viele Chunks je Spieler".equals(x.get("titel"))).findFirst()
                .orElseThrow();
        assertEquals("eigenschaften", ((Map<?, ?>) chunks.get("aktion")).get("seite"));
    }

    @Test
    void staleFileAndMissingFileAreExplained() {
        Map<String, Object> s = status(20, 5, 5, 0, 100, List.of(), List.of());
        s.put("veraltet", true);
        s.put("alter_s", 95L);
        List<Map<String, Object>> h = Leistung.hinweise(s);
        assertEquals(1, h.size());
        assertTrue(((String) h.get(0).get("text")).contains("Seit 95 s"));
        assertEquals("Keine Leistungsdaten", Leistung.hinweise(Map.of("vorhanden", false)).get(0).get("titel"));
    }

    @Test
    void hourlyEvaluationFindsPeakMinimumHeapGrowthAndRisingLoad() {
        List<List<Double>> v = new ArrayList<>();
        // 60 min, alle 5 s: MSPT 10, die letzten 10 min 30; Heap wächst 1 MB je Minute; eine Spitze von 180 ms.
        for (int i = 0; i < 720; i++) {
            double t = i * 5000.0;
            double mspt = i >= 600 ? 30 : 10;
            v.add(List.of(t, i == 300 ? 16.0 : 20.0, mspt, i == 300 ? 180.0 : mspt + 2, 2000 + t / 60_000.0, 900.0,
                    300.0, 60.0));
        }
        Map<String, Object> a = Leistung.auswertung(v);
        assertEquals(60L, a.get("minuten"));
        assertEquals(180.0, a.get("mspt_spitze"));
        assertEquals(1_500_000L, a.get("spitze_ms"));
        assertEquals(16.0, a.get("tps_min"));
        assertEquals(60L, a.get("heap_mb_je_h"));
        assertEquals(30.0, a.get("mspt_letzte_10min"));
        assertEquals(10.0, a.get("mspt_davor"));
        Map<String, Object> s = status(19.9, 30, 40, 0, 3000, List.of(), List.of());
        s.put("auswertung", a);
        assertTrue(titel(Leistung.hinweise(s)).contains("Rechenzeit steigt"));
        Map<String, Object> leer = Leistung.auswertung(List.of());
        assertEquals(-1.0, leer.get("mspt_mittel"));
        assertEquals(0L, leer.get("heap_mb_je_h"), "keine Steigung aus nichts");
    }
}
