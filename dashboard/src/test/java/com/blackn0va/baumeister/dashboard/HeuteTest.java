package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Übersicht 2026-12-13: Trend gegenüber gestern und Vorwoche, Ampeln mit den Schwellen der Automatik. */
class HeuteTest {

    @TempDir
    Path dir;

    private static final long MIN = 60_000L;

    /** Füllt [from, from + minuten) mit einem Punkt je Minute. */
    private static void fill(Metriken m, long from, int minuten, double spieler, double tps) {
        for (int i = 0; i < minuten; i++) {
            m.record(new Metriken.Point(from + i * MIN, 20, 40, spieler, tps));
        }
    }

    @Test
    void comparesTheSameClockWindowOfYesterdayAndLastWeek() throws Exception {
        Metriken m = new Metriken(dir.resolve("m.txt"));
        long heute = Instant.parse("2026-12-13T00:00:00Z").toEpochMilli();
        long jetzt = heute + 10 * 60 * MIN; // 10:00
        fill(m, heute - 7 * 86_400_000L, 24 * 60, 1, 20);   // Vorwoche: den ganzen Tag 1 Spieler
        fill(m, heute - 86_400_000L, 24 * 60, 4, 18);        // gestern: den ganzen Tag 4 Spieler
        fill(m, heute, 10 * 60 + 1, 2, 19.5);                // heute bis 10:00: 2 Spieler
        Map<String, Object> v = m.vergleich(jetzt, ZoneOffset.UTC);
        Map<?, ?> h = (Map<?, ?>) v.get("heute");
        Map<?, ?> g = (Map<?, ?>) v.get("gestern");
        Map<?, ?> w = (Map<?, ?>) v.get("vorwoche");
        // Nur bis 10:00 gezählt – der Rest von gestern zählt nicht, sonst sähe jeder Vormittag wie ein Einbruch aus.
        assertEquals(601, g.get("gemessen_min"));
        assertEquals(601, w.get("gemessen_min"));
        assertEquals(20.0, h.get("spielerstunden"));
        assertEquals(40.1, g.get("spielerstunden"));
        assertEquals(100.0, h.get("antwort_prozent"));
        Map<?, ?> trend = (Map<?, ?>) ((Map<?, ?>) v.get("trend")).get("spielerstunden");
        Map<?, ?> zuGestern = (Map<?, ?>) trend.get("gestern");
        Map<?, ?> zurVorwoche = (Map<?, ?>) trend.get("vorwoche");
        assertEquals("runter", zuGestern.get("richtung"));
        assertEquals(-20.1, zuGestern.get("differenz"));
        assertEquals("hoch", zurVorwoche.get("richtung"));
        assertEquals(100.0, zurVorwoche.get("prozent"));
        Map<?, ?> tps = (Map<?, ?>) ((Map<?, ?>) ((Map<?, ?>) v.get("trend")).get("tps_mittel")).get("gestern");
        assertEquals("hoch", tps.get("richtung"));
    }

    @Test
    void noTrendFromGapsAndNoArrowForRoundingNoise() throws Exception {
        Metriken m = new Metriken(dir.resolve("m.txt"));
        long heute = Instant.parse("2026-12-13T00:00:00Z").toEpochMilli();
        fill(m, heute, 120, 3, 20);
        fill(m, heute - 86_400_000L, 10, 3, 20); // gestern nur 10 Minuten gemessen
        Map<String, Object> v = m.vergleich(heute + 119 * MIN, ZoneOffset.UTC);
        Map<?, ?> t = (Map<?, ?>) ((Map<?, ?>) v.get("trend")).get("spielerstunden");
        assertNull(t.get("gestern"), "kein Trend aus einem Fenster mit 10 Messminuten");
        assertNull(t.get("vorwoche"), "Vorwoche gar nicht gemessen");
        Map<String, Object> a = Map.of("gemessen_min", 100, "x", 20.0);
        Map<String, Object> b = Map.of("gemessen_min", 100, "x", 19.9);
        assertEquals("gleich", Metriken.trend(a, b, "x").get("richtung"), "0,5 % ist Rauschen");
        assertNull(Metriken.trend(Map.of("gemessen_min", 100, "x", -1), b, "x"), "fehlender Wert");
        assertNull(Metriken.trend(a, Map.of("gemessen_min", 100, "x", 0.0), "x").get("prozent"), "kein % von 0");
    }

    @Test
    void comparisonWindowsFollowDaylightSavingTime() throws Exception {
        Metriken m = new Metriken(dir.resolve("m.txt"));
        ZoneId berlin = ZoneId.of("Europe/Berlin");
        // 2026-03-29 hat in Berlin 23 Stunden. „Gestern bis zur selben Uhrzeit“ muss trotzdem 08:00 Ortszeit enden.
        long jetzt = Instant.parse("2026-03-30T06:00:00Z").toEpochMilli(); // 08:00 MESZ
        long gesternMitternacht = Instant.parse("2026-03-28T23:00:00Z").toEpochMilli(); // 29.03. 00:00 MEZ
        fill(m, gesternMitternacht, 26 * 60, 1, 20);
        Map<?, ?> g = (Map<?, ?>) m.vergleich(jetzt, berlin).get("gestern");
        // 00:00 MEZ bis 08:00 MESZ sind sieben echte Stunden (die Stunde 2–3 Uhr fehlt).
        assertEquals(7 * 60 + 1, g.get("gemessen_min"));
    }

    @Test
    void heatmapShowsExactlyOneWeekEvenWithEightDaysStored() throws Exception {
        Metriken m = new Metriken(dir.resolve("m.txt"));
        long montag = Instant.parse("2026-12-07T20:00:00Z").toEpochMilli();
        fill(m, montag, 60, 1, 20);
        fill(m, montag + 7 * 86_400_000L, 60, 3, 20); // eine Woche später, gleiche Zelle
        Map<String, Object> h = m.heatmap(ZoneOffset.UTC);
        List<?> cells = (List<?>) h.get("zellen");
        assertEquals(1, cells.size());
        assertEquals(List.of(1, 20, 60L, 60L, 3.0, 3L, 20.0), cells.get(0), "nur die jüngere Woche zählt");
        assertEquals(60, h.get("minuten"));
    }

    // ---------------------------------------------------------------- Ampeln

    private static Map<String, Object> rechner(long ramFreiProzent, long platteFreiProzent) {
        return Map.of("cpu_prozent", 12.0, "ram_gesamt", 100L, "ram_verfügbar", ramFreiProzent,
                "platten", List.of(Map.of("pfad", "/", "gesamt", 100L, "frei", platteFreiProzent)));
    }

    private static Map<String, Object> leistung(double tps, double mspt) {
        return Map.of("veraltet", false, "aktuell", Map.of("tick", Map.of("ticks", 1200, "tps", tps, "mspt", mspt)));
    }

    private static String stufe(List<Map<String, Object>> s, String id) {
        return s.stream().filter(x -> id.equals(x.get("id"))).findFirst().orElseThrow().get("stufe").toString();
    }

    @Test
    void allGreenWhenEverythingIsFine() {
        List<Map<String, Object>> s = Ampel.bewerten(rechner(60, 50), Map.of("erreichbar", true, "online", 3L),
                leistung(20, 8), List.of(), Map.of("ok", true), Map.of());
        for (Map<String, Object> x : s) {
            assertEquals("gut", x.get("stufe"), x.toString());
        }
        assertEquals("gut", Ampel.gesamt(s).get("stufe"));
        assertEquals("Alles im grünen Bereich", Ampel.gesamt(s).get("text"));
    }

    @Test
    void thresholdsFollowTheAutomatikSettings() {
        Map<String, Object> grenzen = Map.of("ram_über", 80L, "platte_über", 70L, "tps_unter", 18L);
        // RAM 75 % (warn ab 70), Platte 72 % (über der Grenze), TPS 17 (unter der Grenze).
        List<Map<String, Object>> s = Ampel.bewerten(rechner(25, 28), Map.of("erreichbar", true, "online", 1L),
                leistung(17, 30), List.of(), Map.of(), grenzen);
        assertEquals("warn", stufe(s, "rechner"));
        assertEquals("schlecht", stufe(s, "platte"));
        assertEquals("schlecht", stufe(s, "takt"));
        assertEquals("grau", stufe(s, "aussen"), "nicht geprüft zählt nicht");
        Map<String, Object> g = Ampel.gesamt(s);
        assertEquals("schlecht", g.get("stufe"));
        assertEquals("2 Bereiche brauchen Aufmerksamkeit", g.get("text"));
    }

    @Test
    void staleOrMissingDataIsGreyNotRed() {
        Map<String, Object> alt = Map.of("veraltet", true, "aktuell", Map.of("tick", Map.of("ticks", 1, "tps", 3.0)));
        List<Map<String, Object>> s = Ampel.bewerten(Map.of(), Map.of(), alt, null, null, Map.of());
        assertEquals("grau", stufe(s, "takt"), "veraltete Plugin-Datei ist kein Lag");
        assertEquals("grau", stufe(s, "rechner"));
        assertEquals("grau", stufe(s, "minecraft"));
        assertEquals("gut", stufe(s, "alarme"));
        // Ohne Plugin: TPS über RCON zählt.
        List<Map<String, Object>> r = Ampel.bewerten(Map.of(), Map.of("erreichbar", true, "tps", List.of(18.5)),
                Map.of(), List.of(), Map.of(), Map.of());
        assertEquals("warn", stufe(r, "takt"));
        assertEquals("grau", Ampel.gesamt(List.of(Map.of("stufe", "grau"))).get("stufe"));
    }

    @Test
    void alarmsAndServerDownAreRedWithReadableNames() {
        List<Map<String, Object>> s = Ampel.bewerten(rechner(60, 50), Map.of("erreichbar", false), Map.of(),
                List.of("platte:/srv", "dienst:minecraft.service", "grief:Alex"), Map.of("ok", false,
                        "grund", "Router gibt keine öffentliche Adresse"), Map.of());
        assertEquals("schlecht", stufe(s, "minecraft"));
        Map<String, Object> al = s.stream().filter(x -> "alarme".equals(x.get("id"))).findFirst().orElseThrow();
        assertEquals("schlecht", al.get("stufe"));
        assertEquals("3 aktiv: Platte /srv, Dienst minecraft …", al.get("text"));
        assertEquals("warn", stufe(s, "aussen"));
        assertEquals("Grief-Verdacht Alex", Ampel.alarmName("grief:Alex"));
        assertEquals("Ziel „Shop“", Ampel.alarmName("ziel:Shop"));
        assertEquals("Claude-Budget", Ampel.alarmName("claude:budget"));
        assertEquals("unbekannt:x", Ampel.alarmName("unbekannt:x"));
        assertTrue(s.stream().allMatch(x -> x.get("seite") instanceof String), "jede Ampel führt zu einer Seite");
    }
}
