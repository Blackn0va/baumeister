package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Runde 2026-12-08 (spät): Weltsteuerung, Erreichbarkeit von außen (ohne Netz), Heatmap, Tageswerte. */
class WeltTest {

    @TempDir
    Path dir;

    private final List<String> sent = new ArrayList<>();

    /** Antwortet wie Paper 26.2: snake_case-Regeln bekannt, alte camelCase-Namen und do_fire_tick nicht. */
    private Welt welt() {
        return new Welt(c -> {
            sent.add(c);
            if (c.startsWith("gamerule ") && c.split(" ").length == 2) {
                String n = c.substring(9);
                return n.equals("do_fire_tick") || n.equals("locator_bar") ? "Incorrect argument for command"
                        : "Gamerule " + n + " is currently set to: " + (n.equals("random_tick_speed") ? "3" : "true");
            }
            return "ok";
        });
    }

    @Test
    void onlyRulesTheServerKnowsAreShownAndValuesAreChecked() throws Exception {
        Welt w = welt();
        List<Map<String, Object>> r = w.rules();
        assertEquals(Welt.REGELN.size() - 1, r.size(), "locator_bar kennt dieser Server nicht – fällt weg");
        assertTrue(r.stream().anyMatch(x -> x.get("name").equals("random_tick_speed") && x.get("wert").equals("3")));
        sent.clear();
        w.setRule("keep_inventory", "true", "t");
        w.setRule("players_sleeping_percentage", " 50 ", "t");
        w.time("mittag", "t");
        w.weather("gewitter", "t");
        assertEquals(List.of("gamerule keep_inventory true", "gamerule players_sleeping_percentage 50",
                "minecraft:time set noon", "minecraft:weather thunder"), sent);
        sent.clear();
        assertThrows(Dashboard.UserError.class, () -> w.setRule("op_everyone", "true", "t"), "nicht freigegeben");
        assertThrows(Dashboard.UserError.class, () -> w.setRule("keep_inventory", "true; op x", "t"));
        assertThrows(Dashboard.UserError.class, () -> w.setRule("random_tick_speed", "1000", "t"));
        assertThrows(Dashboard.UserError.class, () -> w.time("ewig", "t"));
        assertThrows(Dashboard.UserError.class, () -> w.weather("schnee", "t"));
        assertTrue(sent.isEmpty(), "nichts davon erreicht die Konsole: " + sent);
    }

    @Test
    void routerComesFromTheRoutingTableAndCgnatIsNoPublicAddress() throws Exception {
        Path route = dir.resolve("route");
        // Standardroute über 192.0.2.1 (Dokumentationsnetz): Gateway als Hex in umgekehrter Bytefolge.
        Files.writeString(route, "Iface\tDestination\tGateway \tFlags\tRefCnt\tUse\tMetric\tMask\n"
                + "enp2s0\t0002000A\t00000000\t0001\t0\t0\t1003\t00FFFFFF\n"
                + "enp2s0\t00000000\t010200C0\t0003\t0\t0\t1003\t00000000\n");
        assertEquals("192.0.2.1", Aussen.gateway(route));
        Files.writeString(route, "Iface\tDestination\tGateway\n");
        assertNull(Aussen.gateway(route), "ohne Standardroute kein Router");
        assertTrue(Aussen.publicV4("198.51.100.7"));
        for (String no : List.of("100.64.1.2", "100.127.0.1", "10.1.2.3", "192.168.178.1", "172.20.0.1", "x")) {
            assertFalse(Aussen.publicV4(no), no);
        }
    }

    @Test
    void heatmapCountsMovementPerFieldAndTodayCountsSinceMidnight() throws Exception {
        Spuren s = new Spuren(null);
        long t = Instant.parse("2026-12-08T20:00:00Z").toEpochMilli();
        for (int i = 0; i < 10; i++) {
            s.record(t + i * 15_000L, List.of(Map.of("name", "Alex", "welt", "world", "x", 3 * i, "y", 64, "z", 5)));
        }
        s.record(t, List.of(Map.of("name", "Bea", "welt", "world_nether", "x", 0, "y", 64, "z", 0)));
        Map<String, Object> h = s.heat("world", t + 200_000, 3_600_000, 16);
        assertEquals(10, h.get("punkte"), "nur diese Welt");
        assertEquals(List.of(List.of(0, 0, 6), List.of(1, 0, 4)), h.get("felder"), "x 0..15 → Feld 0, 18..27 → Feld 1");
        assertEquals(List.of("Alex"), s.namesSince(t + 100_000));

        Metriken m = new Metriken(dir.resolve("m.txt"));
        long yesterday = Instant.parse("2026-12-07T23:50:00Z").toEpochMilli();
        m.record(new Metriken.Point(yesterday, 10, 20, 9, 20));
        m.record(new Metriken.Point(t, 10, 20, 2, 19));
        m.record(new Metriken.Point(t + 60_000, 30, 20, 0, 20));
        Map<String, Object> d = m.today(t + 120_000, ZoneOffset.UTC);
        assertEquals(2L, d.get("spitze_spieler"), "die 9 von gestern zählen nicht");
        assertEquals(1, d.get("minuten_mit_spielern"));
        assertEquals(19.5, d.get("tps_mittel"));
    }
}
