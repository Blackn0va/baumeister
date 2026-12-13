package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Grief-Wache 2026-12-13: Einschätzung je Spieler mit Gründen und Vorschlag, Verlauf der Auswertungen. */
class SchutzBewertungTest {

    @TempDir
    Path dir;

    private static Map<String, Object> spieler(String name, long ab, long ge, long kiste) {
        return Map.of("name", name, "abgebaut", ab, "gesetzt", ge, "genommen", kiste, "orte", List.of());
    }

    @Test
    void ratesPlayersAgainstTheGriefLimitPerHour() {
        Map<String, Object> report = Map.of("stunden", 24L, "zeit_ms", 1L, "spieler", List.of(
                spieler("Bergmann", 3000, 2900, 0),     // 125/h, baut auch – unauffällig
                spieler("Kalle", 14_400, 40, 0),        // 600/h ≥ 500 – verdächtig
                spieler("Mira", 900, 10, 250),          // wenig je Stunde, aber nur Abbau und Kisten – beobachten
                spieler("Admin", 50_000, 100, 0)));     // Op – vertraut
        Map<String, Object> b = Schutz.bewerten(report, 500, Set.of("admin"));
        List<?> l = (List<?>) b.get("spieler");
        List<String> reihenfolge = l.stream().map(x -> (String) ((Map<?, ?>) x).get("name")).toList();
        assertEquals(List.of("Kalle", "Mira", "Bergmann", "Admin"), reihenfolge, "Verdacht zuerst");
        Map<?, ?> kalle = (Map<?, ?>) l.get(0);
        assertEquals("verdächtig", kalle.get("stufe"));
        assertEquals(600L, kalle.get("je_stunde"));
        assertTrue(((List<?>) kalle.get("gründe")).get(0).toString().contains("600 Blöcke je Stunde"));
        assertTrue(kalle.get("vorschlag").toString().contains("letzten 24 h zurücksetzen"));
        Map<?, ?> mira = (Map<?, ?>) l.get(1);
        assertEquals("beobachten", mira.get("stufe"));
        assertEquals(2, ((List<?>) mira.get("gründe")).size(), "Abbau ohne Bauen und Kisten");
        assertEquals("unauffällig", ((Map<?, ?>) l.get(2)).get("stufe"));
        assertEquals("", ((Map<?, ?>) l.get(2)).get("vorschlag"));
        assertEquals("vertraut", ((Map<?, ?>) l.get(3)).get("stufe"), "Ops wie beim Alarm, ohne Groß/Klein");
        assertEquals(Map.of("verdächtig", 1, "beobachten", 1, "unauffällig", 1, "vertraut", 1), b.get("zusammenfassung"));
        assertEquals(500L, b.get("grenze_je_stunde"));
        assertEquals(14_400L, ((Map<?, ?>) ((List<?>) report.get("spieler")).get(1)).get("abgebaut"),
                "Auswertung selbst bleibt unverändert");
    }

    @Test
    void reportWithoutPlayersStaysAsItIs() {
        Map<String, Object> b = Schutz.bewerten(Map.of("vorhanden", false), 500, Set.of());
        assertEquals(Map.of("vorhanden", false), b);
    }

    @Test
    void everyNewEvaluationBecomesOnePointInTheHistory() throws Exception {
        Schutz s = new Schutz(dir, new TestClock(Instant.ofEpochMilli(100_000)), c -> "");
        Files.createDirectories(dir.resolve("plugins/Baumeister"));
        Files.writeString(dir.resolve(Schutz.FILE), "{\"zeit_ms\":1000,\"stunden\":1,\"spieler\":["
                + "{\"name\":\"A\",\"abgebaut\":10,\"gesetzt\":5},{\"name\":\"B\",\"abgebaut\":40,\"gesetzt\":0}]}");
        s.status();
        s.status(); // dieselbe Auswertung zählt nur einmal (Automatik liest alle 30 s)
        Files.writeString(dir.resolve(Schutz.FILE), "{\"zeit_ms\":2000,\"stunden\":1,\"spieler\":[]}");
        s.status();
        List<Map<String, Object>> v = s.verlauf();
        assertEquals(2, v.size());
        assertEquals(50L, v.get(0).get("abgebaut"));
        assertEquals(5L, v.get(0).get("gesetzt"));
        assertEquals("B", v.get(0).get("meiste"));
        assertEquals(0L, v.get(1).get("abgebaut"));
        for (int i = 0; i < Schutz.VERLAUF + 5; i++) {
            Files.writeString(dir.resolve(Schutz.FILE), "{\"zeit_ms\":" + (3000 + i) + ",\"stunden\":1}");
            s.status();
        }
        assertEquals(Schutz.VERLAUF, s.verlauf().size(), "begrenzt");
    }
}
