package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Leistung aus Sicht des Plugins (2026-12-09): Datei lesen, Verlauf, Gegenstände nur mit festem Befehl entfernen. */
class LeistungTest {

    @TempDir
    Path dir;

    private final List<String> sent = new ArrayList<>();
    private final TestClock clock = new TestClock(Instant.ofEpochMilli(1_000_000));

    private Leistung leistung() {
        return new Leistung(dir, clock, c -> {
            sent.add(c);
            return "Killed 7 entities";
        });
    }

    private void write(long stamp, double mspt) throws Exception {
        Files.createDirectories(dir.resolve("plugins/Baumeister"));
        Files.writeString(dir.resolve(Leistung.FILE), "{\"zeit_ms\":" + stamp + ",\"tick\":{\"tps\":19.9,\"mspt\":" + mspt
                + ",\"mspt_max\":80.5,\"abstand_max\":120},\"heap\":{\"belegt_mb\":2048},\"welten\":["
                + "{\"name\":\"world\",\"schlüssel\":\"minecraft:overworld\",\"chunks\":400,\"objekte\":900,\"spieler\":1},"
                + "{\"name\":\"stadtwelt\",\"schlüssel\":\"minecraft:stadtwelt\",\"chunks\":100,\"objekte\":50,\"spieler\":0}],"
                + "\"hotspots\":[{\"welt\":\"world\",\"cx\":3,\"cz\":-2,\"anzahl\":45,\"art\":\"item\"}]}");
    }

    @Test
    void readsFileAndKeepsOneSamplePerPluginWrite() throws Exception {
        Leistung l = leistung();
        l.poll();
        assertEquals(false, l.status().get("vorhanden"));
        write(1_000_000, 12.5);
        l.poll();
        l.poll(); // dieselbe Datei: keine zweite Probe
        write(1_005_000, 14.0);
        l.poll();
        Map<String, Object> s = l.status();
        assertEquals(true, s.get("vorhanden"));
        assertEquals(false, s.get("veraltet"));
        @SuppressWarnings("unchecked")
        List<List<Double>> v = (List<List<Double>>) s.get("verlauf");
        assertEquals(2, v.size());
        assertEquals(14.0, v.get(1).get(2));
        assertEquals(950.0, v.get(1).get(5));
        assertEquals(500.0, v.get(1).get(6));
        clock.advance(Duration.ofSeconds(60));
        assertEquals(true, l.status().get("veraltet"));
    }

    @Test
    void historyIsCappedAtOneHour() throws Exception {
        Leistung l = leistung();
        for (int i = 0; i < Leistung.HISTORY + 30; i++) {
            write(1_000_000 + i * 5000L, i);
            l.poll();
        }
        @SuppressWarnings("unchecked")
        List<List<Double>> v = (List<List<Double>>) l.status().get("verlauf");
        assertEquals(Leistung.HISTORY, v.size());
        assertEquals(30.0, v.get(0).get(2));
    }

    @Test
    void clearsItemsWithFixedCommandAndDimensionFromThePlugin() throws Exception {
        write(1_000_000, 10);
        Leistung l = leistung();
        l.poll();
        assertEquals("Killed 7 entities", l.clearItems("world", "3", "-2", "t"));
        assertEquals(List.of("execute in minecraft:overworld run minecraft:kill @e[type=minecraft:item,x=48,y=-64,z=-32,"
                + "dx=15,dy=383,dz=15]"), sent);
    }

    @Test
    void rejectsInjectionAndUnknownWorlds() throws Exception {
        write(1_000_000, 10);
        Leistung l = leistung();
        l.poll();
        assertThrows(Dashboard.UserError.class, () -> l.clearItems("world run op x", "0", "0", "t"));
        assertThrows(Dashboard.UserError.class, () -> l.clearItems("world", "1 run op x", "0", "t"));
        assertThrows(Dashboard.UserError.class, () -> l.clearItems("world", "0", "99999999", "t"));
        Dashboard.UserError e = assertThrows(Dashboard.UserError.class, () -> l.clearItems("nether", "0", "0", "t"));
        assertTrue(e.getMessage().contains("nicht geladen"));
        assertThrows(Dashboard.UserError.class, () -> Leistung.command("minecraft:overworld run op x", 0, 0));
        assertTrue(sent.isEmpty());
    }

    @Test
    void statusIsWritableAsJson() throws Exception {
        write(1_000_000, 10);
        Leistung l = leistung();
        l.poll();
        String json = Json.write(l.status());
        assertTrue(json.contains("\"verlauf\":[[1000000"), json);
    }

    @Test
    void pregenBuildsFixedCommandsOnly() throws Exception {
        Leistung l = leistung();
        l.pregen("start", "world", "2000", "", "", false, "t");
        l.pregen("start", "stadtwelt", "512", "-840", "1064", true, "t");
        l.pregen("stopp", null, null, null, null, false, "t");
        l.pregen("weiter", null, null, null, null, false, "t");
        assertEquals(List.of("bm vorgenerieren world 2000", "bm vorgenerieren stadtwelt 512 -840 1064 mitspielern",
                "bm vorgenerieren stopp", "bm vorgenerieren weiter"), sent);
        sent.clear();
        assertThrows(Dashboard.UserError.class, () -> l.pregen("start", "world stopp", "100", "", "", false, "t"));
        assertThrows(Dashboard.UserError.class, () -> l.pregen("start", "world", "100 x", "", "", false, "t"));
        assertThrows(Dashboard.UserError.class, () -> l.pregen("start", "world", "20000", "", "", false, "t"));
        assertThrows(Dashboard.UserError.class, () -> l.pregen("start", "world", "100", "5", "", false, "t"));
        assertThrows(Dashboard.UserError.class, () -> l.pregen("los", "world", "100", "", "", false, "t"));
        assertTrue(sent.isEmpty());
    }

    @Test
    void unreadableFileIsReportedNotThrown() throws Exception {
        Files.createDirectories(dir.resolve("plugins/Baumeister"));
        Files.writeString(dir.resolve(Leistung.FILE), "{kaputt");
        Leistung l = leistung();
        l.poll();
        assertEquals(false, l.status().get("vorhanden"));
        assertTrue(String.valueOf(l.status().get("fehler")).contains("unlesbar"));
    }

    @Test
    void cityCommandOnlyTakesNumbersWithinBounds() throws Exception {
        // 2026-12-17: „Echte Stadt hier bauen“ geht als Konsolenbefehl hinaus – nur geprüfte Zahlen, nie freier Text.
        List<StadtAnschluss.Stadt> none = List.of();
        assertEquals("bm stadt hier 1234 -5678 800 Ulm", Leistung.cityCommand("1234", " -5678 ", "800", "Ulm", none));
        // Ohne Ortsnamen und ohne Anschluss nicht (2026-12-18): die Stelle lag zweimal in der Wildnis, gebaut wurde nichts.
        assertEquals("Welche Stadt? Hier schließt keine gebaute Stadt an (bis 5 km) – bitte einen Ortsnamen angeben.",
                assertThrows(Dashboard.UserError.class, () -> Leistung.cityCommand("1234", "-5678", "800", "", none))
                        .getMessage());
        assertThrows(Dashboard.UserError.class, () -> Leistung.cityCommand("1234", "-5678", "800", "   ", none));
        assertThrows(Dashboard.UserError.class, () -> Leistung.cityCommand("1; op x", "0", "800", "Ulm", none));
        assertThrows(Dashboard.UserError.class, () -> Leistung.cityCommand("0", "0", "20", "Ulm", none));
        assertThrows(Dashboard.UserError.class, () -> Leistung.cityCommand("0", "0", "5001", "Ulm", none));
        assertThrows(Dashboard.UserError.class, () -> Leistung.cityCommand("30000000", "0", "800", "Ulm", none));
        assertThrows(Dashboard.UserError.class, () -> Leistung.cityCommand("", "0", "800", "Ulm", none));
        // Ortsname (2026-12-18): Umlaute und Satzzeichen ja, Befehlsanhängsel nie.
        assertEquals("bm stadt hier 10 20 800 Neuburg an der Donau",
                Leistung.cityCommand("10", "20", "800", "  Neuburg   an der Donau ", none));
        assertEquals("bm stadt hier 10 20 800 Saint-Étienne (Loire)",
                Leistung.cityCommand("10", "20", "800", "Saint-Étienne (Loire)", none));
        assertThrows(Dashboard.UserError.class, () -> Leistung.cityCommand("0", "0", "800", "Ulm\nop Gast", none));
        assertThrows(Dashboard.UserError.class, () -> Leistung.cityCommand("0", "0", "800", "Ulm; stop", none));
        assertThrows(Dashboard.UserError.class, () -> Leistung.cityCommand("0", "0", "800", "/stop", none));
        assertThrows(Dashboard.UserError.class, () -> Leistung.cityCommand("0", "0", "800", "x".repeat(101), none));
    }

    /**
     * Anschluss (2026-12-19, Wunsch: „automatisch erkennen, was anschließt … maßstabgetreu“): Schließt die Fläche an eine
     * gebaute Stadt an, geht der Befehl ohne Namen hinaus – das Plugin baut dann die echte Umgebung dieser Stadt.
     */
    @Test
    void withoutANameOnlyWhenTheAreaJoinsABuiltCity() throws Exception {
        List<StadtAnschluss.Stadt> built = List.of(new StadtAnschluss.Stadt("Ingolstadt", "stadtwelt", 4000, 0, 1500,
                48.7665, 11.4258, false, 0, 0, 0));
        assertEquals("bm stadt hier 5402 387 1000", Leistung.cityCommand("5402", "387", "1000", " ", built));
        // Mit Namen bleibt es der genannte Ort, auch neben einer Stadt.
        assertEquals("bm stadt hier 5402 387 1000 Ulm", Leistung.cityCommand("5402", "387", "1000", "Ulm", built));
        // 5 km Lücke und mehr: kein Anschluss mehr.
        assertThrows(Dashboard.UserError.class, () -> Leistung.cityCommand("11502", "0", "1000", "", built));
        Leistung l = leistung();
        l.city("5402", "387", "1000", "", built, "t");
        assertEquals(List.of("bm stadt hier 5402 387 1000"), sent);
    }
}
