package com.blackn0va.baumeister;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CityGrowthTest {

    private static final String W = "stadtwelt";
    private static final int SIDE = 2048;

    private static CityResume.State city(String name, int x, int z, int radius, CityStages.Extension e) {
        return new CityResume.State(name, 48.8282, 11.4607, radius, 12_000_000L, W, x, -61, z, 0, 9, false, null,
                "Admin", 0, e);
    }

    /** Anschluss als Quadrat um (tx, tz) im Rahmen der Stadt ref. */
    private static CityResume.State tile(CityResume.State ref, String name, int tx, int tz) {
        return city(name, ref.x(), ref.z(), SIDE / 2, new CityStages.Extension(tx - ref.x(), tz - ref.z(), SIDE / 2));
    }

    @Test
    void firstTileTouchesTheCityAndIsNotInsideIt() {
        // Hepberg wie auf dev01: Basis 12/40, Radius 1810.
        CityResume.State hepberg = city("85120 Hepberg", 12, 40, 1810, null);
        Optional<CityGrowth.Tile> t = CityGrowth.next(List.of(hepberg), W, SIDE, Map.of(), 29_000_000);
        assertTrue(t.isPresent());
        assertEquals(0, t.get().x() % SIDE);
        assertEquals(0, t.get().z() % SIDE);
        assertFalse(CityGrowth.covered(CityGrowth.index(List.of(hepberg), W, SIDE), t.get(), SIDE));
        // Kachel 0/0 liegt mit allen Ecken (±1023, höchstens 1 410 von der Mitte) im Kreis – gewählt wird deshalb eine
        // Nachbarkachel, die die Stadt berührt (Lücke 0).
        assertTrue(CityGrowth.covered(CityGrowth.index(List.of(hepberg), W, SIDE), new CityGrowth.Tile(0, 0), SIDE));
        assertEquals(0, CityNeighbour.find(List.of(hepberg), W, t.get().x(), t.get().z(), SIDE / 2).orElseThrow().gap());
    }

    @Test
    void cityGrowsRingByRingWithoutGapsOrRepeats() {
        // Simuliert: jede gewählte Kachel wird als Anschluss gebaut. 24 Kacheln = der erste volle Ring (5 × 5 − Mitte)
        // muss vor jeder Kachel des zweiten Rings stehen, und keine Kachel kommt zweimal.
        CityResume.State root = city("Ort", 0, 0, 900, null);  // passt ganz in Kachel 0/0
        List<CityResume.State> all = new ArrayList<>(List.of(root));
        List<String> order = new ArrayList<>();
        for (int n = 0; n < 24; n++) {
            CityGrowth.Tile t = CityGrowth.next(all, W, SIDE, Map.of(), 29_000_000).orElseThrow();
            assertFalse(order.contains(t.key()), "doppelt: " + t.key());
            order.add(t.key());
            all.add(tile(root, "Ort Anschluss " + n, t.x(), t.z()));
        }
        // Kachel 0/0 selbst (Kreis 900 deckt die Ecken ±1023 nicht) kommt zuerst, dann die 8 Nachbarn, dann Ring 2.
        assertEquals("0,0", order.get(0));
        for (int n = 1; n <= 8; n++) {
            String[] p = order.get(n).split(",");
            assertTrue(Math.abs(Integer.parseInt(p[0])) <= SIDE && Math.abs(Integer.parseInt(p[1])) <= SIDE,
                    "erst der innere Ring: " + order.get(n));
        }
        assertTrue(CityGrowth.covered(CityGrowth.index(all, W, SIDE), new CityGrowth.Tile(0, 0), SIDE));
    }

    @Test
    void failedTilesAreSkippedAfterTwoTriesAndTheBorderStopsIt() {
        CityResume.State root = city("Ort", 0, 0, 900, null);
        Map<String, Integer> tries = new HashMap<>();
        tries.put("0,0", CityGrowth.MAX_TRIES);
        CityGrowth.Tile t = CityGrowth.next(List.of(root), W, SIDE, tries, 29_000_000).orElseThrow();
        assertFalse(t.key().equals("0,0"), "übersprungene Kachel kommt nicht wieder");
        // Weltrand 1024: Nur Kachel 0/0 passt ganz hinein – ist sie übersprungen, ist nichts mehr frei.
        assertTrue(CityGrowth.next(List.of(root), W, SIDE, tries, 1024).isEmpty());
        assertEquals("0,0", CityGrowth.next(List.of(root), W, SIDE, Map.of(), 1024).orElseThrow().key());
    }

    @Test
    void otherWorldsAndAnEmptyListGiveNothing() {
        assertTrue(CityGrowth.next(List.of(), W, SIDE, Map.of(), 29_000_000).isEmpty());
        CityResume.State elsewhere = new CityResume.State("X", 48.0, 11.0, 900, 12_000_000L, "world", 0, 64, 0, 0, 9,
                false, null, "Admin", 0, null);
        assertTrue(CityGrowth.next(List.of(elsewhere), W, SIDE, Map.of(), 29_000_000).isEmpty());
    }
}
