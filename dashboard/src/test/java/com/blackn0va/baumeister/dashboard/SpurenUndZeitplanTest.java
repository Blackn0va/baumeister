package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Bewegungsspuren und Zeitplan der Automatik, 2026-12-07. */
class SpurenUndZeitplanTest {

    @TempDir
    Path dir;

    private static Map<String, Object> pos(String name, String welt, int x, int y, int z) {
        Map<String, Object> m = new HashMap<>();
        m.put("name", name);
        m.put("welt", welt);
        m.put("x", (long) x);
        m.put("y", (long) y);
        m.put("z", (long) z);
        return m;
    }

    @Test
    void trailSkipsStandingStillCountsDistancePerWorldAndForgetsAfterADay() throws Exception {
        Path f = dir.resolve("spuren.txt");
        Spuren s = new Spuren(f);
        long t0 = Instant.parse("2026-12-07T10:00:00Z").toEpochMilli();
        s.record(t0, List.of(pos("Alex", "world_baumeister_erde", 0, 64, 0)));
        s.record(t0 + 15_000, List.of(pos("Alex", "world_baumeister_erde", 1, 64, 1))); // < 2 Blöcke: AFK
        s.record(t0 + 30_000, List.of(pos("Alex", "world_baumeister_erde", 30, 64, 40)));
        s.record(t0 + 45_000, List.of(pos("Alex", "world_nether", 5, 70, 5))); // Portal
        s.record(t0 + 60_000, List.of(pos("Alex", "world_nether", 5, 70, 15)));
        Map<String, Object> q = s.query("Alex", t0 + 60_000, 3_600_000);
        List<?> punkte = (List<?>) q.get("punkte");
        assertEquals(4, punkte.size(), "Stehen erzeugt keinen Punkt");
        assertEquals(List.of(t0 + 30_000, "world_baumeister_erde", 30, 64, 40), punkte.get(1));
        assertEquals(50L + 10L, q.get("strecke_blöcke"), "50 in der Erde + 10 im Nether, kein Weg durchs Portal");
        assertEquals(List.of("Alex"), s.names());

        s.save();
        Files.writeString(f, Files.readString(f) + "kaputt\nAlex;x;world;1;2;3\n../x;1;world;1;2;3\n");
        Spuren again = new Spuren(f);
        assertEquals(4, again.size(), "übersteht Neustart, kaputte Zeilen übersprungen");

        again.record(t0 + Spuren.KEEP_MS + 31_000, List.of(pos("Bea", "world", 0, 64, 0)));
        assertEquals(2, ((List<?>) again.query("Alex", t0 + Spuren.KEEP_MS + 31_000, Spuren.KEEP_MS).get("punkte"))
                .size(), "älter als 24 h fällt weg");
        assertThrows(Dashboard.UserError.class, () -> s.query("../etc", t0, 1000));
        assertEquals(0, ((List<?>) s.query("Niemand", t0, 1000).get("punkte")).size());
    }

    @Test
    void trailIsCappedPerPlayer() {
        Spuren s = new Spuren(null);
        long t = 0;
        for (int i = 0; i < Spuren.MAX_PER_PLAYER + 50; i++) {
            s.record(t + i, List.of(pos("Alex", "world", i * 3, 64, 0)));
        }
        assertEquals(Spuren.MAX_PER_PLAYER, s.size());
    }

    // ---------------------------------------------------------------- Zeitplan

    private final Map<String, Object> mc = new HashMap<>();
    private final List<String> aufrufe = new ArrayList<>();

    private Automatik automatik(AutomatikTest.ZoneClock clock) throws Exception {
        return new Automatik(dir.resolve("a.json"), clock, new Ereignisse(clock, dir.resolve("kein.log")),
                new Automatik.Quellen(HashMap::new, () -> mc, List::of, List::of), new Automatik.Aktionen() {
                    @Override
                    public void neustartPlanen(int vorlaufS) {
                        aufrufe.add("neustart");
                    }

                    @Override
                    public void berichtSchreiben(LocalDate tag) {
                        aufrufe.add("bericht");
                    }

                    @Override
                    public String ansage(String text) {
                        aufrufe.add("say " + text);
                        return "";
                    }

                    @Override
                    public String befehl(String command) {
                        aufrufe.add("/" + command);
                        return "ok";
                    }
                });
    }

    @Test
    void intervalEntryWaitsForItsIntervalAndForPlayers() throws Exception {
        AutomatikTest.ZoneClock clock = new AutomatikTest.ZoneClock("2026-12-07T10:00:00Z", ZoneOffset.UTC);
        Automatik a = automatik(clock);
        a.update(Map.of("bericht_an", "nein"));
        Map<String, Object> e = a.zeitplanSetzen(Map.of("art", "ansage", "text", "§cDenkt ans Sichern!",
                "modus", "alle", "alle_min", "5"));
        assertEquals(1L, e.get("nr"));
        assertEquals("Denkt ans Sichern!", e.get("text"), "Farbcodes raus wie im Chat");
        mc.put("online", 2);
        a.tick();
        assertEquals(List.of(), aufrufe, "neu angelegt feuert nicht sofort");
        clock.now = clock.now.plusSeconds(301);
        mc.put("online", 0);
        a.tick();
        assertEquals(List.of(), aufrufe, "niemand online: keine Ansage");
        mc.put("online", 1);
        a.tick();
        a.tick();
        assertEquals(List.of("say Denkt ans Sichern!"), aufrufe, "einmal, dann wieder 5 min warten");
        assertEquals(1L, ((Map<?, ?>) ((List<?>) a.settings().get("zeitplan")).get(0)).get("läufe"));

        a.zeitplanSetzen(Map.of("nr", "1", "an", "nein"));
        clock.now = clock.now.plusSeconds(600);
        a.tick();
        assertEquals(1, aufrufe.size(), "ausgeschaltet");
        assertEquals("", a.zeitplanJetzt("1"));
        assertEquals(2, aufrufe.size(), "„Jetzt“ läuft auch ausgeschaltet");

        Automatik again = automatik(clock);
        assertEquals(1, ((List<?>) again.settings().get("zeitplan")).size(), "übersteht Neustart");
        assertTrue(again.zeitplanEntfernen("1"));
        assertFalse(again.zeitplanEntfernen("1"));
        assertThrows(Dashboard.UserError.class, () -> again.zeitplanJetzt("1"));
    }

    @Test
    void dailyCommandRunsOnceAndDangerousCommandsAreRefused() throws Exception {
        AutomatikTest.ZoneClock clock = new AutomatikTest.ZoneClock("2026-12-07T05:59:00Z", ZoneOffset.UTC);
        Automatik a = automatik(clock);
        a.update(Map.of("bericht_an", "nein"));
        a.zeitplanSetzen(Map.of("art", "befehl", "text", "/weather clear", "modus", "täglich", "zeit", "06:00",
                "nur_mit_spielern", "nein"));
        a.tick();
        clock.now = Instant.parse("2026-12-07T06:00:30Z");
        a.tick();
        a.tick();
        assertEquals(List.of("/weather clear"), aufrufe, "genau einmal am Tag, auch ohne Spieler");
        clock.now = Instant.parse("2026-12-08T06:01:00Z");
        a.tick();
        assertEquals(2, aufrufe.size(), "am nächsten Tag wieder");

        for (String bad : List.of("stop", "/Stop jetzt", "restart", "reload confirm", "minecraft:stop", "say a\nstop",
                "")) {
            assertThrows(Dashboard.UserError.class, () -> a.zeitplanSetzen(Map.of("art", "befehl", "text", bad)), bad);
        }
        assertThrows(Dashboard.UserError.class, () -> a.zeitplanSetzen(Map.of("art", "x", "text", "a")));
        assertThrows(Dashboard.UserError.class, () -> a.zeitplanSetzen(Map.of("text", "a", "alle_min", "1")));
        assertThrows(Dashboard.UserError.class, () -> a.zeitplanSetzen(Map.of("text", "a", "modus", "täglich",
                "zeit", "24:00")));
        for (int i = 1; i < Automatik.ZEITPLAN_MAX; i++) {
            a.zeitplanSetzen(Map.of("text", "Ansage " + i));
        }
        assertThrows(Dashboard.UserError.class, () -> a.zeitplanSetzen(Map.of("text", "zu viel")));
    }
}
