package com.blackn0va.baumeister;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.blackn0va.baumeister.osm.CityModel;
import com.blackn0va.baumeister.osm.OsmImport;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * Anschluss in der Stadtwelt (2026-12-19): Welche gebaute Stadt schließt an eine gewählte Fläche an, und wo liegt die
 * Fläche auf der Erde? Die Zahlen sind die aus dem Wunsch (Mitte x 5402 · z 387, Radius 1000) – dieselben stehen im
 * StadtAnschlussTest des Dashboards, damit Vorschau und Plugin gleich entscheiden.
 */
class CityNeighbourTest {

    /** Ingolstadt mit eigener Mitte bei x 4000 z 0, Radius 1500. */
    private static final CityResume.State INGOLSTADT = city("Ingolstadt", "stadtwelt", 4000, 0, 1500, null);

    private static CityResume.State city(String name, String world, int x, int z, int radius,
            CityStages.Extension e) {
        return new CityResume.State(name, 48.7665, 11.4258, radius, 12_000_000L, world, x, -61, z, 0, 9, false, null,
                "Admin", 0, e);
    }

    @Test
    void theAreaFromTheWishIsRecognisedAsPartOfTheCityNextToIt() {
        // Quadrat x 4402 … 6402: 402 Blöcke östlich der Mitte, also im Kreis von Ingolstadt – Lücke 0.
        CityNeighbour.Match m = CityNeighbour.find(List.of(INGOLSTADT), "stadtwelt", 5402, 387, 1000).orElseThrow();
        assertEquals("Ingolstadt", m.city().place());
        assertEquals(0, m.gap());
    }

    @Test
    void gapIsMeasuredBetweenTheEdgesAndEndsAtFiveKilometres() {
        // Fläche ab x 7000: 3000 von der Mitte, Kreis 1500 → 1500 Lücke.
        assertEquals(1500, CityNeighbour.gap(INGOLSTADT, 8000, 0, 1000));
        // Schräg: Ecke (7000, 3000) der Fläche liegt hypot(3000, 3000) = 4243 von der Mitte → 2743.
        assertEquals(2743, CityNeighbour.gap(INGOLSTADT, 8000, 4000, 1000));
        assertTrue(CityNeighbour.find(List.of(INGOLSTADT), "stadtwelt", 11_500, 0, 1000).isPresent(), "Lücke 5000");
        assertTrue(CityNeighbour.find(List.of(INGOLSTADT), "stadtwelt", 11_502, 0, 1000).isEmpty(), "Lücke 5002");
    }

    @Test
    void otherWorldsDoNotCountAndTheClosestEdgeWins() {
        CityResume.State elsewhere = city("Erdwelt-Ingolstadt", "world", 5402, 387, 3000, null);
        CityResume.State ulm = city("Ulm", "stadtwelt", 12_000, 0, 2000, null);
        // Ulm: Rand bei 10 000, Fläche endet bei 6402 → Lücke 3598; Ingolstadt überlappt → 0.
        CityNeighbour.Match m = CityNeighbour.find(List.of(elsewhere, ulm, INGOLSTADT), "stadtwelt", 5402, 387, 1000)
                .orElseThrow();
        assertEquals("Ingolstadt", m.city().place());
        // Weiter östlich: Ulm näher (Lücke 0) als Ingolstadt (Lücke 4400).
        assertEquals("Ulm", CityNeighbour.find(List.of(ulm, INGOLSTADT), "stadtwelt", 10_900, 0, 1000).orElseThrow()
                .city().place());
        assertTrue(CityNeighbour.find(List.of(elsewhere), "stadtwelt", 5402, 387, 1000).isEmpty());
    }

    @Test
    void anEarlierExtensionCountsWithItsSquareNotWithTheCircleOfItsCity() {
        // Anschluss um x 6402 z 387 (Versatz 2402/387 zur Mitte von Ingolstadt), halbe Seite 1000 → Quadrat bis x 7402.
        CityResume.State east = city("Ingolstadt Anschluss Ost", "stadtwelt", 4000, 0, 1000,
                new CityStages.Extension(2402, 387, 1000));
        // Neue Fläche um x 8500, halbe Seite 500: zum Anschluss 8000 − 7402 = 598, zum Kreis 8000 − 5500 = 2500.
        assertEquals(598, CityNeighbour.gap(east, 8500, 387, 500));
        assertEquals(2500, CityNeighbour.gap(INGOLSTADT, 8500, 387, 500));
        CityNeighbour.Match m = CityNeighbour.find(List.of(INGOLSTADT, east), "stadtwelt", 8500, 387, 500).orElseThrow();
        assertEquals("Ingolstadt Anschluss Ost", m.city().place());
        // Rahmen bleibt der von Ingolstadt: gleiche Mitte, gleiche Basis.
        assertEquals(4000, m.city().x());
        assertEquals(48.7665, m.city().lat());
    }

    @Test
    void aSpotNextToTheCityLiesExactlyWhereTheCitysOwnProjectionPutsIt() {
        // Gegenprobe zur Umkehrung: Was geo() für eine Stelle liefert, muss der Import derselben Stadt (gleiche Mitte,
        // gleiche Projektion) wieder genau auf diese Stelle setzen – sonst stünden Häuser an der Naht versetzt.
        int[][] spots = {{5402, 387}, {4000, 0}, {-1000, 4999}, {9000, -5000}, {4001, -1}};
        for (int[] s : spots) {
            double[] g = CityNeighbour.geo(INGOLSTADT, s[0], s[1]);
            CityModel.P p = OsmImport.around(INGOLSTADT.lat(), INGOLSTADT.lon()).project(g[0], g[1]);
            assertEquals(s[0] - INGOLSTADT.x(), p.x(), "x bei " + s[0] + "/" + s[1]);
            assertEquals(s[1] - INGOLSTADT.z(), p.z(), "z bei " + s[0] + "/" + s[1]);
        }
        double[] east = CityNeighbour.geo(INGOLSTADT, 5402, 387);
        assertTrue(east[0] < INGOLSTADT.lat(), "z positiv = Süden");
        assertTrue(east[1] > INGOLSTADT.lon(), "x positiv = Osten");
    }

    @Test
    void blocksAreMetresOnTheEarthWithinTheImportsAccuracy() {
        // Maßstab: 1 Block = 1 m. Der Import rechnet mit festen Gradlängen (110 540 m je Breitengrad); bei 49° N ist
        // ein Breitengrad rund 111 200 m lang, Nord-Süd ist eine Stadt also um etwa 0,6 % gestaucht. Mehr als 1 % darf
        // es nirgends sein – und der Anschluss muss genau diesen Maßstab der Bezugsstadt übernehmen, nicht einen eigenen.
        double[] a = CityNeighbour.geo(INGOLSTADT, 4000, 0);
        for (int[] d : new int[][] {{3000, 0}, {0, 4000}, {-3000, -4000}}) {
            double[] b = CityNeighbour.geo(INGOLSTADT, 4000 + d[0], d[1]);
            double blocks = Math.hypot(d[0], d[1]);
            double metres = haversine(a, b);
            assertTrue(Math.abs(metres / blocks - 1) < 0.01, blocks + " Blöcke = " + Math.round(metres) + " m");
        }
    }

    private static double haversine(double[] a, double[] b) {
        double p1 = Math.toRadians(a[0]);
        double p2 = Math.toRadians(b[0]);
        double dp = p2 - p1;
        double dl = Math.toRadians(b[1] - a[1]);
        double h = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * 6_371_008.8 * Math.asin(Math.sqrt(h));
    }

    @Test
    void nameTellsTheCityAndTheDirectionAndNeverReplacesAnEntry() {
        assertEquals("Ingolstadt Anschluss Ost", CityNeighbour.name(INGOLSTADT, 1402, 387, List.of("Ingolstadt")));
        // Schon vergeben (auch in anderer Schreibweise): Zahl dahinter.
        assertEquals("Ingolstadt Anschluss Ost 2", CityNeighbour.name(INGOLSTADT, 1402, 387,
                List.of("Ingolstadt", "ingolstadt  anschluss ost")));
        // Anschluss an einen Anschluss: Grundname bleibt „Ingolstadt“, Richtung von der Mitte von Ingolstadt.
        CityResume.State east = city("Ingolstadt Anschluss Ost", "stadtwelt", 4000, 0, 1000,
                new CityStages.Extension(2402, 387, 1000));
        assertEquals("Ingolstadt Anschluss Nordost", CityNeighbour.name(east, 3000, -3100, List.of()));
    }

    @Test
    void directionsFollowMinecraftWhereNorthIsMinusZ() {
        Map<String, int[]> want = Map.of("Ost", new int[] {1000, 0}, "Nord", new int[] {0, -1000}, "Süd",
                new int[] {0, 1000}, "West", new int[] {-1000, 0}, "Nordost", new int[] {700, -700}, "Südwest",
                new int[] {-700, 700}, "Mitte", new int[] {0, 0});
        want.forEach((name, d) -> assertEquals(name, CityNeighbour.direction(d[0], d[1])));
    }

    @Test
    void dashboardGetsTheNewestCitiesWithTheirArea() {
        List<CityResume.State> all = new ArrayList<>();
        for (int i = 0; i < CityService.DASHBOARD_CITIES + 5; i++) {
            all.add(city("Ort " + i, "stadtwelt", i * 10, 0, 500, null));
        }
        all.add(city("Ingolstadt Anschluss Ost", "stadtwelt", 4000, 0, 1000, new CityStages.Extension(2402, 387, 1000)));
        List<Map<String, Object>> out = CityService.builtForDashboard(all);
        assertEquals(CityService.DASHBOARD_CITIES, out.size());
        assertEquals("Ort 6", out.getFirst().get("ort"), "die ältesten fallen heraus");
        Map<String, Object> last = out.getLast();
        assertEquals("stadtwelt", last.get("welt"));
        assertEquals(4000, last.get("x"));
        assertEquals(48.7665, last.get("lat"));
        assertEquals(Map.of("x", 2402, "z", 387, "halb", 1000), last.get("anschluss"));
        assertTrue(!out.getFirst().containsKey("anschluss"));
    }
}
