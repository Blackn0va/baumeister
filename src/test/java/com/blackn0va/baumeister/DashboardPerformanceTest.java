package com.blackn0va.baumeister;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class DashboardPerformanceTest {

    private static List<DashboardPerformance.Hit> hits(String world, int cx, int cz, String type, int n) {
        List<DashboardPerformance.Hit> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(new DashboardPerformance.Hit(world, cx, cz, type));
        }
        return out;
    }

    @Test
    void ranksChunksByObjectCountWithDominantType() {
        List<DashboardPerformance.Hit> all = new ArrayList<>();
        all.addAll(hits("world", 3, -2, "item", 40));
        all.addAll(hits("world", 3, -2, "cow", 5));
        all.addAll(hits("world", 0, 0, "cow", 20));
        all.addAll(hits("stadtwelt", -7, 9, "villager", 30));
        Map<String, Object> r = DashboardPerformance.rank(all, 2, 2);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> spots = (List<Map<String, Object>>) r.get("hotspots");
        assertEquals(2, spots.size());
        assertEquals("world", spots.get(0).get("welt"));
        assertEquals(3, spots.get(0).get("cx"));
        assertEquals(-2, spots.get(0).get("cz"));
        assertEquals(45, spots.get(0).get("anzahl"));
        assertEquals("item", spots.get(0).get("art"));
        assertEquals(40, spots.get(0).get("art_anzahl"));
        assertEquals("stadtwelt", spots.get(1).get("welt"));
        assertEquals(List.of(List.of("item", 40), List.of("villager", 30)), r.get("typen"));
        assertEquals(95, r.get("objekte_gesamt"));
    }

    @Test
    void equalCountsAreOrderedStably() {
        List<DashboardPerformance.Hit> all = new ArrayList<>();
        all.addAll(hits("world", 5, 0, "cow", 3));
        all.addAll(hits("world", 1, 0, "cow", 3));
        Map<String, Object> r = DashboardPerformance.rank(all, 5, 5);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> spots = (List<Map<String, Object>>) r.get("hotspots");
        assertEquals(1, spots.get(0).get("cx"));
        assertEquals(5, spots.get(1).get("cx"));
    }

    @Test
    void emptyServerHasEmptyLists() {
        Map<String, Object> r = DashboardPerformance.rank(List.of(), 5, 5);
        assertEquals(List.of(), r.get("hotspots"));
        assertEquals(List.of(), r.get("typen"));
        assertEquals(0, r.get("objekte_gesamt"));
    }

    @Test
    void pingIsGradedAndUnknownStaysMinusOne() {
        assertEquals("gut", DashboardPerformance.ping("Alex", "world", 35).get("stufe"));
        assertEquals("mittel", DashboardPerformance.ping("Alex", "world", 150).get("stufe"));
        assertEquals("schlecht", DashboardPerformance.ping("Alex", "world", 420).get("stufe"));
        Map<String, Object> u = DashboardPerformance.ping("Alex", "world", -5);
        assertEquals("unbekannt", u.get("stufe"));
        assertEquals(-1, u.get("ping_ms"));
    }

    @Test
    void tickPartRoundsAndKeepsUnknownCpuAsMinusOne() {
        TickMonitor.Stats s = new TickMonitor.Stats(1200, 19.987, 50.1234, 55.5, 210.0, 2, 0, -1, -1, -1, 0, 0);
        Map<String, Object> t = DashboardPerformance.tick(s, new long[] {3, 42});
        assertEquals(19.99, t.get("tps"));
        assertEquals(-1.0, t.get("mspt"));
        assertEquals(210.0, t.get("abstand_max"));
        assertEquals(2, t.get("lücken_100"));
        assertEquals(42L, t.get("gc_ms"));
    }
}
