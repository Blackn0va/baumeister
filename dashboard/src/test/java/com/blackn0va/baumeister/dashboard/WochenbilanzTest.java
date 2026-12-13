package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Wochenbilanz (2026-12-13): Kennzahlen, Auszeichnungen, ruhigste Stunde, Markdown – alles aus festen Daten. */
class WochenbilanzTest {

    private static final ZoneId UTC = ZoneOffset.UTC;
    private static final long JETZT = ms("2026-12-13T12:00:00Z");

    @TempDir
    Path dir;

    private static long ms(String iso) {
        return Instant.parse(iso).toEpochMilli();
    }

    /** Jede Minute der Woche ruhig (0 Spieler, 20 TPS), darüber gelegt die Abschnitte eines Tests. */
    private static TreeMap<Long, Metriken.Point> ruhigeWoche() {
        TreeMap<Long, Metriken.Point> m = new TreeMap<>();
        for (long t = ms("2026-12-07T00:00:00Z"); t <= JETZT; t += 60_000L) {
            m.put(t, new Metriken.Point(t, 10, 50, 0, 20));
        }
        return m;
    }

    private static void setze(TreeMap<Long, Metriken.Point> m, String ab, int minuten, double spieler, double tps) {
        long t0 = ms(ab);
        for (int i = 0; i < minuten; i++) {
            long t = t0 + i * 60_000L;
            m.put(t, new Metriken.Point(t, 30, 60, spieler, tps));
        }
    }

    private static Map<String, Object> beispiel() {
        TreeMap<Long, Metriken.Point> m = ruhigeWoche();
        setze(m, "2026-12-10T20:00:00Z", 60, 2, 20);      // Abend: 120 Spielerminuten
        setze(m, "2026-12-11T02:00:00Z", 60, 2, 19.8);    // Nacht: 120 Spielerminuten zwischen 0 und 5 Uhr
        setze(m, "2026-12-12T18:00:00Z", 30, 6, 12);      // volles Haus, aber Ruckeln
        setze(m, "2026-12-12T03:00:00Z", 20, 0, -1);      // 20 min ohne Antwort am Stück
        setze(m, "2026-12-12T03:30:00Z", 5, 0, -1);       // kürzere zweite Stille
        m.put(ms("2026-12-06T12:00:00Z"), new Metriken.Point(ms("2026-12-06T12:00:00Z"), 1, 1, 50, 20)); // vor der Woche
        List<Map<String, Object>> spieler = List.of(
                Map.of("name", "Alex", "uuid", "a", "spielzeit_s", 7200L, "zuletzt_ms", ms("2026-12-12T18:30:00Z")),
                Map.of("name", "Bob", "uuid", "b", "spielzeit_s", 99_999L, "zuletzt_ms", ms("2026-12-11T03:00:00Z")),
                Map.of("name", "Alt", "uuid", "c", "spielzeit_s", 500_000L, "zuletzt_ms", ms("2026-12-01T10:00:00Z")));
        List<Object> chronik = List.of(
                Map.of("zeit_ms", ms("2026-12-08T10:00:00Z"), "ergebnis", "gebaut", "blöcke", 1000L, "rechner", "claude",
                        "besitzer", "Alex"),
                Map.of("zeit_ms", ms("2026-12-09T10:00:00Z"), "ergebnis", "gebaut", "blöcke", 200L, "rechner", "lokal",
                        "besitzer", "Alex"),
                Map.of("zeit_ms", ms("2026-12-10T10:00:00Z"), "ergebnis", "gebaut", "blöcke", 30L, "besitzer", "Bob"),
                Map.of("zeit_ms", ms("2026-12-10T11:00:00Z"), "ergebnis", "abgebrochen", "blöcke", 5L, "besitzer", "Bob"),
                Map.of("zeit_ms", ms("2026-12-01T10:00:00Z"), "ergebnis", "gebaut", "blöcke", 9L, "besitzer", "Bob"));
        List<Map<String, Object>> ereignisse = List.of(
                Map.of("art", "neu", "zeit_ms", ms("2026-12-11T01:59:00Z"), "text", "Neuer Spieler: Bob ist zum ersten Mal da."),
                Map.of("art", "neu", "zeit_ms", ms("2026-12-01T01:59:00Z"), "text", "Neuer Spieler: Alt ist zum ersten Mal da."),
                Map.of("art", "betreten", "zeit_ms", ms("2026-12-11T01:59:00Z"), "text", "Bob ist dem Server beigetreten."));
        return Wochenbilanz.build(JETZT, UTC, List.copyOf(m.values()), spieler, chronik, ereignisse);
    }

    private static List<String> titel(Map<String, Object> w) {
        return ((List<?>) w.get("auszeichnungen")).stream().map(o -> String.valueOf(((Map<?, ?>) o).get("titel")))
                .toList();
    }

    @Test
    void kennzahlenDerWoche() {
        Map<String, Object> w = beispiel();
        assertEquals("2026-12-07", w.get("von"));
        assertEquals("2026-12-13", w.get("bis"));
        assertEquals(6L * 1440 + 721, w.get("gemessen_min"), "Punkt vor der Woche zählt nicht");
        assertEquals(7.0, w.get("spielerstunden"));
        assertEquals(150L, w.get("minuten_mit_spielern"));
        assertEquals(6L, w.get("spitze"));
        assertEquals(ms("2026-12-12T18:00:00Z"), w.get("spitze_ms"));
        assertEquals(18.3, w.get("tps_mit_spielern"), "nur Minuten mit Spielern: (60·20 + 60·19,8 + 30·12) / 150");
        assertEquals(99.7, w.get("antwort_prozent"));
        assertEquals("2026-12-12", w.get("lebhaftester_tag"));
        assertEquals(Map.of("zeit_ms", ms("2026-12-12T18:00:00Z"), "tps", 12.0), w.get("schlechteste_stunde"));
        assertEquals(Map.of("minuten", 20L, "ab_ms", ms("2026-12-12T03:00:00Z")), w.get("längste_stille"));
        assertEquals(4, w.get("ruhigste_stunde"), "alle stillen Stunden gleich – 4 Uhr gewinnt");
        assertEquals(7, ((List<?>) w.get("tage")).size());
    }

    @Test
    void spielerNeueUndBauten() {
        Map<String, Object> w = beispiel();
        List<?> aktiv = (List<?>) w.get("aktive_spieler");
        assertEquals(List.of("Bob", "Alex"), aktiv.stream().map(o -> ((Map<?, ?>) o).get("name")).toList(),
                "nach Spielzeit, Alt war nicht in der Woche da");
        assertEquals(2, w.get("aktive_anzahl"));
        assertEquals(List.of("Bob"), w.get("neue_spieler"));
        assertEquals(Map.of("anzahl", 3, "blöcke", 1230L, "mit_claude", 1, "fleißigster", "Alex"), w.get("bauten"),
                "nur fertige Bauten der Woche");
    }

    @Test
    void auszeichnungenNachFestenSchwellen() {
        List<String> t = titel(beispiel());
        assertTrue(t.containsAll(List.of("Dauerläufer", "Nachteulen", "Volles Haus", "Frischer Wind", "Ruckelstunde")), t.toString());
        assertFalse(t.contains("Eiserner Takt"), "18,3 TPS sind kein eiserner Takt");
        assertFalse(t.contains("Baufieber"), "3 Bauten sind kein Fieber");
        assertFalse(t.contains("Stille Woche"));
    }

    @Test
    void stilleWocheUndLeereQuellen() {
        Map<String, Object> still = Wochenbilanz.build(JETZT, UTC, List.copyOf(ruhigeWoche().values()), List.of(),
                null, List.of());
        assertTrue(titel(still).containsAll(List.of("Stille Woche", "Dauerläufer")), titel(still).toString());
        assertEquals(-1.0, still.get("tps_mit_spielern"));
        assertEquals(Map.of(), still.get("schlechteste_stunde"));

        Map<String, Object> leer = Wochenbilanz.build(JETZT, UTC, List.of(), List.of(), List.of(), List.of());
        assertEquals(-1.0, leer.get("antwort_prozent"));
        assertEquals(-1, leer.get("ruhigste_stunde"));
        assertEquals(List.of(), leer.get("auszeichnungen"), "ohne Messung keine Auszeichnung");
        String md = Wochenbilanz.markdown(leer, UTC);
        assertTrue(md.contains("Antwortete in – von 0 gemessenen Minuten"), md);
    }

    @Test
    void quietestHourAvoidsPlayersAndPrefersFourOClock() {
        double[] spieler = new double[24];
        double[] gemessen = new double[24];
        java.util.Arrays.fill(gemessen, 60);
        spieler[4] = 30;
        assertEquals(3, Wochenbilanz.ruhigsteStunde(spieler, gemessen), "4 Uhr belegt: 3 und 5 gleich nah, 3 zuerst");
        java.util.Arrays.fill(spieler, 100);
        spieler[22] = 5;
        assertEquals(22, Wochenbilanz.ruhigsteStunde(spieler, gemessen), "weniger Spieler schlägt Nähe zu 4 Uhr");
        assertEquals(-1, Wochenbilanz.ruhigsteStunde(new double[24], new double[24]));
    }

    @Test
    void markdownForNoteAndMcp() {
        String md = Wochenbilanz.markdown(beispiel(), UTC);
        assertTrue(md.startsWith("# Wochenbilanz 2026-12-07 bis 2026-12-13 – dev01"), md);
        assertTrue(md.contains("- Spielerstunden: 7,0"), md);
        assertTrue(md.contains("- Höchstens gleichzeitig: 6 (") && md.contains("12.12. 18:00)"), md);
        assertTrue(md.contains("- Aktiv: 2 – Bob, Alex"), md);
        assertTrue(md.contains("- Neu: Bob"), md);
        assertTrue(md.contains("- Längste Zeit ohne Antwort: 20 min"), md);
        assertTrue(md.contains("- Ruhigste Stunde für Neustarts: 04:00 Uhr"), md);
        assertTrue(md.contains("- Fleißigster Bauherr: Alex"), md);
        assertTrue(md.contains("🦉 Nachteulen: 29 % der Spielzeit lag zwischen 0 und 5 Uhr."), md);
    }

    @Test
    void metrikenLiefernRohpunkteAbEinemZeitpunkt() throws Exception {
        Metriken m = new Metriken(dir.resolve("m.txt"));
        m.record(new Metriken.Point(1000, 1, 2, 3, 20));
        m.record(new Metriken.Point(61_000, 1, 2, 0, -1));
        assertEquals(List.of(new Metriken.Point(61_000, 1, 2, 0, -1)), m.since(2000));
        assertEquals(2, m.since(0).size());
    }

    @Test
    void mcpKenntDieWochenbilanzNurLesend() {
        McpEndpoint m = new McpEndpoint(null, null);
        McpEndpoint.Tool t = m.tools().stream().filter(x -> x.name().equals("wochenbilanz")).findFirst().orElseThrow();
        assertEquals(0, t.level(), "Stufe lesen");
        assertEquals('L', t.kind());
    }
}
