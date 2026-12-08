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

/** Grief-Wache (2026-12-09): Datei des Plugins lesen, nur feste Befehle an RCON. */
class SchutzTest {

    @TempDir
    Path dir;

    private final List<String> sent = new ArrayList<>();

    private Schutz schutz() {
        return new Schutz(dir, new TestClock(Instant.ofEpochMilli(10_000)), c -> {
            sent.add(c);
            return "";
        });
    }

    @Test
    void readsThePluginReport() throws Exception {
        Schutz s = schutz();
        assertEquals(false, s.status().get("vorhanden"));
        Files.createDirectories(dir.resolve("plugins/Baumeister"));
        Files.writeString(dir.resolve(Schutz.FILE), "{\"zeit_ms\":4000,\"stunden\":24,\"dauer_ms\":481,\"spieler\":["
                + "{\"name\":\"Alex\",\"abgebaut\":120,\"gesetzt\":30,\"orte\":[]}]}");
        Map<String, Object> m = s.status();
        assertEquals(true, m.get("vorhanden"));
        assertEquals(6L, m.get("alter_s"));
        assertEquals(24L, m.get("stunden"));
    }

    @Test
    void buildsFixedCommandsOnly() throws Exception {
        Schutz s = schutz();
        s.evaluate("24", "t");
        assertTrue(s.revert("rollback", "Alex", "6", "t").contains("Neu auswerten"));
        s.revert("restore", ".Bedrock_1", "720", "t");
        assertEquals(List.of("bm protokoll 24", "co rollback u:Alex t:6h r:#global",
                "co restore u:.Bedrock_1 t:720h r:#global"), sent);
    }

    @Test
    void rejectsEverythingElse() {
        Schutz s = schutz();
        assertThrows(Dashboard.UserError.class, () -> s.evaluate("0", "t"));
        assertThrows(Dashboard.UserError.class, () -> s.evaluate("721", "t"));
        assertThrows(Dashboard.UserError.class, () -> s.evaluate("1 r:#global", "t"));
        assertThrows(Dashboard.UserError.class, () -> s.revert("purge", "Alex", "1", "t"));
        assertThrows(Dashboard.UserError.class, () -> s.revert("rollback", "Alex r:#global t:99999h", "1", "t"));
        assertThrows(Dashboard.UserError.class, () -> s.revert("rollback", "#water", "1", "t"));
        assertThrows(Dashboard.UserError.class, () -> s.revert("rollback", "Alex", "", "t"));
        assertTrue(sent.isEmpty());
    }
}
