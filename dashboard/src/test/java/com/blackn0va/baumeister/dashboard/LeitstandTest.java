package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Leitstand 2026-12-06: Weltkarte aus Minikarten-Dateien, Ereignisse aus dem Log, Verlauf. */
class LeitstandTest {

    @TempDir
    Path dir;

    /** Gepackt wie OverviewStore.pack im Plugin: PRESENT | (Höhe + 32768) &lt;&lt; 8 | Grundfarbe. */
    private static int pack(int base, int height) {
        return (1 << 24) | ((height + 32768) << 8) | base;
    }

    private static byte[] regionFile(int[] data) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(b))) {
            out.writeInt(Weltkarte.MAGIC);
            out.writeInt(data.length);
            for (int v : data) {
                out.writeInt(v);
            }
        }
        return b.toByteArray();
    }

    /** Index der Stichprobe für Punkt (px, pz) – wie Weltkarte.at, hier unabhängig hingeschrieben. */
    private static int index(int px, int pz) {
        int chunkX = px / 4;
        int chunkZ = pz / 4;
        return (chunkZ * 32 + chunkX) * 16 + (pz % 4) * 4 + (px % 4);
    }

    @Test
    void regionRendersVanillaPaletteBytesWithSlopeShading() throws Exception {
        int[] data = new int[32 * 32 * 16];
        data[index(0, 0)] = pack(1, 64);   // Gras, oben ohne Nachbar
        data[index(0, 1)] = pack(1, 70);   // höher als nördlich → hell
        data[index(0, 2)] = pack(1, 60);   // tiefer → dunkel
        data[index(5, 7)] = pack(11 | 0x80, 64); // Straße auf Stein → weiß (8)
        Path w = dir.resolve("mc/plugins/Baumeister/minikarte/world");
        Files.createDirectories(w);
        Files.write(w.resolve("r.-1.2.bin.gz"), regionFile(data));
        Weltkarte k = new Weltkarte(dir.resolve("mc"));
        assertEquals(List.of("world"), k.worlds());
        assertArrayEquals(new int[] {-1, 2}, k.regions("world").get(0));
        byte[] img = k.regionImage("world", -1, 2);
        assertEquals(128 * 128, img.length);
        assertEquals(1 * 4 + 1, img[0]);
        assertEquals(1 * 4 + 2, img[128]);
        assertEquals(1 * 4 + 0, img[256]);
        assertEquals(8 * 4 + 1, img[7 * 128 + 5]);
        assertEquals(0, img[128 * 128 - 1], "unbekannt bleibt 0 (durchsichtig)");
        assertThrows(Dashboard.UserError.class, () -> k.regionImage("../..", 0, 0));
        assertThrows(Dashboard.UserError.class, () -> k.regionImage("world", 9, 9));
        Files.write(w.resolve("r.0.0.bin.gz"), regionFile(new int[5]));
        assertThrows(IOException.class, () -> k.regionImage("world", 0, 0), "falsche Länge");
    }

    @Test
    void positionAndDimensionAnswersAreParsed() {
        assertArrayEquals(new double[] {12.5, 64.0, -3.25},
                Weltkarte.parsePos("Alex has the following entity data: [12.5d, 64.0d, -3.25d]"));
        assertNull(Weltkarte.parsePos("No entity was found"));
        // Am Weltrand, so gemessen auf dev01 am 2026-12-18:
        assertArrayEquals(new double[] {2.999987746371664E7, 76.76803258049618, 2.9999762705394674E7},
                Weltkarte.parsePos("Blackkn0va has the following entity data: [2.999987746371664E7d, "
                        + "76.76803258049618d, 2.9999762705394674E7d]"));
        assertArrayEquals(new double[] {-2.5E7, 5.0E-4, 1.0},
                Weltkarte.parsePos("x: [-2.5E7d, 5.0E-4d, 1.0d]"));
        assertEquals("world", Weltkarte.parseDimension("Alex has the following entity data: \"minecraft:overworld\""));
        assertEquals("stadtwelt", Weltkarte.parseDimension("x: \"minecraft:stadtwelt\""));
        assertEquals("world_nether", Weltkarte.parseDimension("x: \"minecraft:the_nether\""));
        // Datapack-Dimensionen des Plugins (Meldung 2026-12-07: am Grand Canyon nicht auf der Karte): Bukkit nennt
        // sie <Hauptwelt>_<namensraum>_<pfad> – so heißen auch die Minikarten-Ordner.
        assertEquals("world_baumeister_erde",
                Weltkarte.parseDimension("Blackkn0va has the following entity data: \"baumeister:erde\""));
        assertEquals("world_baumeister_gelaende", Weltkarte.parseDimension("x: \"baumeister:gelaende\""));
        assertEquals("welt_baumeister_erde", Weltkarte.parseDimension("x: \"baumeister:erde\"", "welt"));
        assertEquals("welt", Weltkarte.parseDimension("x: \"minecraft:overworld\"", "welt"));
        assertEquals("welt_the_end", Weltkarte.parseDimension("x: \"minecraft:the_end\"", "welt"));
    }

    @Test
    void mainWorldComesFromServerProperties() throws Exception {
        assertEquals("world", Weltkarte.mainWorld(dir), "ohne Datei: Vorgabe");
        Files.writeString(dir.resolve("server.properties"), "motd=x\nlevel-name=welt\n");
        assertEquals("welt", Weltkarte.mainWorld(dir));
        Files.writeString(dir.resolve("server.properties"), "level-name=../../etc\n");
        assertEquals("world", Weltkarte.mainWorld(dir), "ungültiger Name: Vorgabe");
    }

    @Test
    void logLinesBecomeEventsAndOldLinesAreSkipped() throws Exception {
        TestClock clock = new TestClock(Instant.parse("2026-12-06T12:00:00Z"));
        Path log = dir.resolve("latest.log");
        Files.writeString(log, "[10:00:00] [Server thread/INFO]: Alt joined the game\n");
        Ereignisse e = new Ereignisse(clock, log);
        e.poll();
        assertEquals(0, e.since(0, 100).size(), "beim Start keine alten Meldungen");
        Files.writeString(log, String.join("\n",
                "[12:00:01] [Server thread/INFO]: Alex joined the game",
                "[12:00:02] [Async Chat Thread - #0/INFO]: [Not Secure] <Alex> Hallo §cWelt",
                "[12:00:03] [Server thread/INFO]: Alex left the game",
                "[12:00:04] [Server thread/ERROR]: Fehler im Baumeister",
                "[12:00:05] [Server thread/ERROR]: [PlotSquared] egal",
                "[12:00:06] [Server thread/WARN]: Can't keep up! Is the server overloaded? Running 2500ms behind",
                "[12:00:07] [Server thread/INFO]: Done (44.777s)! For help, type \"help\"",
                "[12:00:08] [Server thread/INFO]: irgendwas") + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.APPEND);
        e.poll();
        List<Map<String, Object>> ev = e.since(0, 100);
        assertEquals(List.of("betreten", "chat", "verlassen", "fehler", "last", "start"),
                ev.stream().map(x -> x.get("art")).toList());
        assertEquals("Alex: Hallo Welt", ev.get(1).get("text"), "Farbcodes raus");
        assertTrue(((String) ev.get(5).get("text")).contains("44,777"));
        assertEquals(2, e.since((Long) ev.get(3).get("id"), 100).size());
        for (int i = 0; i < Ereignisse.KEEP + 10; i++) {
            e.add("aktion", "x" + i, "aktion");
        }
        assertEquals(Ereignisse.KEEP, e.since(0, 10_000).size(), "Ringpuffer begrenzt");
    }

    @Test
    void metricsCompressToFewPointsKeepPeakPlayersAndSurviveRestart() throws Exception {
        Path f = dir.resolve("m.txt");
        Metriken m = new Metriken(f);
        long t0 = Instant.parse("2026-12-06T00:00:00Z").toEpochMilli();
        for (int i = 0; i < 1440; i++) {
            m.record(new Metriken.Point(t0 + i * 60_000L, 10, 50, i == 700 ? 7 : 0, 20));
        }
        List<Object> day = m.query(t0 + 1440 * 60_000L, 1440);
        assertTrue(day.size() <= Metriken.MAX_POINTS, "verdichtet: " + day.size());
        assertTrue(day.stream().anyMatch(p -> ((List<?>) p).get(3).equals(7.0)), "kurzer Besuch bleibt sichtbar");
        assertEquals(60, m.query(t0 + 1440 * 60_000L, 60).size());
        m.save();
        Metriken again = new Metriken(f);
        assertEquals(1440, again.size());
        Files.writeString(f, "kaputt\n1;2;3\n" + t0 + ";1;2;3;4\n");
        assertEquals(1, new Metriken(f).size(), "kaputte Zeilen übersprungen");
        Metriken full = new Metriken(dir.resolve("voll.txt"));
        for (int i = 0; i < Metriken.KEEP + 5; i++) {
            full.record(new Metriken.Point(i, 1, 1, 1, 1));
        }
        assertEquals(Metriken.KEEP, full.size());
        assertEquals(0, m.query(t0 + Duration.ofDays(30).toMillis(), 60).size());
    }
}
