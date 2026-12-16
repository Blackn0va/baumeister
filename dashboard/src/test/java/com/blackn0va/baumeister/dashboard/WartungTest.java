package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Wartungsmodus im Dashboard (2026-12-16): Stand aus der Statusdatei des Plugins, Schalten nur mit festen Befehlen und
 * geprüften Werten, Ampel nur solange er an ist.
 */
class WartungTest {

    @TempDir
    Path dir;
    private final TestClock clock = new TestClock(Instant.parse("2026-12-16T12:00:00Z"));
    private final List<String> befehle = new ArrayList<>();

    private static Map<String, Object> plugin(Object wartung) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("vorhanden", true);
        if (wartung != null) {
            s.put("wartung", wartung);
        }
        return s;
    }

    private Wartung mit(Map<String, Object> status) {
        return new Wartung(() -> status, clock, c -> {
            befehle.add(c);
            return " Wartungsmodus an. \n";
        });
    }

    @Test
    void statusComesFromThePluginFileAndEveryFieldIsChecked() {
        Map<String, Object> w = new LinkedHashMap<>();
        w.put("an", true);
        w.put("grund", "Update\nauf 26.3");
        w.put("seit_ms", 1_765_886_400_000L);
        w.put("von", "RCON (Dashboard)");
        w.put("erlaubt", List.of("heiko", "../etc", 7, ".bedrock"));
        w.put("abgewiesen", 3L);
        Map<String, Object> s = Wartung.lies(() -> plugin(w));
        assertEquals(true, s.get("unterstützt"));
        assertEquals(true, s.get("an"));
        assertEquals("Update auf 26.3", s.get("grund"), "ohne Steuerzeichen");
        assertEquals(List.of("heiko", ".bedrock"), s.get("erlaubt"), "nur, was ein Spielername sein kann");
        assertEquals(3L, s.get("abgewiesen"));

        Map<String, Object> müll = new LinkedHashMap<>();
        müll.put("an", "ja");
        müll.put("grund", 7);
        müll.put("seit_ms", "gestern");
        müll.put("erlaubt", "alle");
        Map<String, Object> m = Wartung.lies(() -> plugin(müll));
        assertEquals(false, m.get("an"), "nur ein echtes true heißt an");
        assertEquals("", m.get("grund"));
        assertEquals(0L, m.get("seit_ms"));
        assertEquals(List.of(), m.get("erlaubt"));
    }

    @Test
    void anOlderPluginOrNoFileMeansNotSupportedWithAReason() {
        Map<String, Object> alt = Wartung.lies(() -> plugin(null));
        assertEquals(false, alt.get("unterstützt"));
        assertTrue(String.valueOf(alt.get("hinweis")).contains("kennt den Wartungsmodus noch nicht"));
        Map<String, Object> ohne = Wartung.lies(() -> Map.of("vorhanden", false));
        assertEquals(false, ohne.get("unterstützt"));
        assertTrue(String.valueOf(ohne.get("hinweis")).contains("keine Statusdatei"));
        Map<String, Object> kaputt = Wartung.lies(() -> {
            throw new IOException("Statusdatei des Plugins unlesbar");
        });
        assertEquals(false, kaputt.get("unterstützt"));
        assertEquals("Statusdatei des Plugins unlesbar", kaputt.get("hinweis"));
    }

    /** Gegenprobe 2026-12-16: grund() ohne requireText → „x\nop Fremder“ ging als Befehl hinaus (Test rot). */
    @Test
    void onlyFixedCommandsWithCheckedValuesReachTheConsole() throws Exception {
        Wartung w = mit(plugin(Map.of("an", false)));
        assertEquals("Wartungsmodus an.", w.set("an", "  Update auf 26.3 ", null, "t"));
        assertEquals("Wartungsmodus an.", w.set("an", "", null, "t"));
        w.set("an", "§cRot §lfett", null, "t");
        w.set("aus", "wird ignoriert", "auch", "t");
        w.set("erlauben", null, " Lotte ", "t");
        w.set("verbieten", null, ".Bedrock", "t");
        assertEquals(List.of("bm wartung an Update auf 26.3", "bm wartung an", "bm wartung an Rot fett",
                "bm wartung aus", "bm wartung erlauben Lotte", "bm wartung verbieten .Bedrock"), befehle);
        befehle.clear();
        for (String[] böse : List.of(new String[] {"an", "x\nop Fremder", null}, new String[] {"an", "/op Fremder", null},
                new String[] {"an", "y".repeat(Wartung.MAX_GRUND + 1), null}, new String[] {"an", "a\u0000b", null},
                new String[] {"erlauben", null, "a b"}, new String[] {"erlauben", null, "x;op y"},
                new String[] {"erlauben", null, null}, new String[] {"verbieten", null, "../x"},
                new String[] {"löschen", null, null}, new String[] {null, null, null}, new String[] {"AN", "x", null})) {
            Dashboard.UserError e = assertThrows(Dashboard.UserError.class, () -> w.set(böse[0], böse[1], böse[2], "t"),
                    String.join("|", String.valueOf(böse[0]), String.valueOf(böse[1]), String.valueOf(böse[2])));
            assertEquals(400, e.status);
        }
        assertEquals(List.of(), befehle, "nichts davon erreicht die Konsole");
    }

    @Test
    void withoutSupportNothingIsSentAndAfterSwitchingTheStatusIsReadAgain() throws Exception {
        Wartung alt = mit(plugin(null));
        Dashboard.UserError e = assertThrows(Dashboard.UserError.class, () -> alt.set("an", "x", null, "t"));
        assertEquals(409, e.status);
        assertTrue(e.getMessage().contains("kennt den Wartungsmodus noch nicht"));
        assertEquals(List.of(), befehle, "ein altes Plugin bekäme sonst „bm wartung …“ und antwortete mit seiner Hilfe");

        int[] gelesen = {0};
        Map<String, Object> status = plugin(Map.of("an", false));
        Wartung w = new Wartung(() -> {
            gelesen[0]++;
            return status;
        }, clock, c -> "ok");
        w.status();
        w.status();
        assertEquals(1, gelesen[0], "die Übersicht fragt bei jedem Takt – nicht jedes Mal die Datei lesen");
        clock.advance(Duration.ofSeconds(4));
        w.status();
        assertEquals(2, gelesen[0]);
        w.set("an", "", null, "t");
        w.status();
        assertEquals(3, gelesen[0], "nach dem Schalten sofort frisch, nicht erst nach Ablauf der 3 s");
    }

    @Test
    void theTrafficLightOnlyAppearsWhileMaintenanceIsOn() {
        long now = clock.millis();
        assertNull(Ampel.wartung(null, now));
        assertNull(Ampel.wartung(Map.of("unterstützt", false), now));
        assertNull(Ampel.wartung(Map.of("unterstützt", true, "an", false), now));
        Map<String, Object> a = Ampel.wartung(Map.of("an", true, "grund", "Update", "seit_ms", now - 125 * 60_000L),
                now);
        assertEquals(Ampel.WARN, a.get("stufe"), "gewollt, aber nicht zu vergessen");
        assertEquals("Spieler ausgesperrt seit 2 h – Update", a.get("text"));
        assertEquals("minecraft", a.get("seite"));
        assertEquals("Spieler ausgesperrt seit 12 min", Ampel.wartung(Map.of("an", true, "seit_ms",
                now - 12 * 60_000L), now).get("text"));
        assertEquals("Spieler ausgesperrt seit 3 Tagen – x", Ampel.wartung(Map.of("an", true, "grund", "x",
                "seit_ms", now - 3 * 86_400_000L - 5), now).get("text"));
        assertEquals("Spieler ausgesperrt", Ampel.wartung(Map.of("an", true), now).get("text"));
        // In der Gesamtampel zählt sie mit: Ein geschlossener Server ist nicht „alles im grünen Bereich“.
        List<Map<String, Object>> alle = new ArrayList<>(Ampel.bewerten(Map.of(), Map.of("erreichbar", true, "online",
                0), Map.of(), List.of(), Map.of(), Map.of()));
        assertEquals(Ampel.GUT, Ampel.gesamt(alle).get("stufe"));
        alle.add(a);
        assertEquals(Ampel.WARN, Ampel.gesamt(alle).get("stufe"));
    }

    /**
     * Vertrag mit dem Plugin: So schreibt MaintenanceService.dashboard() den Teil „wartung“ in die Statusdatei
     * (DashboardStatus, Gson). Ändert das Plugin die Namen, muss diese Zeile mit – sonst zeigt das Dashboard „aus“.
     */
    @Test
    void readsWhatThePluginWrites() throws Exception {
        Path file = dir.resolve(BaumeisterLink.FILE);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"zeit_ms\":1765886405000,\"vera\":[],\"denkt\":false,\"bau\":null,\"chronik\":[],"
                + "\"wartung\":{\"an\":true,\"grund\":\"Welt zurückspielen\",\"seit_ms\":1765886400000,"
                + "\"von\":\"RCON (Dashboard)\",\"erlaubt\":[\"heiko\",\"lotte\"],\"abgewiesen\":2}}",
                StandardCharsets.UTF_8);
        BaumeisterLink link = new BaumeisterLink(dir, clock, c -> "");
        Map<String, Object> s = Wartung.lies(link::status);
        assertEquals(true, s.get("unterstützt"));
        assertEquals(true, s.get("an"));
        assertEquals("Welt zurückspielen", s.get("grund"));
        assertEquals(1_765_886_400_000L, s.get("seit_ms"));
        assertEquals("RCON (Dashboard)", s.get("von"));
        assertEquals(List.of("heiko", "lotte"), s.get("erlaubt"));
        assertEquals(2L, s.get("abgewiesen"));
    }

    @Test
    void mcpToolsSitOnTheRightLevelAndSwitchingIsNotASensitiveRoute() {
        McpEndpoint m = new McpEndpoint(null);
        McpEndpoint.Tool lesen = m.tools().stream().filter(t -> t.name().equals("wartung_status")).findFirst()
                .orElseThrow();
        McpEndpoint.Tool setzen = m.tools().stream().filter(t -> t.name().equals("wartung_setzen")).findFirst()
                .orElseThrow();
        assertEquals(0, lesen.level());
        assertEquals('L', lesen.kind());
        assertEquals(1, setzen.level(), "wie spieler_aktion (Kick): verwalten");
        assertEquals('D', setzen.kind(), "trennt Spieler – Claude soll vorher fragen");
        assertEquals(0, m.tools().stream().filter(t -> t.name().equals("logbuch")).findFirst().orElseThrow().level());
        // Bewusst frei wie Kick und Stopp (Wartung, Kopf); wer das ändert, ändert auch die Begründung dort.
        assertFalse(WebServer.needsConfirmation("wartung", Map.of("aktion", "an")));
    }
}
