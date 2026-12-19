package com.blackn0va.baumeister;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.blackn0va.baumeister.osm.CityModel;
import com.blackn0va.baumeister.osm.CityPlanner;
import com.blackn0va.baumeister.osm.OsmClient;
import com.blackn0va.baumeister.osm.OsmImport;
import com.sun.net.httpserver.HttpServer;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Etappenbau: Auslegung, Planen in Ausschnitten (echte OSM-Daten) und Rückgängig auf der Platte. */
class CityStagesTest {

    private static CityModel badKreuznach() throws Exception {
        try (InputStream in = CityStagesTest.class.getResourceAsStream("/osm/bad-kreuznach-120m.json")) {
            return OsmImport.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8), "Bad Kreuznach", 49.8451,
                    7.8676, 120);
        }
    }

    @Test
    void layoutCoversTheCircleExactlyOnceAndStartsInTheMiddle() {
        for (int radius : new int[] {120, 700, 2500}) {
            List<CityStages.Stage> stages = CityStages.layout(radius);
            assertEquals(0, stages.getFirst().cx());
            assertEquals(0, stages.getFirst().cz());
            for (int x = -radius; x <= radius; x += 37) {
                for (int z = -radius; z <= radius; z += 41) {
                    if ((long) x * x + (long) z * z > (long) radius * radius) {
                        continue;
                    }
                    int fx = x;
                    int fz = z;
                    long hits = stages.stream().filter(s -> s.clip().contains(fx, fz)).count();
                    assertEquals(1, hits, "Punkt " + x + "/" + z + " bei Radius " + radius);
                }
            }
        }
    }

    @Test
    void stageLiesInsideItsMapTile() {
        for (CityStages.Stage s : CityStages.layout(3000)) {
            int[] box = CityStages.tileBox(s.tileX(), s.tileZ());
            CityPlanner.Clip c = s.clip();
            assertTrue(c.x0() >= box[0] && c.x1() <= box[2] && c.z0() >= box[1] && c.z1() <= box[3],
                    "Etappe " + s.cx() + "/" + s.cz() + " ragt aus Kachel " + s.tileX() + "/" + s.tileZ());
        }
    }

    @Test
    void stagesStayTogetherPerMapTileSoEachTileIsLoadedOnce() {
        List<CityStages.Stage> stages = CityStages.layout(2500);
        Set<Long> finished = new HashSet<>();
        long current = Long.MIN_VALUE;
        for (CityStages.Stage s : stages) {
            long tile = ((long) s.tileX() << 32) ^ (s.tileZ() & 0xffffffffL);
            if (tile != current) {
                assertFalse(finished.contains(tile), "Kachel " + s.tileX() + "/" + s.tileZ() + " zweimal");
                finished.add(current);
                current = tile;
            }
        }
        assertEquals(1, CityStages.layout(150).stream().map(s -> s.tileX() + "/" + s.tileZ()).distinct().count());
    }

    /** Wunsch 2026-12-19: Fläche um x 5402 z 387, Radius 1000, neben Ingolstadt bei x 4000 z 0 → Versatz 1402/387. */
    private static final CityStages.Extension EAST = new CityStages.Extension(1402, 387, 1000);

    @Test
    void extensionTakesWholeSquaresOfTheCitysGridAroundTheChosenArea() {
        List<CityStages.Stage> stages = CityStages.layout(EAST);
        // x 402 … 2401 liegt in den Quadraten 2 … 9, z −613 … 1386 in −2 … 5.
        assertEquals(64, stages.size());
        for (CityStages.Stage s : stages) {
            assertEquals(0, Math.floorMod(s.cx(), CityStages.STAGE), "Raster der Stadt: " + s.cx());
            assertEquals(0, Math.floorMod(s.cz(), CityStages.STAGE), "Raster der Stadt: " + s.cz());
            CityPlanner.Clip c = s.clip();
            assertTrue(c.x1() > EAST.x() - EAST.half() && c.x0() < EAST.x() + EAST.half()
                    && c.z1() > EAST.z() - EAST.half() && c.z0() < EAST.z() + EAST.half(),
                    "Etappe " + s.cx() + "/" + s.cz() + " berührt die Fläche nicht");
            assertTrue(c.contains(c.x0(), c.z0()) && c.contains(c.x1() - 1, c.z1() - 1), "ganzes Quadrat, kein Kreis");
            int[] box = CityStages.tileBox(s.tileX(), s.tileZ());
            assertTrue(c.x0() >= box[0] && c.x1() <= box[2] && c.z0() >= box[1] && c.z1() <= box[3],
                    "Etappe " + s.cx() + "/" + s.cz() + " ragt aus Kachel " + s.tileX() + "/" + s.tileZ());
        }
        // Jeder Block der Fläche in genau einer Etappe – im Raster und an allen vier Ecken (letzter Block: half − 1).
        List<int[]> points = new java.util.ArrayList<>();
        for (int dx = -EAST.half(); dx < EAST.half(); dx += 37) {
            for (int dz = -EAST.half(); dz < EAST.half(); dz += 41) {
                points.add(new int[] {dx, dz});
            }
        }
        for (int dx : new int[] {-EAST.half(), EAST.half() - 1}) {
            for (int dz : new int[] {-EAST.half(), EAST.half() - 1}) {
                points.add(new int[] {dx, dz});
            }
        }
        for (int[] d : points) {
            int x = EAST.x() + d[0];
            int z = EAST.z() + d[1];
            long hits = stages.stream().filter(s -> s.clip().contains(x, z)).count();
            assertEquals(1, hits, "Punkt " + x + "/" + z);
        }
        assertTrue(stages.getFirst().clip().contains(EAST.x(), EAST.z()), "beginnt in der Mitte der Fläche");
        Set<Long> finished = new HashSet<>();
        long current = Long.MIN_VALUE;
        for (CityStages.Stage s : stages) {
            long tile = ((long) s.tileX() << 32) ^ (s.tileZ() & 0xffffffffL);
            if (tile != current) {
                assertFalse(finished.contains(tile), "Kachel " + s.tileX() + "/" + s.tileZ() + " zweimal");
                finished.add(current);
                current = tile;
            }
        }
    }

    @Test
    void tileQueriesStayAtTheAreaAndCitiesKeepTheirTileNames() {
        // Ort mit eigener Mitte: wie vor dem Anschluss Kreis + 64 – sonst hießen die Kacheln im Zwischenspeicher anders,
        // und jeder schon gebaute Ort fragte Overpass neu.
        assertArrayEquals(new int[] {-1564, -1564, 1564, 1564}, CityStages.reach(CityStages.layout(1500), null, 1500));
        // Anschluss: Quadrate 2 … 9 bzw. −2 … 5 = x 384 … 2432, z −640 … 1408, plus 64 Rand – nicht der Kreis der Stadt.
        assertArrayEquals(new int[] {320, -704, 2496, 1472}, CityStages.reach(CityStages.layout(EAST), EAST, 1000));
    }

    /**
     * Die Naht: Ein Quadrat, das die Stadt selbst schon ganz gebaut hat, plant der Anschluss Block für Block gleich –
     * über CityStages, also mit Mitte, Projektion und Raster, wie sie beim Bau wirklich gewählt werden. Plante der
     * Anschluss um eine eigene Mitte an der gewählten Stelle, wiche er hier ab (Projektion um einen anderen
     * Breitengrad, Platzfugen und Waldbäume am verschobenen Raster).
     */
    @Test
    void extensionPlansWhatTheCityHasAlreadyBuiltBlockForBlockTheSame(@TempDir Path cache) throws Exception {
        byte[] body;
        try (InputStream in = CityStagesTest.class.getResourceAsStream("/osm/bad-kreuznach-120m.json")) {
            body = in.readAllBytes();
        }
        HttpServer s = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        s.createContext("/api/interpreter", ex -> {
            ex.getRequestBody().readAllBytes();
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream o = ex.getResponseBody()) {
                o.write(body);
            }
        });
        s.start();
        CityStages city = null;
        CityStages ext = null;
        try {
            OsmClient osm = new OsmClient(List.of("http://127.0.0.1:" + s.getAddress().getPort() + "/api/interpreter"),
                    "http://127.0.0.1:1/unused");
            // Radius 300: das mittlere Quadrat (Ecken 181 m von der Mitte) liegt ganz im Kreis.
            city = new CityStages(osm, cache, "Bad Kreuznach", 49.8451, 7.8676, 300, 5_000_000);
            ext = new CityStages(osm, cache, "Bad Kreuznach Anschluss Ost", 49.8451, 7.8676, 100, 5_000_000,
                    new CityStages.Extension(150, 0, 100));
            assertEquals(0, city.stage(0).cx());
            int k = -1;
            for (int i = 0; i < ext.count(); i++) {
                if (ext.stage(i).cx() == 0 && ext.stage(i).cz() == 0) {
                    k = i;
                }
            }
            assertTrue(k >= 0, "Anschluss enthält das mittlere Quadrat");
            Map<String, String> own = blocks(city.plan(0).get(20, TimeUnit.SECONDS));
            Map<String, String> next = blocks(ext.plan(k).get(20, TimeUnit.SECONDS));
            assertTrue(own.size() > 10_000, own.size() + " Blöcke");
            assertEquals(own, next);
        } finally {
            if (city != null) {
                city.close();
            }
            if (ext != null) {
                ext.close();
            }
            s.stop(0);
        }
    }

    /** Position → Block, spätere Zellen gewinnen (wie beim Bauen). */
    private static Map<String, String> blocks(CityPlanner.Plan p) {
        Map<String, String> out = new HashMap<>();
        for (CityPlanner.Section sec : p.sections()) {
            for (CityPlanner.Cell c : sec.cells()) {
                out.put(c.x() + "/" + c.y() + "/" + c.z(), p.palette().get(c.mat()));
            }
        }
        return out;
    }

    @Test
    void plannedInStagesEveryBuildingOnceAndNoGroundUnderHouses() throws Exception {
        CityModel city = badKreuznach();
        CityPlanner planner = new CityPlanner();
        // Kleine Etappen (40 m), damit viele Gebäude und Straßen über Etappengrenzen ragen.
        int stage = 40;
        int radius = 120;
        Map<String, Integer> buildingSections = new HashMap<>();
        Set<Long> houseColumns = new HashSet<>();
        Set<Long> groundColumns = new HashSet<>();
        Set<String> groundCells = new HashSet<>();
        List<String> palette = List.of();
        for (int x0 = -radius - stage; x0 <= radius; x0 += stage) {
            for (int z0 = -radius - stage; z0 <= radius; z0 += stage) {
                CityPlanner.Plan p = planner.plan(city, new CityPlanner.Clip(x0, z0, x0 + stage, z0 + stage, radius),
                        5_000_000);
                assertTrue(p.palette().size() >= palette.size() && p.palette().subList(0, palette.size())
                        .equals(palette), "Palette darf nur anwachsen");
                palette = p.palette();
                for (CityPlanner.Section s : p.sections()) {
                    boolean ground = s.label().startsWith("Boden");
                    if (!ground) {
                        buildingSections.merge(s.label() + "@" + s.cx() + "/" + s.cz(), 1, Integer::sum);
                    }
                    for (CityPlanner.Cell c : s.cells()) {
                        long col = ((long) c.x() << 32) ^ (c.z() & 0xffffffffL);
                        if (ground) {
                            groundColumns.add(col);
                            assertTrue(groundCells.add(c.x() + "/" + c.y() + "/" + c.z()), "Boden doppelt: " + c);
                        } else if (c.y() == 0) {
                            houseColumns.add(col);
                        }
                    }
                }
            }
        }
        buildingSections.forEach((k, n) -> assertEquals(1, n, "Gebäude mehrfach geplant: " + k));
        long inCircle = city.buildings().stream().filter(b -> {
            CityModel.P c = centroidOf(b.outline());
            return (long) c.x() * c.x() + (long) c.z() * c.z() <= (long) radius * radius;
        }).count();
        assertTrue(buildingSections.size() >= inCircle - 2 && buildingSections.size() <= inCircle,
                buildingSections.size() + " Gebäudeabschnitte, " + inCircle + " Gebäude im Kreis");
        houseColumns.retainAll(groundColumns);
        assertTrue(houseColumns.isEmpty(), houseColumns.size() + " Bodenzellen unter Häusern");
    }

    private static CityModel.P centroidOf(List<CityModel.P> ring) {
        long sx = 0;
        long sz = 0;
        for (CityModel.P p : ring) {
            sx += p.x();
            sz += p.z();
        }
        return new CityModel.P((int) (sx / ring.size()), (int) (sz / ring.size()));
    }

    @Test
    void undoSpoolRoundTripsAcrossPartsNewestFirst(@TempDir Path tmp) throws Exception {
        UndoSpool spool = new UndoSpool(tmp.resolve("bau"));
        int n = UndoSpool.PART * 2 + 1234;
        for (int i = 0; i < n; i++) {
            spool.record(i, i % 300 - 64, -i, i % 3 == 0 ? "minecraft:air" : "minecraft:grass_block[snowy=false]");
        }
        spool.finish();
        assertEquals(n, spool.count());
        List<Path> parts = spool.partsNewestFirst();
        assertEquals(3, parts.size());
        UndoSpool.Part last = UndoSpool.read(parts.getFirst());
        assertEquals(1234, last.size());
        int i = n - 1;
        assertEquals(i, last.x()[last.size() - 1]);
        assertEquals(-i, last.z()[last.size() - 1]);
        assertEquals(i % 300 - 64, last.y()[last.size() - 1]);
        UndoSpool.Part first = UndoSpool.read(parts.getLast());
        assertEquals(UndoSpool.PART, first.size());
        assertEquals("minecraft:air", first.state()[0]);
        assertEquals("minecraft:grass_block[snowy=false]", first.state()[1]);
        spool.delete();
        assertFalse(java.nio.file.Files.exists(tmp.resolve("bau")));
    }
}
