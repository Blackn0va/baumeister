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
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Warteschlange der Vorgenerierung (2026-12-17): startet nur, wenn das Plugin frei ist, und nie blind. */
class PregenQueueTest {

    @TempDir
    Path dir;

    private final List<String> sent = new ArrayList<>();
    private final TestClock clock = new TestClock(Instant.ofEpochMilli(10_000_000));
    private Optional<Map<String, Object>> run = Optional.of(Map.of());
    private String answer = "[Baumeister] Vorgenerierung gestartet: world …";

    /** Schlange mit eingeschalteter Automatik – so liefen die Tests vor der neuen Vorgabe „aus“ (2026-12-19). */
    private PregenQueue queue() throws java.io.IOException {
        PregenQueue q = fresh();
        q.pause(false, "test");
        return q;
    }

    private PregenQueue fresh() {
        return new PregenQueue(dir.resolve("q.json"), clock, () -> run, c -> {
            sent.add(c);
            return answer;
        });
    }

    private static Map<String, Object> lauf(boolean läuft, long fertig, long gesamt) {
        return Map.of("läuft", läuft, "fertig", fertig, "gesamt", gesamt);
    }

    @Test
    void startsNextOnlyWhenPreviousRunIsFinished() throws Exception {
        PregenQueue q = queue();
        q.add("world", "6000", "", "", false, "t");
        q.add("world_nether", "2000", "-100", "200", true, "t");
        run = Optional.of(lauf(true, 10, 100));
        q.tick();
        assertEquals(List.of(), sent);
        run = Optional.of(lauf(false, 100, 100));
        q.tick();
        assertEquals(List.of("bm vorgenerieren world 6000"), sent);
        // direkt danach steht der neue Lauf noch nicht im Stand: Wartezeit verhindert einen Doppelstart
        q.tick();
        assertEquals(1, sent.size());
        clock.advance(Duration.ofMillis(PregenQueue.GRACE_MS + 1));
        q.tick();
        assertEquals(List.of("bm vorgenerieren world 6000", "bm vorgenerieren world_nether 2000 -100 200 mitspielern"),
                sent);
        @SuppressWarnings("unchecked")
        List<Object> rest = (List<Object>) q.view().get("einträge");
        assertTrue(rest.isEmpty());
    }

    @Test
    void pausedOrUnknownStateStartsNothing() throws Exception {
        PregenQueue q = queue();
        q.add("world", "6000", "", "", false, "t");
        run = Optional.of(lauf(false, 10, 100));  // angehalten
        q.tick();
        assertEquals("angehalten", q.view().get("zustand"));
        run = Optional.empty();                    // Plugin-Datei veraltet
        q.tick();
        assertEquals("stand_unbekannt", q.view().get("zustand"));
        assertEquals(List.of(), sent);
    }

    @Test
    void stoppedQueueStartsNothingAndStaysStoppedAfterRestart() throws Exception {
        // 2026-12-17: „im Dashboard einstellen, ob vorab generiert wird“ – angehalten heißt: auch nach Neustart nichts.
        PregenQueue q = queue();
        q.add("plotwelt", "1000", "0", "0", false, "t");
        q.pause(true, "t");
        run = Optional.of(Map.of());  // Plugin frei
        q.tick();
        assertEquals(List.of(), sent);
        assertEquals("pausiert", q.view().get("zustand"));
        PregenQueue again = fresh();
        again.tick();
        assertEquals(List.of(), sent, "Neustart des Dashboards setzt nicht von selbst fort");
        assertEquals(true, again.view().get("angehalten"));
        again.pause(false, "t");
        again.tick();
        assertEquals(List.of("bm vorgenerieren plotwelt 1000 0 0"), sent);
    }

    @Test
    void failedStartKeepsEntryAndReportsAnswer() throws Exception {
        PregenQueue q = queue();
        q.add("gibtsnicht", "512", "", "", false, "t");
        answer = "§cUnbekannte Welt: gibtsnicht";
        q.tick();
        assertEquals(1, sent.size());
        assertEquals(1, ((List<?>) q.view().get("einträge")).size());
        assertTrue(String.valueOf(q.view().get("fehler")).contains("Unbekannte Welt"));
        q.tick();
        assertEquals(1, sent.size()); // kein Dauerfeuer alle 30 s
    }

    @Test
    void addValidatesLikeTheStartButton() throws Exception {
        PregenQueue q = queue();
        assertThrows(Dashboard.UserError.class, () -> q.add("world stopp", "100", "", "", false, "t"));
        assertThrows(Dashboard.UserError.class, () -> q.add("world", "20000", "", "", false, "t"));
        assertThrows(Dashboard.UserError.class, () -> q.add("world", "100", "5", "", false, "t"));
    }

    @Test
    void survivesRestartAndDropsTamperedEntries() throws Exception {
        PregenQueue q = queue();
        q.add("world", "6000", "", "", false, "t");
        String id = (String) ((Map<?, ?>) ((List<?>) q.view().get("einträge")).get(0)).get("id");
        Files.writeString(dir.resolve("q.json"), Files.readString(dir.resolve("q.json")).replace("]",
                ",{\"id\":\"deadbeef\",\"welt\":\"world; stop\",\"radius\":100}]"));
        PregenQueue neu = queue();
        List<?> e = (List<?>) neu.view().get("einträge");
        assertEquals(1, e.size());
        assertEquals(id, ((Map<?, ?>) e.get(0)).get("id"));
        neu.remove(id, "t");
        assertEquals(0, ((List<?>) queue().view().get("einträge")).size());
    }

    @Test
    void freshQueueStartsNothingUntilAutomaticIsSwitchedOn() throws Exception {
        // 2026-12-19, Nutzer: „automatische Weltgenerierung für alle Welten standardmäßig aus“.
        java.nio.file.Files.writeString(dir.resolve("q.json.angehalten"), "alt");
        PregenQueue q = fresh();
        assertTrue(!java.nio.file.Files.exists(dir.resolve("q.json.angehalten")), "alter Merker aufgeräumt");
        q.add("world", "1000", "0", "0", false, "t");
        run = Optional.of(Map.of());
        q.tick();
        assertEquals(List.of(), sent, "ohne Einschalten startet nichts");
        assertEquals(true, q.view().get("angehalten"));
        q.pause(false, "t");
        q.tick();
        assertEquals(List.of("bm vorgenerieren world 1000 0 0"), sent);
        assertEquals(false, fresh().view().get("angehalten"), "eingeschaltet bleibt es nach einem Neustart");
    }
}
