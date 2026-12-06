package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Parser für /proc, systemctl, apt, RCON-Antworten und das Server-Log. */
class ReadersTest {

    @TempDir
    Path dir;

    @Test
    void cpuMeminfoAndNetDevAreParsed() {
        HostStats.CpuTimes c = HostStats.parseCpu("cpu  100 0 50 800 50 0 0 0 0 0");
        assertEquals(150, c.busy());
        assertEquals(1000, c.total());
        assertEquals(null, HostStats.parseCpu("intr 1 2 3"));
        Map<String, Long> m = HostStats.parseMeminfo(List.of("MemTotal:        7706908 kB",
                "MemAvailable:    1017856 kB", "HugePages_Total:       0"));
        assertEquals(7706908L, m.get("MemTotal"));
        assertEquals(0L, m.get("HugePages_Total"));
        long[] n = HostStats.parseNetDev(List.of(
                "Inter-|   Receive                                                |  Transmit",
                " face |bytes    packets errs drop fifo frame compressed multicast|bytes    packets errs drop",
                "    lo: 999 1 0 0 0 0 0 0 999 1 0 0 0 0 0 0",
                "enp2s0: 1000 10 0 0 0 0 0 0 2000 20 0 0 0 0 0 0",
                "  wlo1: 5 1 0 0 0 0 0 0 7 1 0 0 0 0 0 0"));
        assertArrayEquals(new long[] {1005, 2007}, n, "lo zählt nicht");
    }

    @Test
    void hostStatsComputesCpuPercentFromTwoSamples() throws IOException {
        Path proc = dir.resolve("proc");
        Files.createDirectories(proc.resolve("net"));
        Files.writeString(proc.resolve("stat"), "cpu  100 0 0 900 0 0 0 0 0 0\n");
        Files.writeString(proc.resolve("meminfo"), "MemTotal: 1000 kB\nMemAvailable: 250 kB\n");
        Files.writeString(proc.resolve("net/dev"), "x\ny\neth0: 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0\n");
        HostStats s = new HostStats(proc, dir.resolve("sys"), List.of(dir));
        s.sample(0);
        Files.writeString(proc.resolve("stat"), "cpu  130 0 0 970 0 0 0 0 0 0\n");
        Files.writeString(proc.resolve("net/dev"), "x\ny\neth0: 5000 0 0 0 0 0 0 0 1000 0 0 0 0 0 0 0\n");
        s.sample(5000);
        Map<String, Object> snap = s.snapshot();
        assertEquals(30.0, snap.get("cpu_prozent"), "30 von 100 Takten belegt");
        assertEquals(1000L, snap.get("netz_rx_s"));
        assertEquals(200L, snap.get("netz_tx_s"));
        assertEquals(1000L * 1024, snap.get("ram_gesamt"));
        List<?> verlauf = (List<?>) snap.get("verlauf");
        assertEquals(2, verlauf.size());
        assertEquals(75.0, ((List<?>) verlauf.get(1)).get(2), "RAM belegt 75 %");
    }

    @Test
    void systemctlShowBlocksAreSplit() {
        String out = "Id=minecraft.service\nActiveState=active\nSubState=running\nMemoryCurrent=6123456789\n\n"
                + "Id=minecraft-backup.timer\nActiveState=active\nNextElapseUSecRealtime=@1765078200\n";
        List<Map<String, String>> l = Dashboard.parseShow(out);
        assertEquals(2, l.size());
        assertEquals("running", l.get(0).get("SubState"));
        assertEquals("@1765078200", l.get(1).get("NextElapseUSecRealtime"));
    }

    @Test
    void aptListAndTpsAndPlayerListAreParsed() {
        String apt = "WARNING: apt does not have a stable CLI interface. Use with caution in scripts.\n\n"
                + "Listing...\n"
                + "openssl/stable-security 3.5.1-1+deb13u2 amd64 [upgradable from: 3.5.1-1+deb13u1]\n"
                + "tzdata/stable-updates 2026b-0+deb13u1 all [upgradable from: 2026a-0+deb13u1]\n";
        List<Map<String, String>> p = Dashboard.parseApt(apt);
        assertEquals(2, p.size());
        assertEquals(Map.of("name", "openssl", "neu", "3.5.1-1+deb13u2", "alt", "3.5.1-1+deb13u1"), p.get(0));
        assertEquals(List.of(20.0, 19.98, 20.0), Dashboard.parseTps("TPS from last 1m, 5m, 15m: 20.0, 19.98, *20.0"));
        assertEquals(List.of(), Dashboard.parseTps("Unknown command"));
        // dev01 spricht deutsch: Dezimalkomma (gemessen 2026-12-06).
        assertEquals(List.of(20.0, 19.5, 20.0), Dashboard.parseTps("TPS from last 1m, 5m, 15m: 20,0, 19,5, *20,0\n"));
        assertEquals(List.of("Alex", "Steve"),
                Dashboard.parseList("There are 2 of a max of 50 players online: Alex, Steve"));
        assertEquals(List.of("Alex", "Steve", ".Bedrock"), Dashboard.parseList(
                "Es sind 3 von maximal 50 Spielern online.\nadmin: [AFK]Alex\ndefault: Steve, ~.Bedrock\n"));
        assertEquals(List.of(), Dashboard.parseList("Es sind 0 von maximal 50 Spielern online.\n"));
    }

    @Test
    void chatTextLosesControlAndColorCharacters() {
        assertEquals("Hallo Welt", Dashboard.cleanChat("Hallo§c Welt\n"));
        assertEquals(200, Dashboard.cleanChat("x".repeat(500)).length());
        assertEquals("", Dashboard.cleanChat("\u0000\u0007"));
    }

    @Test
    void logTailReturnsOnlyWholeLinesAndFollowsRotation() throws IOException {
        Path log = dir.resolve("latest.log");
        Files.writeString(log, "eins\nzwei\ndrei ohne Ende", StandardCharsets.UTF_8);
        LogTail.Chunk a = LogTail.read(log, -1);
        assertEquals(List.of("eins", "zwei"), a.lines());
        assertTrue(a.reset());
        assertEquals("eins\nzwei\n".length(), a.offset());

        Files.writeString(log, "\nvier\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        LogTail.Chunk b = LogTail.read(log, a.offset());
        assertEquals(List.of("drei ohne Ende", "vier"), b.lines());
        assertFalse(b.reset());

        // Paper legt latest.log beim Start neu an: Datei kürzer als der Versatz → von vorn.
        Files.writeString(log, "neu\n", StandardCharsets.UTF_8);
        LogTail.Chunk c = LogTail.read(log, b.offset());
        assertTrue(c.reset());
        assertEquals(List.of("neu"), c.lines());
        assertEquals(List.of(), LogTail.read(dir.resolve("fehlt.log"), -1).lines());
    }

    @Test
    void logTailCapsHugeGapsAndStartsAtLineBoundary() throws IOException {
        Path log = dir.resolve("gross.log");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 20_000; i++) {
            b.append("Zeile ").append(i).append(" äöü\n");
        }
        Files.writeString(log, b, StandardCharsets.UTF_8);
        LogTail.Chunk c = LogTail.read(log, 0);
        assertTrue(c.reset(), "Lücke über MAX_CHUNK: Seite beginnt neu statt Zeilen zu verschweigen");
        assertEquals(LogTail.MAX_LINES, c.lines().size());
        assertEquals("Zeile 19999 äöü", c.lines().get(c.lines().size() - 1));
        assertTrue(c.lines().get(0).startsWith("Zeile "), "keine halbe Zeile am Anfang");
    }
}
