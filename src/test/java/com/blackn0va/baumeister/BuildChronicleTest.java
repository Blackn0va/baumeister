package com.blackn0va.baumeister;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Bauchronik fürs Dashboard (2026-12-08): neueste zuerst, begrenzt, Rechner aus computedBy. */
class BuildChronicleTest {

    @AfterEach
    void clear() {
        BuildChronicle.clear();
    }

    @Test
    void keepsTheNewestThirtyAndNamesWhoComputed() {
        for (int i = 0; i < 40; i++) {
            BuildChronicle.add(i, "Alex", "Turm " + i, "gebaut", 100 + i, null, BuildChronicle.source(""));
        }
        List<Map<String, Object>> l = BuildChronicle.list();
        assertEquals(BuildChronicle.KEEP, l.size());
        assertEquals("Turm 39", l.get(0).get("auftrag"), "neueste zuerst");
        assertEquals("lokal", l.get(0).get("rechner"));
        assertEquals("claude", BuildChronicle.source(ClaudeRoute.COMPUTED_BY));
        assertEquals("knoten:gpu-pc", BuildChronicle.source("gpu-pc"));
        BuildChronicle.add(1, "Alex", "x".repeat(500), "abgesagt", 0, null, "");
        assertTrue(((String) BuildChronicle.list().get(0).get("auftrag")).length() <= 161, "Auftrag gekürzt");
    }

    @Test
    void survivesARestartWithWholeNumbers(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        BuildChronicle.add(1_796_766_534_390L, "Alex", "Kathedrale", "gebaut", 266_761, null, "claude");
        java.nio.file.Path f = dir.resolve("dashboard-chronik.json");
        java.nio.file.Files.writeString(f, BuildChronicle.json());
        BuildChronicle.clear();
        BuildChronicle.load(f);
        Map<String, Object> e = BuildChronicle.list().get(0);
        assertEquals(1_796_766_534_390L, e.get("zeit_ms"), "ganze Zahl, kein Exponent");
        assertEquals(266_761L, e.get("blöcke"));
        assertEquals("claude", e.get("rechner"));
        assertTrue(BuildChronicle.json().contains("1796766534390"), BuildChronicle.json());
        java.nio.file.Files.writeString(f, "{kaputt");
        BuildChronicle.load(f);
        assertEquals(1, BuildChronicle.list().size(), "kaputte Datei ändert nichts");
    }
}
