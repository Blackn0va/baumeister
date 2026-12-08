package com.blackn0va.baumeister;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class BlockLogReportTest {

    @Test
    void summarizesPerPlayerAndSortsByChanges() {
        List<BlockLogReport.Count> counts = List.of(
                new BlockLogReport.Count("Alex", "co_block", 0, 120, 1000),
                new BlockLogReport.Count("Alex", "co_block", 1, 30, 1500),
                new BlockLogReport.Count("Alex", "co_container", 0, 64, 1400),
                new BlockLogReport.Count("Bea", "co_block", 0, 500, 900),
                new BlockLogReport.Count("Bea", "co_block", 2, 7, 950),
                new BlockLogReport.Count("Bea", "co_container", 1, 3, 800),
                new BlockLogReport.Count("Bea", "co_block", 9, 99, 2000));  // unbekannte Aktion: zählt nur für zuletzt
        List<BlockLogReport.Place> places = List.of(
                new BlockLogReport.Place("Bea", "world", -3, 2, 400),
                new BlockLogReport.Place("Alex", "world", 0, 0, 100),
                new BlockLogReport.Place("Niemand", "world", 1, 1, 50));
        List<Map<String, Object>> s = BlockLogReport.summarize(counts, places);
        assertEquals(2, s.size());
        assertEquals("Bea", s.get(0).get("name"));
        assertEquals(500L, s.get(0).get("abgebaut"));
        assertEquals(7L, s.get(0).get("benutzt"));
        assertEquals(3L, s.get(0).get("hineingelegt"));
        assertEquals(2_000_000L, s.get(0).get("zuletzt_ms"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> orte = (List<Map<String, Object>>) s.get(0).get("orte");
        assertEquals(-3 * 32 + 16, orte.get(0).get("x"));
        assertEquals(2 * 32 + 16, orte.get(0).get("z"));
        assertEquals(64L, s.get(1).get("genommen"));
        assertEquals(1_500_000L, s.get(1).get("zuletzt_ms"));
    }

    @Test
    void placesAreCappedPerPlayer() {
        List<BlockLogReport.Count> counts = List.of(new BlockLogReport.Count("Alex", "co_block", 0, 1, 1));
        List<BlockLogReport.Place> places = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            places.add(new BlockLogReport.Place("Alex", "world", i, 0, 100 - i));
        }
        @SuppressWarnings("unchecked")
        List<Object> orte = (List<Object>) BlockLogReport.summarize(counts, places).get(0).get("orte");
        assertEquals(BlockLogReport.PLACES_PER_PLAYER, orte.size());
    }

    @Test
    void chatLinesShowTopPlayersOrTheError() {
        Map<String, Object> ok = new LinkedHashMap<>();
        ok.put("stunden", 24);
        ok.put("dauer_ms", 481L);
        ok.put("spieler", BlockLogReport.summarize(List.of(new BlockLogReport.Count("Alex", "co_block", 0, 1234, 1)),
                List.of(new BlockLogReport.Place("Alex", "world", 1, 2, 9))));
        List<String> lines = BlockLogReport.chatLines(ok);
        assertEquals(2, lines.size());
        assertTrue(lines.get(1).startsWith("Alex: 1.234 abgebaut"), lines.get(1));
        assertTrue(lines.get(1).contains("world 48 / 80"), lines.get(1));
        Map<String, Object> bad = Map.of("fehler", "SQLException: busy");
        assertEquals(List.of("Auswertung fehlgeschlagen: SQLException: busy"), BlockLogReport.chatLines(bad));
    }
}
