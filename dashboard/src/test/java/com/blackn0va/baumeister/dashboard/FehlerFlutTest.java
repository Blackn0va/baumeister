package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 2026-12-17: 270 ERROR-Zeilen „unsafe terrain read“ (MC-307918, behoben erst in 26.3) fluteten Chronik und Fehlerbild.
 * Sie gelten jetzt als bekannt – eng gefasst –, und gleiche Fehler erscheinen in der Chronik höchstens einmal je Minute.
 */
class FehlerFlutTest {

    static final String SCULK = "[19:19:57] [Paper Common Worker #0/ERROR]: Detected unsafe terrain read during worldgen: "
            + "reading from chunk [75, -397] while generating chunk [77, -397] (distance: 2, write radius: 1), step: "
            + "minecraft:features, currently generating: ResourceKey[minecraft:worldgen/placed_feature / "
            + "minecraft:sculk_patch_deep_dark]";
    static final String CITY = "[20:15:09] [Paper Common Worker #3/ERROR]: Detected unsafe terrain read during worldgen: "
            + "reading from chunk [-16, -407] while generating chunk [-16, -405] (distance: 2, write radius: 1), step: "
            + "minecraft:features, currently generating: ResourceKey[minecraft:worldgen/structure / minecraft:ancient_city]";
    // Gleicher Anfang, anderes Feature: darf NICHT als bekannt durchgehen
    static final String FREMD = "[20:16:00] [Paper Common Worker #0/ERROR]: Detected unsafe terrain read during worldgen: "
            + "reading from chunk [1, 2] while generating chunk [3, 2] (distance: 2, write radius: 1), step: "
            + "minecraft:features, currently generating: ResourceKey[minecraft:worldgen/placed_feature / meinpack:turm]";

    @TempDir
    Path dir;

    @Test
    void mc307918IsKnownInTheErrorPictureButASimilarLineIsNot() throws Exception {
        Path logs = Files.createDirectories(dir.resolve("mc/logs"));
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 27; i++) {
            b.append(SCULK).append('\n');
        }
        b.append(CITY).append('\n').append(FREMD).append('\n');
        Files.writeString(logs.resolve("latest.log"), b);
        Map<String, Object> r = new Fehlerbild(dir.resolve("mc"), dir.resolve("q.txt")).patterns(0, LocalDate.now());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> muster = (List<Map<String, Object>>) r.get("muster");
        assertEquals(2, muster.size(), muster.toString());
        Map<String, Object> known = muster.stream().filter(m -> m.get("bekannt") != null).findFirst().orElseThrow();
        assertEquals(28, known.get("anzahl"));
        assertEquals(true, known.get("quittiert"));
        assertTrue(String.valueOf(known.get("bekannt")).contains("MC-307918"));
        Map<String, Object> other = muster.stream().filter(m -> m.get("bekannt") == null).findFirst().orElseThrow();
        assertEquals(1, other.get("anzahl"));
        assertEquals(false, other.get("quittiert"), "fremdes Feature bleibt sichtbar");
        assertTrue(muster.stream().noneMatch(m -> m.containsKey("voll")), "voller Text geht nicht hinaus");
    }

    @Test
    void knownErrorIsTiedToTheExactThreadAndText() {
        String msg = SCULK.substring(SCULK.indexOf("]: ") + 3);
        assertTrue(Fehlerbild.bekannt("ERROR", "Paper Common Worker ##", null, msg).contains("26.3"));
        assertNull(Fehlerbild.bekannt("ERROR", "Server thread", null, msg));
        assertNull(Fehlerbild.bekannt("FATAL", "Paper Common Worker ##", null, msg));
        assertNull(Fehlerbild.bekannt("ERROR", "Paper Common Worker ##", null, msg.replace("distance: 2", "distance: 5")));
    }

    @Test
    void chronicleSkipsKnownErrorsAndThrottlesRepeats() {
        AutomatikTest.ZoneClock clock = new AutomatikTest.ZoneClock("2026-12-17T19:00:00Z", ZoneOffset.UTC);
        Ereignisse e = new Ereignisse(clock, dir.resolve("kein.log"));
        for (int i = 0; i < 27; i++) {
            e.classify(SCULK);
        }
        assertEquals(0, e.since(0, 500).size(), "bekannte Zeilen bleiben draußen");
        String boom = "[19:00:00] [Server thread/ERROR]: Could not pass event PlayerMoveEvent to Baumeister v0.2.0";
        for (int i = 0; i < 27; i++) {
            e.classify(boom);
        }
        e.classify("[19:00:01] [Server thread/INFO]: Alex joined the game");
        List<Map<String, Object>> ev = e.since(0, 500);
        assertEquals(2, ev.size(), ev.toString());
        assertEquals("fehler", ev.get(0).get("art"));
        assertEquals("betreten", ev.get(1).get("art"));
        clock.now = clock.now.plusSeconds(61);
        e.classify(boom);
        ev = e.since(0, 500);
        assertEquals(3, ev.size());
        assertTrue(String.valueOf(ev.get(2).get("text")).endsWith("(dazu 26 gleiche Meldungen zuvor ausgeblendet)"),
                String.valueOf(ev.get(2).get("text")));
    }
}
