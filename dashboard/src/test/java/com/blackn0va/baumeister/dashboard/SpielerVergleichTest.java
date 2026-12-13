package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Spielerbuch und Wochenbilanz 2026-12-13: Tagesstände, Wochenwerte, Ränge, Spielertyp, Vergleich. */
class SpielerVergleichTest {

    @TempDir
    Path dir;

    private static Map<String, Object> p(String uuid, String name, long spielzeit, long abgebaut, double km, long kills,
            long tode, long hergestellt) {
        Map<String, Object> m = new HashMap<>();
        m.put("uuid", uuid);
        m.put("name", name);
        m.put("spielzeit_s", spielzeit);
        m.put("abgebaut", abgebaut);
        m.put("strecke_km", km);
        m.put("mob_kills", kills);
        m.put("tode", tode);
        m.put("fortschritte", 10L);
        m.put("hergestellt", hergestellt);
        return m;
    }

    @Test
    void weeklyValuesComeFromTheDailySnapshotSevenDaysAgo() throws Exception {
        Path f = dir.resolve("stand.json");
        Spielerstand s = new Spielerstand(f);
        LocalDate heute = LocalDate.of(2026, 12, 13);
        assertTrue(s.braucht(heute.minusDays(7)));
        s.merke(heute.minusDays(14), List.of(p("a", "Alex", 1_000, 50, 1.0, 0, 0, 0)));
        s.merke(heute.minusDays(7), List.of(p("a", "Alex", 4_600, 100, 2.5, 3, 1, 0)));
        s.merke(heute.minusDays(7), List.of(p("a", "Alex", 999_999, 0, 0, 0, 0, 0))); // zweiter am selben Tag zählt nicht
        assertFalse(s.braucht(heute.minusDays(7)));
        Map<String, Object> cem = p("c", "Cem", 0, 0, 0, 0, 0, 0);
        cem.put("fortschritte", 0L);
        List<Map<String, Object>> jetzt = List.of(p("a", "Alex", 11_800, 400, 7.75, 10, 1, 0),
                p("b", "Bea", 1_800, 20, 0.3, 0, 0, 0), cem);
        Map<String, Object> z = new Spielerstand(f).zeitraum(heute, jetzt, 7); // übersteht Neustart
        assertEquals(true, z.get("vorhanden"));
        assertEquals("2026-12-06", z.get("seit"));
        assertEquals(true, z.get("vollständig"));
        List<?> l = (List<?>) z.get("spieler");
        assertEquals(2, l.size(), "wer nichts getan hat, fehlt");
        Map<?, ?> alex = (Map<?, ?>) l.get(0);
        assertEquals(7_200L, alex.get("spielzeit_s"));
        assertEquals(300L, alex.get("abgebaut"));
        assertEquals(5.3, alex.get("strecke_km"));
        assertEquals(false, alex.get("neu"));
        Map<?, ?> bea = (Map<?, ?>) l.get(1);
        assertEquals(true, bea.get("neu"), "neu in der Woche – zählt ab 0");
        assertEquals(1_800L, bea.get("spielzeit_s"));
        assertEquals(9_000L, ((Map<?, ?>) z.get("summe")).get("spielzeit_s"));
        assertEquals(3_600L, z.get("vorher_spielzeit_s"), "Woche davor: 4 600 − 1 000");
        Map<String, Object> eins = s.spieler(heute, jetzt.get(0), 7);
        assertEquals(7_200L, eins.get("spielzeit_s"));
        assertEquals(0L, s.spieler(heute, jetzt.get(2), 7).get("spielzeit_s"));
    }

    @Test
    void withoutOldSnapshotsWeeklyValuesSaySince() throws Exception {
        Spielerstand s = new Spielerstand(dir.resolve("stand.json"));
        LocalDate heute = LocalDate.of(2026, 12, 13);
        assertEquals(false, s.zeitraum(heute, List.of(), 7).get("vorhanden"));
        s.merke(heute, List.of(p("a", "Alex", 10, 0, 0, 0, 0, 0)));
        Map<String, Object> z = s.zeitraum(heute, List.of(), 7);
        assertEquals(false, z.get("vorhanden"), "nur der heutige Stand – noch keine Spanne");
        assertEquals("2026-12-13", z.get("seit"));
        s.merke(heute.minusDays(3), List.of(p("a", "Alex", 0, 0, 0, 0, 0, 0)));
        Map<String, Object> teil = s.zeitraum(heute, List.of(p("a", "Alex", 600, 0, 0, 0, 0, 0)), 7);
        assertEquals(true, teil.get("vorhanden"));
        assertEquals(false, teil.get("vollständig"), "erst seit 3 Tagen gezählt");
        assertNull(teil.get("vorher_spielzeit_s"));
        assertNull(s.spieler(LocalDate.of(2026, 12, 1), p("a", "Alex", 0, 0, 0, 0, 0, 0), 7));
    }

    @Test
    void keepsAtMost35DaysAndSurvivesABrokenFile() throws Exception {
        Path f = dir.resolve("stand.json");
        Spielerstand s = new Spielerstand(f);
        LocalDate t = LocalDate.of(2026, 1, 1);
        for (int i = 0; i < 40; i++) {
            s.merke(t.plusDays(i), List.of(p("a", "Alex", i, 0, 0, 0, 0, 0)));
        }
        assertEquals(Spielerstand.TAGE, s.size());
        Files.writeString(f, "{kaputt");
        Spielerstand neu = new Spielerstand(f);
        assertEquals(0, neu.size());
        assertTrue(Files.exists(dir.resolve("stand.json.kaputt")), "beiseitegelegt, nicht überschrieben");
    }

    @Test
    void ranksTypesAndLeaderboards() {
        List<Map<String, Object>> all = List.of(
                p("a", "Bergfrau", 36_000, 50_000, 10, 100, 5, 100),   // 5 000 Blöcke/h
                p("b", "Wanderer", 36_000, 2_000, 400, 100, 2, 100),   // 40 km/h
                p("c", "Mitte", 36_000, 3_000, 20, 120, 3, 120),
                p("d", "Neu", 600, 10, 0.1, 0, 0, 0));
        Map<String, Object> e = Spielerbuch.einordnung(all.get(0), all);
        assertEquals("Bergmann", ((Map<?, ?>) e.get("typ")).get("name"));
        assertEquals(Map.of("platz", 1L, "von", 4), ((Map<?, ?>) e.get("ränge")).get("abgebaut"));
        assertEquals(Map.of("platz", 1L, "von", 4), ((Map<?, ?>) e.get("ränge")).get("tode"), "meiste Tode = Platz 1");
        assertEquals(5_000.0, ((Map<?, ?>) e.get("je_stunde")).get("abgebaut"));
        assertEquals(300.0, ((Map<?, ?>) e.get("median_je_stunde")).get("abgebaut"), "Median ohne den Neuling");
        assertEquals(20.0, e.get("kills_je_tod"));
        assertEquals("Entdecker", ((Map<?, ?>) Spielerbuch.einordnung(all.get(1), all).get("typ")).get("name"));
        assertEquals("Allrounder", ((Map<?, ?>) Spielerbuch.einordnung(all.get(2), all).get("typ")).get("name"));
        assertEquals("Neuling", ((Map<?, ?>) Spielerbuch.einordnung(all.get(3), all).get("typ")).get("name"));
        assertEquals(-1.0, Spielerbuch.einordnung(all.get(3), all).get("kills_je_tod"), "ohne Tod kein Verhältnis");
        Map<String, Object> r = Spielerbuch.ranglisten(all, 2);
        List<?> strecke = (List<?>) r.get("strecke_km");
        assertEquals(2, strecke.size());
        assertEquals("Wanderer", ((Map<?, ?>) strecke.get(0)).get("name"));
        List<Map<String, Object>> v = Spielerbuch.vergleich(all.get(0), all.get(1));
        Map<String, Object> tode = v.stream().filter(x -> "tode".equals(x.get("schlüssel"))).findFirst().orElseThrow();
        assertEquals("b", tode.get("vorn"), "weniger Tode liegt vorn");
        Map<String, Object> zeit = v.stream().filter(x -> "spielzeit_s".equals(x.get("schlüssel"))).findFirst()
                .orElseThrow();
        assertEquals("gleich", zeit.get("vorn"));
    }

    @Test
    void comparingNeedsTwoValidDistinctPlayers() {
        Spielerbuch b = new Spielerbuch(dir, new TestClock(Instant.EPOCH));
        String u = "0123abcd-0000-0000-0000-000000000001";
        assertEquals(400, assertThrows(Dashboard.UserError.class, () -> b.vergleiche("../x", u)).status);
        assertEquals(400, assertThrows(Dashboard.UserError.class, () -> b.vergleiche(u, u)).status);
        assertEquals(404, assertThrows(Dashboard.UserError.class,
                () -> b.vergleiche(u, "0123abcd-0000-0000-0000-000000000002")).status);
    }

    @Test
    void weeklyBalanceRanksByThisWeekNotByAllTime() {
        long now = Instant.parse("2026-12-13T12:00:00Z").toEpochMilli();
        List<Map<String, Object>> buch = List.of(
                Map.of("uuid", "a", "name", "Veteran", "spielzeit_s", 900_000L, "zuletzt_ms", now - 3_600_000L),
                Map.of("uuid", "b", "name", "Neuling", "spielzeit_s", 20_000L, "zuletzt_ms", now - 600_000L));
        Map<String, Object> woche = Map.of("vorhanden", true, "seit", "2026-12-06", "vollständig", true,
                "summe", Map.of("spielzeit_s", 21_000L), "vorher_spielzeit_s", 4_000L, "spieler", List.of(
                        Map.of("uuid", "b", "name", "Neuling", "spielzeit_s", 20_000L, "abgebaut", 300L),
                        Map.of("uuid", "a", "name", "Veteran", "spielzeit_s", 1_000L, "abgebaut", 0L)));
        Map<String, Object> w = Wochenbilanz.build(now, ZoneOffset.UTC, List.of(), buch, List.of(), List.of(), woche);
        List<?> aktiv = (List<?>) w.get("aktive_spieler");
        assertEquals("Neuling", ((Map<?, ?>) aktiv.get(0)).get("name"), "diese Woche vorn, nicht für immer");
        assertEquals(20_000L, ((Map<?, ?>) aktiv.get(0)).get("woche_s"));
        Map<?, ?> wo = (Map<?, ?>) w.get("woche");
        assertEquals(4_000L, wo.get("vorher_spielzeit_s"));
        Map<?, ?> rl = (Map<?, ?>) wo.get("ranglisten");
        assertEquals(1, ((List<?>) rl.get("abgebaut")).size(), "0 abgebaut steht nicht in der Rangliste");
        assertTrue(Wochenbilanz.markdown(w, ZoneOffset.UTC).contains("1. Neuling – 5 h 33 min"));
        Map<String, Object> ohne = Wochenbilanz.build(now, ZoneOffset.UTC, List.of(), buch, List.of(), List.of());
        assertEquals(false, ((Map<?, ?>) ohne.get("woche")).get("vorhanden"));
    }
}
