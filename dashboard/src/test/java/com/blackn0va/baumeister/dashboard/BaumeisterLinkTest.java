package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Baumeister und Vera aus Sicht des Plugins (2026-12-08): Statusdatei lesen, Befehle nur geprüft an RCON. */
class BaumeisterLinkTest {

    @TempDir
    Path dir;

    private final List<String> sent = new ArrayList<>();

    private BaumeisterLink link() {
        return new BaumeisterLink(dir, new TestClock(Instant.now()), c -> {
            sent.add(c);
            return "ok";
        });
    }

    @Test
    void readsThePluginStatusFile() throws Exception {
        BaumeisterLink l = link();
        assertEquals(false, l.status().get("vorhanden"));
        Files.createDirectories(dir.resolve("plugins/Baumeister"));
        Files.writeString(dir.resolve(BaumeisterLink.FILE), "{\"zeit_ms\":1,\"vera\":[{\"name\":\"Vera\",\"besitzer\":"
                + "\"Alex\",\"online\":true,\"welt\":\"world\",\"x\":10.5,\"y\":64.0,\"z\":-3.0,\"tut\":\"wartet\"}],"
                + "\"denkt\":false,\"bau\":null,\"claude\":{\"modus\":\"ersatz\"}}");
        Map<String, Object> s = l.status();
        assertEquals(true, s.get("vorhanden"));
        assertEquals("Alex", ((Map<?, ?>) ((List<?>) s.get("vera")).get(0)).get("besitzer"));
        assertEquals("ersatz", ((Map<?, ?>) s.get("claude")).get("modus"));
        Files.writeString(dir.resolve(BaumeisterLink.FILE), "kaputt");
        assertThrows(java.io.IOException.class, l::status);
    }

    @Test
    void commandsAreBuiltOnlyFromCheckedValues() throws Exception {
        BaumeisterLink l = link();
        l.vera("Alex", "komm", null, null, null, null, null, "t");
        l.vera("Alex", "sag", "Hallo zusammen", null, null, null, null, "t");
        l.vera("Alex", "geh", null, "world_baumeister_erde", "100", "", "-20", "t");
        l.build("Alex", "world", "5", "boden", "7", "S", "eine riesige Burg mit Graben", "t");
        l.build("", "world", "5", "70", "7", "n", "ein Turm", "t");
        assertEquals(List.of("bm vera Alex komm", "bm vera Alex sag Hallo zusammen",
                "bm vera Alex geh world_baumeister_erde 100 boden -20",
                "bm vera Alex bau world 5 boden 7 s eine riesige Burg mit Graben",
                "bm bauenbei world 5 70 7 n ein Turm"), sent);
        sent.clear();
        // Alles, womit sich ein zweiter Befehl oder ein fremder Befehl einschleusen ließe.
        assertThrows(Dashboard.UserError.class, () -> l.vera("Alex", "sag", "x\nop Mallory", null, null, null, null, "t"));
        assertThrows(Dashboard.UserError.class, () -> l.vera("Alex", "sag", "/op Mallory", null, null, null, null, "t"));
        assertThrows(Dashboard.UserError.class, () -> l.vera("Alex x", "komm", null, null, null, null, null, "t"));
        assertThrows(Dashboard.UserError.class, () -> l.vera("Alex", "dismiss", null, null, null, null, null, "t"));
        assertThrows(Dashboard.UserError.class, () -> l.build("", "world;op", "1", "boden", "1", "s", "x", "t"));
        assertThrows(Dashboard.UserError.class, () -> l.build("", "world", "1 2", "boden", "1", "s", "x", "t"));
        assertThrows(Dashboard.UserError.class, () -> l.build("", "world", "1", "boden", "1", "nordost", "x", "t"));
        assertThrows(Dashboard.UserError.class, () -> l.build("", "world", "99999999", "boden", "1", "s", "x", "t"));
        assertThrows(Dashboard.UserError.class, () -> l.build("", "world", "1", "boden", "1", "s", "a".repeat(301),
                "t"));
        assertTrue(sent.isEmpty(), "nichts davon erreicht die Konsole: " + sent);
        assertEquals("world 1 320 2", BaumeisterLink.place("world", "1", "9000", "2"), "Höhe geklemmt");
    }
}
