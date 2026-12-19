package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Anschluss in der Stadtwelt (2026-12-19). Gleiche Fälle und Zahlen wie CityNeighbourTest im Plugin – die Vorschau im
 * Dashboard muss genauso entscheiden wie der Bau, sonst zeigt sie „schließt an Ingolstadt an“ und das Plugin baut in
 * der Wildnis (oder umgekehrt).
 */
class StadtAnschlussTest {

    private static final StadtAnschluss.Stadt INGOLSTADT = new StadtAnschluss.Stadt("Ingolstadt", "stadtwelt", 4000,
            0, 1500, 48.7665, 11.4258, false, 0, 0, 0);

    private static StadtAnschluss.Stadt stadt(String ort, String welt, long x, long z, long r) {
        return new StadtAnschluss.Stadt(ort, welt, x, z, r, 48.7665, 11.4258, false, 0, 0, 0);
    }

    @Test
    void theAreaFromTheWishIsRecognisedAsPartOfTheCityNextToIt() {
        Map<String, Object> v = StadtAnschluss.vorschau(List.of(INGOLSTADT), 5402, 387, 1000);
        assertEquals(true, v.get("gefunden"));
        assertEquals("Ingolstadt", v.get("ort"));
        assertEquals(0L, v.get("lücke_m"));
        assertEquals("Ost", v.get("richtung"));
        // Erdposition der Flächenmitte in der Projektion von Ingolstadt (387 m südlich, 1402 m östlich der Mitte).
        assertEquals(48.763, v.get("lat"));
        assertEquals(11.44491, v.get("lon"));
        assertEquals(1L, v.get("städte"));
    }

    @Test
    void gapIsMeasuredBetweenTheEdgesAndEndsAtFiveKilometres() {
        assertEquals(1500, StadtAnschluss.lücke(INGOLSTADT, 8000, 0, 1000));
        assertEquals(2743, StadtAnschluss.lücke(INGOLSTADT, 8000, 4000, 1000));
        assertTrue(StadtAnschluss.finde(List.of(INGOLSTADT), 11_500, 0, 1000).isPresent(), "Lücke 5000");
        assertTrue(StadtAnschluss.finde(List.of(INGOLSTADT), 11_502, 0, 1000).isEmpty(), "Lücke 5002");
        Map<String, Object> v = StadtAnschluss.vorschau(List.of(INGOLSTADT), 11_502, 0, 1000);
        assertEquals(false, v.get("gefunden"));
        assertNull(v.get("ort"));
    }

    @Test
    void otherWorldsDoNotCountAndTheClosestEdgeWins() {
        StadtAnschluss.Stadt elsewhere = stadt("Erdwelt-Ingolstadt", "world", 5402, 387, 3000);
        StadtAnschluss.Stadt ulm = stadt("Ulm", "stadtwelt", 12_000, 0, 2000);
        assertEquals("Ingolstadt", StadtAnschluss.finde(List.of(elsewhere, ulm, INGOLSTADT), 5402, 387, 1000)
                .orElseThrow().getKey().ort());
        assertEquals("Ulm", StadtAnschluss.finde(List.of(ulm, INGOLSTADT), 10_900, 0, 1000).orElseThrow().getKey()
                .ort());
        assertTrue(StadtAnschluss.finde(List.of(elsewhere), 5402, 387, 1000).isEmpty());
    }

    @Test
    void anEarlierExtensionCountsWithItsSquare() {
        StadtAnschluss.Stadt east = new StadtAnschluss.Stadt("Ingolstadt Anschluss Ost", "stadtwelt", 4000, 0, 1000,
                48.7665, 11.4258, true, 2402, 387, 1000);
        assertEquals(598, StadtAnschluss.lücke(east, 8500, 387, 500));
        assertEquals(2500, StadtAnschluss.lücke(INGOLSTADT, 8500, 387, 500));
        Map<String, Object> v = StadtAnschluss.vorschau(List.of(INGOLSTADT, east), 8500, 387, 500);
        assertEquals("Ingolstadt Anschluss Ost", v.get("ort"));
        // Richtung von der Mitte der Bezugsstadt (Basis), wie im Namen, den das Plugin vergibt.
        assertEquals("Ost", v.get("richtung"));
    }

    @Test
    void citiesComeFromThePluginsStatusFileAndBrokenEntriesAreSkipped(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("plugins/Baumeister"));
        Files.writeString(dir.resolve(BaumeisterLink.FILE), "{\"zeit_ms\":1,\"stadt\":{\"läuft\":false,\"städte\":["
                + "{\"ort\":\"Ingolstadt\",\"welt\":\"stadtwelt\",\"x\":4000,\"z\":0,\"radius\":1500,"
                + "\"lat\":48.7665,\"lon\":11.4258},"
                + "{\"ort\":\"Ingolstadt Anschluss Ost\",\"welt\":\"stadtwelt\",\"x\":4000,\"z\":0,\"radius\":1000,"
                + "\"lat\":48.7665,\"lon\":11.4258,\"anschluss\":{\"x\":2402,\"z\":387,\"halb\":1000}},"
                + "{\"ort\":\"ohne Mitte\",\"welt\":\"stadtwelt\",\"x\":0,\"z\":0,\"radius\":500},"
                + "{\"ort\":\"Bruch\",\"welt\":\"stadtwelt\",\"x\":0.5,\"z\":0,\"radius\":500,\"lat\":1,\"lon\":1},"
                + "{\"ort\":\"Pol\",\"welt\":\"stadtwelt\",\"x\":0,\"z\":0,\"radius\":500,\"lat\":91,\"lon\":1},"
                + "{\"ort\":\"kaputter Anschluss\",\"welt\":\"stadtwelt\",\"x\":0,\"z\":0,\"radius\":500,"
                + "\"lat\":1,\"lon\":1,\"anschluss\":{\"x\":1,\"z\":2}},"
                + "\"kein Objekt\"]}}");
        BaumeisterLink link = new BaumeisterLink(dir, Clock.systemUTC(), c -> "");
        List<StadtAnschluss.Stadt> st = StadtAnschluss.städte(link.status());
        assertEquals(List.of("Ingolstadt", "Ingolstadt Anschluss Ost"), st.stream().map(StadtAnschluss.Stadt::ort)
                .toList());
        assertTrue(st.get(1).anschluss());
        assertEquals(2402, st.get(1).ax());
        // Plugin ohne Städteliste (älter als 2026-12-19) oder keine Statusdatei: keine Städte, kein Anschluss.
        assertEquals(List.of(), StadtAnschluss.städte(Map.of("vorhanden", false)));
        Map<String, Object> ohneListe = new HashMap<>();
        ohneListe.put("stadt", Map.of("läuft", false));
        assertEquals(List.of(), StadtAnschluss.städte(ohneListe));
    }

    @Test
    void directionsFollowMinecraftWhereNorthIsMinusZ() {
        assertEquals("Nord", StadtAnschluss.richtung(0, -1000));
        assertEquals("Süd", StadtAnschluss.richtung(0, 1000));
        assertEquals("West", StadtAnschluss.richtung(-1000, 0));
        assertEquals("Nordost", StadtAnschluss.richtung(700, -700));
        assertEquals("Südwest", StadtAnschluss.richtung(-700, 700));
        assertEquals("Mitte", StadtAnschluss.richtung(0, 0));
    }
}
