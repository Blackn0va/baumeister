package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Neue Spieler (2026-12-09): erster Besuch einmal melden, Stammspieler aus usercache.json nie. */
class NeueSpielerTest {

    @TempDir
    Path dir;

    private List<String> neu(Ereignisse e) {
        return e.since(0, 100).stream().filter(x -> "neu".equals(x.get("art")))
                .map(x -> String.valueOf(x.get("text"))).toList();
    }

    @Test
    void firstVisitOnceAndRegularsFromUsercacheNever() throws Exception {
        Files.writeString(dir.resolve("usercache.json"), "[{\"name\":\"Blackkn0va\",\"uuid\":\"x\"}]");
        Path known = dir.resolve("bekannte-spieler.txt");
        TestClock clock = new TestClock(Instant.now());
        Ereignisse e = new Ereignisse(clock, dir.resolve("latest.log"), known, dir.resolve("usercache.json"));
        e.classify("[08:00:00] [Server thread/INFO]: Blackkn0va joined the game");
        e.classify("[08:01:00] [Server thread/INFO]: Griefer_42 joined the game");
        e.classify("[08:02:00] [Server thread/INFO]: Griefer_42 left the game");
        e.classify("[08:03:00] [Server thread/INFO]: griefer_42 joined the game");
        assertEquals(List.of("Neuer Spieler: Griefer_42 ist zum ersten Mal da."), neu(e));
        assertEquals("blackkn0va\ngriefer_42\n", Files.readString(known));
        // Neustart des Dashboards: Liste aus der Datei, usercache spielt keine Rolle mehr
        Ereignisse again = new Ereignisse(clock, dir.resolve("latest.log"), known, dir.resolve("usercache.json"));
        again.classify("[09:00:00] [Server thread/INFO]: Griefer_42 joined the game");
        again.classify("[09:00:01] [Server thread/INFO]: .Bedrock_Neu joined the game");
        assertEquals(List.of("Neuer Spieler: .Bedrock_Neu ist zum ersten Mal da."), neu(again));
    }

    @Test
    void withoutListNobodyIsNew() {
        Ereignisse e = new Ereignisse(new TestClock(Instant.now()), dir.resolve("latest.log"));
        e.classify("[08:01:00] [Server thread/INFO]: Griefer_42 joined the game");
        assertTrue(neu(e).isEmpty());
        assertEquals(1, e.since(0, 10).stream().map(Map::size).count());
    }
}
