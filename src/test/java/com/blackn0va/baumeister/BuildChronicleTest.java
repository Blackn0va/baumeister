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
}
