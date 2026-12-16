package com.blackn0va.baumeister;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/** Wartungsmodus ohne Bukkit: wer hinein darf, Übergänge, Texte und das strenge Lesen der Datei. */
class MaintenanceTest {

    private static final UUID OP = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID GAST = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final long T0 = 1_765_886_400_000L;

    @Test
    void withoutMaintenanceEveryoneEntersAndWithItOnlyOperatorsAndTheList() {
        Maintenance.State off = Maintenance.State.OFF;
        assertTrue(Maintenance.mayEnter(off, "Gast", GAST, Set.of()));
        Maintenance.State on = Maintenance.on(off, "Update", T0, "Konsole", List.of("Heiko"));
        assertTrue(on.on());
        assertFalse(Maintenance.mayEnter(on, "Gast", GAST, Set.of(OP)), "weder Op noch auf der Liste");
        assertTrue(Maintenance.mayEnter(on, "Chef", OP, Set.of(OP)), "Operator");
        assertTrue(Maintenance.mayEnter(on, "heiko", GAST, Set.of()), "Liste ohne Groß/Klein");
        assertTrue(Maintenance.mayEnter(on, "HEIKO", GAST, Set.of()));
        assertFalse(Maintenance.mayEnter(on, null, null, Set.of(OP)), "ohne Namen und Kennung niemand");
        assertFalse(Maintenance.mayEnter(on, "Heiko2", GAST, Set.of()), "kein Teilwort-Treffer");
    }

    @Test
    void turningOnAgainOnlyChangesTheReasonAndKeepsTheStart() {
        Maintenance.State a = Maintenance.on(Maintenance.State.OFF, "Update", T0, "Heiko", List.of("Heiko"));
        Maintenance.State b = Maintenance.on(a, "dauert länger", T0 + 3_600_000, "Konsole", List.of());
        assertEquals(T0, b.sinceMs(), "eine lange Wartung sieht nach neuem Grund nicht frisch aus");
        assertEquals("dauert länger", b.reason());
        assertEquals(Set.of("heiko"), b.allowed(), "die Liste bleibt");
        Maintenance.State off = Maintenance.off(b);
        assertFalse(off.on());
        assertEquals(Set.of("heiko"), off.allowed(), "die Liste bleibt für das nächste Mal");
        assertEquals("", off.reason());
    }

    @Test
    void reasonIsCleanedShortenedAndHasADefault() {
        assertEquals(Maintenance.DEFAULT_REASON, Maintenance.cleanReason(null));
        assertEquals(Maintenance.DEFAULT_REASON, Maintenance.cleanReason("   "));
        assertEquals("Update rot", Maintenance.cleanReason("§cUpdate §lrot\u0007"), "keine Farbcodes, keine Steuerzeichen");
        assertEquals(Maintenance.MAX_REASON, Maintenance.cleanReason("x".repeat(500)).length());
        assertFalse(Maintenance.kickText(Maintenance.on(Maintenance.State.OFF, "§4böse\nZeile", T0, "x", List.of()))
                .contains("§4"), "der Grund bringt keine eigene Farbe in den Trenn-Text");
    }

    @Test
    void textsNameTheReasonButNotTheDefaultTwice() {
        Maintenance.State s = Maintenance.on(Maintenance.State.OFF, "Update auf 26.3", T0, "Heiko", List.of());
        assertTrue(Maintenance.kickText(s).contains("Grund: Update auf 26.3"));
        assertTrue(Maintenance.motd(s).contains("Wartungsmodus") && Maintenance.motd(s).contains("Update auf 26.3"));
        Maintenance.State d = Maintenance.on(Maintenance.State.OFF, "", T0, "Heiko", List.of());
        assertFalse(Maintenance.kickText(d).contains("Grund:"), "ohne eigenen Grund kein „Grund: Wartungsarbeiten“");
        assertTrue(Maintenance.describe(s, T0 + 12 * 60_000, 3).contains("seit 12 min"));
        assertTrue(Maintenance.describe(s, T0, 3).contains("Abgewiesen: 3"));
        assertTrue(Maintenance.describe(Maintenance.State.OFF, T0, 0).startsWith("Wartungsmodus aus"));
    }

    @Test
    void durationInWords() {
        assertEquals("unter 1 min", Maintenance.duration(59_000));
        assertEquals("unter 1 min", Maintenance.duration(-5), "Uhr zurückgestellt: nie negativ");
        assertEquals("12 min", Maintenance.duration(12 * 60_000));
        assertEquals("3 h 5 min", Maintenance.duration(185 * 60_000L));
        assertEquals("2 h", Maintenance.duration(120 * 60_000L));
        assertEquals("2 Tage 3 h", Maintenance.duration(51 * 3_600_000L));
    }

    @Test
    void allowAndDenyValidateNamesAndRespectTheLimit() {
        Maintenance.State s = Maintenance.State.OFF;
        assertNull(Maintenance.allow(s, "a b"), "kein Spielername");
        assertNull(Maintenance.allow(s, "../etc"));
        assertNull(Maintenance.allow(s, null));
        Maintenance.State one = Maintenance.allow(s, "Lotte");
        assertEquals(Set.of("lotte"), one.allowed());
        assertSame(one, Maintenance.allow(one, "LOTTE"), "schon da: unverändert");
        assertEquals(Set.of(".bedrock", "lotte"), Maintenance.allow(one, ".Bedrock").allowed(), "Bedrock-Name von Geyser");
        assertEquals(Set.of(), Maintenance.deny(one, "lotte").allowed());
        assertEquals(one.allowed(), Maintenance.deny(one, "fremd").allowed());
        Maintenance.State full = s;
        for (int i = 0; i < Maintenance.MAX_ALLOWED; i++) {
            full = Maintenance.allow(full, "spieler" + i);
        }
        assertEquals(Maintenance.MAX_ALLOWED, full.allowed().size());
        assertNull(Maintenance.allow(full, "einer_zu_viel"), "Liste voll");
        assertEquals(Maintenance.MAX_ALLOWED, Maintenance.on(full, "x", T0, "y", List.of("noch_einer")).allowed().size(),
                "auch das Einschalten überfüllt die Liste nicht");
    }

    @Test
    void stateSurvivesTheFile() {
        Maintenance.State s = Maintenance.on(Maintenance.State.OFF, "Welt \"zurückspielen\"", T0, "RCON (Dashboard)",
                List.of("Heiko", ".Bedrock"));
        Maintenance.State back = Maintenance.parse(Maintenance.toJson(s));
        assertEquals(s, back);
        assertEquals(Maintenance.State.OFF, Maintenance.parse(Maintenance.toJson(Maintenance.State.OFF)));
        Maintenance.State offWithList = Maintenance.off(s);
        assertEquals(offWithList, Maintenance.parse(Maintenance.toJson(offWithList)));
        // Unbekannte Felder einer späteren Fassung stören nicht.
        assertTrue(Maintenance.parse("{\"an\":true,\"neu\":[1,2],\"grund\":\"x\"}").on());
    }

    /** Gegenprobe 2026-12-16: parse nachsichtig (fehlendes „an“ = aus) → dieser Test rot. */
    @Test
    void brokenFilesAreRejectedInsteadOfGuessed() {
        for (String bad : List.of("", "kein json", "[]", "{}", "{\"an\":\"ja\"}", "{\"an\":1}",
                "{\"an\":true,\"erlaubt\":\"heiko\"}", "{\"an\":true,\"erlaubt\":[\"a b\"]}",
                "{\"an\":true,\"erlaubt\":[{}]}", "{\"an\":true,\"seit_ms\":-1}", "{\"an\":true,\"seit_ms\":\"gestern\"}",
                "{\"an\":true,\"grund\":{}}", "{\"an\":true,\"grund\":null}", "{\"an\":true")) {
            assertThrows(IllegalArgumentException.class, () -> Maintenance.parse(bad), bad);
        }
        Maintenance.State closed = Maintenance.unreadable(T0);
        assertTrue(closed.on(), "unlesbar heißt zu");
        assertFalse(Maintenance.mayEnter(closed, "Heiko", GAST, Set.of()));
        assertTrue(Maintenance.mayEnter(closed, "Chef", OP, Set.of(OP)), "Operatoren kommen immer hinein");
    }
}
