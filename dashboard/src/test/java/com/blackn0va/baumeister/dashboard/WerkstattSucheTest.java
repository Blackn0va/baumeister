package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Werkstatt 2026-12-13: Suche mit mehreren Wörtern und Projektfilter, Fälligkeit von Aufgaben. */
class WerkstattSucheTest {

    @TempDir
    Path dir;
    private final TestClock clock = new TestClock(Instant.parse("2026-12-13T12:00:00Z"));

    @Test
    void allWordsMustAppearSomewhereInTheNote() throws Exception {
        Werkstatt w = new Werkstatt(dir, clock);
        w.writeNote("streamwizard", "Release 1.4", "# Release\nYubiKey nicht vergessen\nChangelog prüfen", false);
        w.writeNote("dev01", "Notfall", "YubiKey liegt im Schrank", false);
        List<Map<String, Object>> beide = w.search("release yubikey");
        assertEquals(2, beide.size(), "Wörter in verschiedenen Zeilen, beide Zeilen gezeigt");
        assertEquals("Release 1.4", beide.get(0).get("name"));
        assertEquals(2, beide.get(0).get("treffer"));
        assertEquals(1, w.search("yubikey schrank").size(), "nur die Notiz mit beiden Wörtern");
        assertEquals(0, w.search("yubikey fehlt").size());
        assertEquals(1, w.search("yubikey", "dev01").size(), "Projektfilter");
        assertEquals(2, w.search("YUBIKEY").size(), "ohne Groß/Klein");
        assertThrows(Dashboard.UserError.class, () -> w.search("x"));
        assertThrows(Dashboard.UserError.class, () -> w.search("yubikey", "../x"));
    }

    @Test
    void oneLongNoteDoesNotCrowdOutTheOthers() throws Exception {
        Werkstatt w = new Werkstatt(dir, clock);
        w.writeNote("p", "Lang", "fehler\n".repeat(100), false);
        clock.advance(Duration.ofSeconds(1));
        w.writeNote("p", "Kurz", "ein fehler", false);
        List<Map<String, Object>> hits = w.search("fehler");
        assertEquals(Werkstatt.HITS_PER_NOTE + 1, hits.size());
        assertTrue(hits.stream().anyMatch(h -> "Kurz".equals(h.get("name"))));
        assertEquals(100, hits.stream().filter(h -> "Lang".equals(h.get("name"))).findFirst().orElseThrow()
                .get("treffer"), "Zahl aller Treffer bleibt sichtbar");
        w.writeNote("p", "Kaffee Liste", "nichts", false);
        Map<String, Object> nurName = w.search("kaffee").get(0);
        assertEquals(1, nurName.get("zeile"), "nur der Name passt – erste Zeile");
    }

    @Test
    void tasksCarryADueDateAndKnowWhenTheyAreOverdue() throws Exception {
        Werkstatt w = new Werkstatt(dir, clock);
        long gestern = (Long) w.addTask("p", "Backup prüfen", "", "hoch", "2026-12-12").get("id");
        long morgen = (Long) w.addTask("p", "Update", "", "normal", "2026-12-14").get("id");
        long ohne = (Long) w.addTask("p", "Irgendwann", "", "niedrig").get("id");
        Map<Long, Map<String, Object>> t = new java.util.HashMap<>();
        w.tasks(null).forEach(x -> t.put((Long) x.get("id"), x));
        assertEquals(true, t.get(gestern).get("überfällig"));
        assertEquals(false, t.get(morgen).get("überfällig"));
        assertEquals(false, t.get(ohne).get("überfällig"));
        assertEquals("", t.get(ohne).get("fällig"));
        w.updateTask(gestern, "erledigt", null, null, null);
        assertEquals(false, w.tasks(null).stream().filter(x -> x.get("id").equals(gestern)).findFirst().orElseThrow()
                .get("überfällig"), "erledigt ist nie überfällig");
        w.updateTask(morgen, null, null, null, null, "");
        assertEquals("", new Werkstatt(dir, clock).tasks(null).stream().filter(x -> x.get("id").equals(morgen))
                .findFirst().orElseThrow().get("fällig"), "entfernt und gespeichert");
        assertThrows(Dashboard.UserError.class, () -> w.addTask("p", "x", "", "normal", "13.12.2026"));
        assertThrows(Dashboard.UserError.class, () -> w.addTask("p", "x", "", "normal", "1999-01-01"));
        assertThrows(Dashboard.UserError.class, () -> w.updateTask(ohne, null, null, null, null, "morgen"));
    }
}
