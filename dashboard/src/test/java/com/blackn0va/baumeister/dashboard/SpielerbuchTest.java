package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Spielerbuch 2026-12-06: Profile aus Vanilla-Statistik, Fortschritten, usercache und Essentials. */
class SpielerbuchTest {

    @TempDir
    Path dir;

    private static final String A = "0d7f3aa9-c414-49d1-84e9-171a69f6a430";
    private static final String B = "1d389d72-25f0-4e26-9cea-c7d80bcf13fd";

    private void world() throws Exception {
        Path st = dir.resolve("world/players/stats");
        Path adv = dir.resolve("world/players/advancements");
        Path ess = dir.resolve("plugins/Essentials/userdata");
        Files.createDirectories(st);
        Files.createDirectories(adv);
        Files.createDirectories(ess);
        Files.writeString(st.resolve(A + ".json"), "{\"stats\":{\"minecraft:custom\":{\"minecraft:play_time\":72000,"
                + "\"minecraft:deaths\":3,\"minecraft:walk_one_cm\":150000,\"minecraft:aviate_one_cm\":50000,"
                + "\"minecraft:mob_kills\":9},\"minecraft:mined\":{\"minecraft:stone\":40,\"minecraft:dirt\":60},"
                + "\"minecraft:killed_by\":{\"minecraft:creeper\":2}},\"DataVersion\":4700}");
        Files.writeString(st.resolve(B + ".json"), "{\"stats\":{\"minecraft:custom\":{\"minecraft:play_time\":20}}}");
        Files.writeString(st.resolve("kaputt.json"), "{");
        Files.writeString(adv.resolve(A + ".json"), "{\"minecraft:story/root\":{\"done\":true},"
                + "\"minecraft:recipes/misc/x\":{\"done\":true},\"minecraft:story/mine_stone\":{\"done\":false},"
                + "\"DataVersion\":4700}");
        Files.writeString(dir.resolve("usercache.json"), "[{\"uuid\":\"" + A + "\",\"name\":\"Blackkn0va\"}]");
        Files.writeString(dir.resolve("ops.json"), "[{\"uuid\":\"" + A + "\",\"name\":\"Blackkn0va\",\"level\":4}]");
        Files.writeString(dir.resolve("banned-players.json"), "[{\"uuid\":\"" + B + "\"}]");
        Files.writeString(ess.resolve(A + ".yml"), String.join("\n", "timestamps:", "  logout: 1796561378370",
                "  login: 1796560666624", "money: '1000000'", "ip-address: 192.0.2.44", "logoutlocation:",
                "  world-name: plotwelt", "  x: -75.8", "  y: 65.0", "  z: -81.1", "lastlocation:",
                "  world-name: world", "  x: 1.0", "  z: 2.0", ""));
    }

    @Test
    void profilesComeFromStatsAndEssentialsWithoutIp() throws Exception {
        world();
        TestClock clock = new TestClock(Instant.parse("2026-12-06T12:00:00Z"));
        Spielerbuch b = new Spielerbuch(dir, clock);
        List<Map<String, Object>> all = b.all();
        assertEquals(2, all.size(), "kaputte Datei übersprungen");
        Map<String, Object> a = all.get(0);
        assertEquals("Blackkn0va", a.get("name"), "nach Spielzeit sortiert, Name aus usercache");
        assertEquals(3600L, a.get("spielzeit_s"));
        assertEquals(2.0, a.get("strecke_km"));
        assertEquals(100L, a.get("abgebaut"));
        assertEquals(1L, a.get("fortschritte"), "Rezepte und Unfertiges zählen nicht");
        assertEquals(true, a.get("op"));
        assertEquals(1000000.0, a.get("geld"));
        assertEquals(1796561378370L, a.get("zuletzt_ms"));
        assertEquals(Map.of("welt", "plotwelt", "x", -76L, "y", 65L, "z", -81L), a.get("ort"),
                "Ort beim Abmelden, nicht lastlocation");
        assertFalse(Json.write(all).contains("192.0.2.44"), "IP nie ausgeben");
        assertEquals(true, all.get(1).get("gebannt"));
        assertEquals(B.substring(0, 8), all.get(1).get("name"), "ohne usercache: Kurzkennung");
        Map<String, Object> d = b.detail(A);
        assertEquals(List.of("dirt", 60L), ((List<?>) d.get("abgebaut_top")).get(0));
        assertEquals(List.of("creeper", 2L), ((List<?>) d.get("getötet_von")).get(0));
        assertThrows(Dashboard.UserError.class, () -> b.detail("../../etc/passwd"));
        assertThrows(Dashboard.UserError.class, () -> b.detail("00000000-0000-0000-0000-000000000000"));
        Files.delete(dir.resolve("world/players/stats/" + B + ".json"));
        assertEquals(2, b.all().size(), "30 s zwischengespeichert");
        clock.advance(Duration.ofSeconds(31));
        assertEquals(1, b.all().size());
        assertTrue(Json.write(b.all()).contains("Blackkn0va"));
    }
}
