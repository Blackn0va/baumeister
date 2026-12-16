package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Pflege 2026-12-08: Speicher und Aufräumen, server.properties, Fehlerbild, Aktivität – samt Helfer-Gegenstück. */
class PflegeTest {

    @TempDir
    Path dir;

    private static final long DAY = 86_400_000L;

    private static void write(Path p, int bytes) throws Exception {
        Files.createDirectories(p.getParent());
        Files.write(p, new byte[bytes]);
    }

    private static void age(Path p, int days) throws Exception {
        Files.setLastModifiedTime(p, FileTime.fromMillis(System.currentTimeMillis() - days * DAY - 60_000));
    }

    private Path minecraftTree() throws Exception {
        Path mc = dir.resolve("mc");
        Files.createDirectories(mc);
        Files.writeString(mc.resolve("server.properties"), "level-name=welt\nmotd=Hallo\n");
        write(mc.resolve("welt/dimensions/minecraft/overworld/region/r.0.0.mca"), 5000);
        write(mc.resolve("welt/dimensions/baumeister/erde/region/r.0.0.mca"), 3000);
        write(mc.resolve("welt/level.dat"), 100);
        write(mc.resolve("logs/latest.log"), 10);
        write(mc.resolve("logs/2026-01-01-1.log.gz"), 700);
        age(mc.resolve("logs/2026-01-01-1.log.gz"), 40);
        write(mc.resolve("logs/absturz-2026-01-01.log"), 900);
        age(mc.resolve("logs/absturz-2026-01-01.log"), 40);
        write(mc.resolve("logs/frisch-1.log.gz"), 50);
        LocalDate today = LocalDate.now();
        write(mc.resolve("plugins-backup-" + today.minusDays(60) + "/a.jar"), 400);
        write(mc.resolve("plugins-backup-" + today.minusDays(30) + "/a.jar"), 300);
        write(mc.resolve("plugins-backup-" + today.minusDays(2) + "/a.jar"), 200);
        write(mc.resolve("paper.jar"), 1000);
        return mc;
    }

    // ---------------------------------------------------------------- Speicher

    @Test
    void storageGroupsAreasDimensionsAndPredictsTheCleanup() throws Exception {
        Path mc = minecraftTree();
        ActionsTest.RecordingHelper helper = new ActionsTest.RecordingHelper();
        Speicher s = new Speicher(mc, Clock.systemUTC(), helper, ZoneOffset.systemDefault());
        Map<String, Object> r = s.scan(false);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> areas = (List<Map<String, Object>>) r.get("bereiche");
        assertEquals("welt", areas.get(0).get("name"), "größter Bereich zuerst");
        assertEquals("Welt", areas.get(0).get("art"), "level-name aus server.properties");
        assertEquals(8100L, areas.get(0).get("bytes"));
        assertTrue(areas.stream().anyMatch(a -> a.get("name").equals("plugins-backup-* (3 Ordner)")
                && a.get("bytes").equals(900L)), "Plugin-Sicherungen zusammengefasst");
        assertTrue(areas.stream().anyMatch(a -> a.get("name").equals("paper.jar") && a.get("art").equals("Serverprogramm")));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> worlds = (List<Map<String, Object>>) r.get("welten");
        assertEquals(List.of("minecraft:overworld", "baumeister:erde"), worlds.stream().map(w -> w.get("name")).toList());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> big = (List<Map<String, Object>>) r.get("größte");
        assertEquals("welt/dimensions/minecraft/overworld/region/r.0.0.mca", big.get(0).get("pfad"));
        Map<?, ?> clean = (Map<?, ?>) r.get("aufräumbar");
        assertEquals(Map.of("tage", 30, "anzahl", 2L, "bytes", 1600L), clean.get("logs"),
                "alte .log.gz und absturz-*.log, nicht latest.log und nicht die frische");
        assertEquals(Map.of("tage", 14, "anzahl", 2L, "bytes", 700L), clean.get("plugin-sicherungen"));
        assertTrue(r == s.scan(false), "Zwischenspeicher");
        assertFalse(r == s.scan(true), "neu messen");
    }

    @Test
    void newestBackupAlwaysStays() {
        Map<String, long[]> b = new TreeMap<>();
        b.put("plugins-backup-2026-01-01", new long[] {10, 1});
        b.put("plugins-backup-2026-02-01", new long[] {20, 1});
        b.put("plugins-backup-2026-13-40", new long[] {99, 1});
        long[] r = Speicher.oldBackups(b, LocalDate.of(2026, 12, 8), 14);
        assertEquals(2, r[0], "der „neueste“ (2026-13-40, kein Datum) bleibt, die zwei alten fallen");
        assertEquals(30, r[1]);
        b.remove("plugins-backup-2026-13-40");
        assertEquals(1, Speicher.oldBackups(b, LocalDate.of(2026, 12, 8), 14)[0], "jetzt bleibt 2026-02-01");
    }

    @Test
    void cleanupOnlyKnowsTwoKindsAndAMinimumAge() throws Exception {
        ActionsTest.RecordingHelper helper = new ActionsTest.RecordingHelper();
        Speicher s = new Speicher(dir, Clock.systemUTC(), helper, ZoneOffset.UTC);
        assertEquals(400, assertThrows(Dashboard.UserError.class, () -> s.cleanup("welt", 30, "t")).status);
        assertEquals(400, assertThrows(Dashboard.UserError.class, () -> s.cleanup("logs", 6, "t")).status);
        assertEquals(400, assertThrows(Dashboard.UserError.class, () -> s.cleanup("logs", 366, "t")).status);
        s.cleanup("plugin-sicherungen", 14, "t");
        assertEquals(List.of("aufraeumen plugin-sicherungen 14"), helper.calls); // umlaut-ok
        assertTrue(Commands.REQUEST.matcher(helper.calls.get(0)).matches(), "Zeile passt durchs Protokoll");
    }

    // ---------------------------------------------------------------- server.properties

    private static final String PROPS = "#Minecraft server properties\nenable-rcon=true\nrcon.password=geheim123\n"
            + "management-server-secret=abc\nmotd=§6Baumeisterland\\n§eZweite Zeile\nmax-players=50\n"
            + "online-mode=true\nview-distance=10\n";

    @Test
    void propertiesHideSecretsAndOnlyListedKeysAreEditable() throws Exception {
        Path mc = dir.resolve("mc");
        Files.createDirectories(mc);
        Files.writeString(mc.resolve("server.properties"), PROPS);
        ServerEigenschaften e = new ServerEigenschaften(mc, new ActionsTest.RecordingHelper());
        Map<String, Object> r = e.read();
        String json = Json.write(r);
        assertFalse(json.contains("geheim123") || json.contains("\"abc\""), "keine Geheimnisse: " + json);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> entries = (List<Map<String, Object>>) r.get("einträge");
        Map<String, Object> motd = entries.stream().filter(x -> x.get("schlüssel").equals("motd")).findFirst()
                .orElseThrow();
        assertEquals("§6Baumeisterland\\n§eZweite Zeile", motd.get("wert"), "Rohform mit \\n");
        assertEquals(true, motd.get("änderbar"));
        assertEquals(false, entries.stream().filter(x -> x.get("schlüssel").equals("enable-rcon")).findFirst()
                .orElseThrow().get("änderbar"));
        for (String locked : List.of("enable-rcon", "rcon.password", "online-mode", "server-port", "level-name")) {
            assertEquals(400, assertThrows(Dashboard.UserError.class, () -> ServerEigenschaften.check(locked, "x"))
                    .status, locked);
        }
        assertThrows(Dashboard.UserError.class, () -> ServerEigenschaften.check("max-players", "0"));
        assertThrows(Dashboard.UserError.class, () -> ServerEigenschaften.check("max-players", "zehn"));
        assertThrows(Dashboard.UserError.class, () -> ServerEigenschaften.check("difficulty", "ultra"));
        assertThrows(Dashboard.UserError.class, () -> ServerEigenschaften.check("motd", "a\nenable-rcon=false"));
        assertThrows(Dashboard.UserError.class, () -> ServerEigenschaften.check("motd", "endet mit \\"));
        assertEquals("endet mit \\\\", ServerEigenschaften.check("motd", "endet mit \\\\"), "doppelter ist erlaubt");
        assertEquals("12", ServerEigenschaften.check("view-distance", " 12 "));
        assertEquals("easy", ServerEigenschaften.parse(List.of("difficulty=easy\r")).get("difficulty"), "CRLF-Datei");
    }

    @Test
    void savingChangesOnlyTheValueLinesAndRefusesAStaleBase() throws Exception {
        Path mc = dir.resolve("mc");
        Files.createDirectories(mc);
        Files.writeString(mc.resolve("server.properties"), PROPS);
        ActionsTest.RecordingHelper helper = new ActionsTest.RecordingHelper();
        ServerEigenschaften e = new ServerEigenschaften(mc, helper);
        String base = (String) e.read().get("stand");
        assertEquals(409, assertThrows(Dashboard.UserError.class, () -> e.save("alt", Map.of("max-players", "20"), "t"))
                .status);
        Map<String, String> ch = new TreeMap<>();
        ch.put("max-players", "20");
        ch.put("pvp", "false");
        e.save(base, ch, "t");
        assertEquals(List.of("eigenschaften schreiben " + helper.bodies.get(0).length), helper.calls);
        String written = new String(helper.bodies.get(0), StandardCharsets.UTF_8);
        assertEquals(PROPS.replace("max-players=50", "max-players=20") + "pvp=false\n", written,
                "alles andere byte-gleich, neuer Schlüssel hinten");
    }

    // ---------------------------------------------------------------- Helfer

    private static String helper(Path dir, String line, byte[] body, Map<String, String> env) throws Exception {
        Path script = Path.of("deploy", "baumeister-dashboard-helfer").toAbsolutePath();
        Path in = dir.resolve("eingabe");
        byte[] l = (line + "\n").getBytes(StandardCharsets.US_ASCII);
        byte[] all = new byte[l.length + body.length];
        System.arraycopy(l, 0, all, 0, l.length);
        System.arraycopy(body, 0, all, l.length, body.length);
        Files.write(in, all);
        ProcessBuilder pb = new ProcessBuilder("bash", script.toString()).redirectErrorStream(true)
                .redirectInput(in.toFile());
        pb.environment().put("BAUMEISTER_HELFER_PROBELAUF", "1");
        pb.environment().putAll(env);
        Process pr;
        try {
            pr = pb.start();
        } catch (java.io.IOException e) {
            Assumptions.abort("bash fehlt");
            throw e;
        }
        String out = new String(pr.getInputStream().readAllBytes(), StandardCharsets.UTF_8).replace("\r", "");
        assertTrue(pr.waitFor(30, TimeUnit.SECONDS));
        return out;
    }

    private static String unix(Path p) {
        return p.toString().replace('\\', '/');
    }

    @Test
    void helperRefusesPropertiesThatTouchRconPortsOrOnlineMode() throws Exception {
        Path props = dir.resolve("mc/server.properties");
        Files.createDirectories(props.getParent());
        Files.writeString(props, PROPS);
        Map<String, String> env = Map.of("BAUMEISTER_SERVER_PROPERTIES", unix(props));
        byte[] ok = PROPS.replace("max-players=50", "max-players=20").getBytes(StandardCharsets.UTF_8);
        assertTrue(helper(dir, "eigenschaften schreiben " + ok.length, ok, env).endsWith("#ende 0\n"));
        assertEquals(new String(ok, StandardCharsets.UTF_8), Files.readString(props, StandardCharsets.UTF_8));
        assertTrue(Files.list(dir.resolve("mc/sicherung-server-properties")).count() == 1, "alte Fassung gesichert");
        for (String evil : List.of(PROPS.replace("enable-rcon=true", "enable-rcon=false"),
                PROPS.replace("rcon.password=geheim123", "rcon.password=neu"),
                PROPS.replace("online-mode=true", "online-mode=false"),
                PROPS + "server-port=1\n",
                PROPS.replace("enable-rcon=true\n", ""))) {
            byte[] b = evil.replace("max-players=50", "max-players=20").getBytes(StandardCharsets.UTF_8);
            String out = helper(dir, "eigenschaften schreiben " + b.length, b, env);
            assertTrue(out.endsWith("#ende 2\n"), out);
        }
        assertEquals(new String(ok, StandardCharsets.UTF_8), Files.readString(props, StandardCharsets.UTF_8),
                "nichts davon geschrieben");
    }

    @Test
    void helperCleansUpExactlyWhatTheStoragePageAnnounced() throws Exception {
        Path mc = minecraftTree();
        Map<String, String> env = Map.of("BAUMEISTER_MINECRAFT", unix(mc));
        Map<?, ?> clean = (Map<?, ?>) new Speicher(mc, Clock.systemUTC(), new ActionsTest.RecordingHelper(),
                ZoneOffset.systemDefault()).scan(true).get("aufräumbar");
        assertTrue(helper(dir, "aufraeumen logs 3", new byte[0], env).endsWith("#ende 2\n"), "unter 7 Tagen"); // umlaut-ok
        String out = helper(dir, "aufraeumen logs 30", new byte[0], env); // umlaut-ok
        assertTrue(out.contains("gelöscht: 2 (1600 Byte)") && out.endsWith("#ende 0\n"), out);
        assertEquals(1600L, ((Map<?, ?>) clean.get("logs")).get("bytes"), "Seite und Helfer zählen gleich");
        assertTrue(Files.exists(mc.resolve("logs/latest.log")) && Files.exists(mc.resolve("logs/frisch-1.log.gz")));
        out = helper(dir, "aufraeumen plugin-sicherungen 14", new byte[0], env); // umlaut-ok
        assertTrue(out.contains("gelöscht: 2 (700 Byte)"), out);
        LocalDate today = LocalDate.now();
        assertTrue(Files.exists(mc.resolve("plugins-backup-" + today.minusDays(2))), "neueste bleibt");
        assertFalse(Files.exists(mc.resolve("plugins-backup-" + today.minusDays(30))));
        // Jetzt ist auch die neueste Sicherung alt genug – sie bleibt trotzdem (plugin zurueck holt aus ihr). umlaut-ok
        java.nio.file.Files.walk(mc.resolve("plugins-backup-" + today.minusDays(2))).sorted(java.util.Comparator
                .reverseOrder()).forEach(p -> p.toFile().delete());
        write(mc.resolve("plugins-backup-" + today.minusDays(50) + "/a.jar"), 50);
        write(mc.resolve("plugins-backup-" + today.minusDays(40) + "/a.jar"), 40);
        out = helper(dir, "aufraeumen plugin-sicherungen 7", new byte[0], env); // umlaut-ok
        assertTrue(out.contains("gelöscht: 1 (50 Byte)"), "die neueste bleibt, auch wenn sie alt genug wäre: " + out);
        assertTrue(Files.exists(mc.resolve("plugins-backup-" + today.minusDays(40))));
        assertTrue(Files.exists(mc.resolve("welt/level.dat")), "Welt unberührt");
    }

    // ---------------------------------------------------------------- Fehlerbild

    @Test
    void logPatternsGroupVariantsOfTheSameMessage() throws Exception {
        Path logs = dir.resolve("mc/logs");
        Files.createDirectories(logs);
        Files.writeString(logs.resolve("latest.log"), String.join("\n",
                "[10:00:01] [Server thread/INFO]: <Alex> hallo 123",
                "[10:00:02] [User Authenticator #3/ERROR]: Username 'ArrayPro1f2b' tried to join with an invalid session",
                "[10:00:03] [User Authenticator #4/ERROR]: Username 'Zweiter' tried to join with an invalid session",
                "[10:00:04] [Server thread/WARN]: Can't keep up! Is the server overloaded? Running 2500ms or 50 ticks behind",
                "\tat irgendwas.Klasse(Klasse.java:12)",
                "[10:00:05] [Server thread/WARN]: Can't keep up! Is the server overloaded? Running 3100ms or 62 ticks behind"),
                StandardCharsets.UTF_8);
        String yesterday = LocalDate.now().minusDays(1).toString();
        try (OutputStream o = new GZIPOutputStream(Files.newOutputStream(logs.resolve(yesterday + "-1.log.gz")))) {
            o.write("[23:59:59] [Server thread/ERROR]: Chunk 5,7 in world 0x1f defekt\n".getBytes(StandardCharsets.UTF_8));
        }
        try (OutputStream o = new GZIPOutputStream(Files.newOutputStream(logs.resolve("2020-01-01-1.log.gz")))) {
            o.write("[00:00:00] [Server thread/ERROR]: uralt\n".getBytes(StandardCharsets.UTF_8));
        }
        Fehlerbild f = new Fehlerbild(dir.resolve("mc"));
        Map<String, Object> r = f.patterns(1, LocalDate.now());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> p = (List<Map<String, Object>>) r.get("muster");
        assertEquals(5, r.get("meldungen"), "Chat (INFO) und Stacktrace-Zeilen zählen nicht, uralt fällt weg");
        assertEquals(3, p.size(), Json.write(r));
        assertEquals(2, p.get(0).get("anzahl"));
        assertEquals(List.of(yesterday + "-1.log.gz", "latest.log"), r.get("quellen"));
        // „5,7“ wird ein Platzhalter: Das Muster liest Komma als Dezimalzeichen (deutsche TPS „20,0“).
        assertTrue(p.stream().anyMatch(m -> m.get("muster").equals("Chunk # in world <hex> defekt")), Json.write(p));
        assertEquals(List.of("latest.log"), f.patterns(0, LocalDate.now()).get("quellen"), "0 Tage = nur latest.log");
        assertEquals("Username '…' tried to join", Fehlerbild.normalize("Username 'Bob' tried to join"));
        assertEquals("Spieler <uuid> fehlt", Fehlerbild.normalize("Spieler 0f8fad5b-d9cb-469f-a165-70867728950e fehlt"));
    }

    @Test
    void acknowledgedPatternsHideUntilTheyHappenAgain() throws Exception {
        Path logs = dir.resolve("mc/logs");
        Files.createDirectories(logs);
        Files.writeString(logs.resolve("latest.log"), "[10:00:00] [Server thread/ERROR]: "
                + "[PlotSquared/SQLManager] PLOT AREA CANNOT BE NULL! SKIPPING PLOT!\n", StandardCharsets.UTF_8);
        Fehlerbild f = new Fehlerbild(dir.resolve("mc"), dir.resolve("quittiert.txt"));
        LocalDate today = LocalDate.now();
        Map<String, Object> r = f.patterns(0, today);
        @SuppressWarnings("unchecked")
        Map<String, Object> m = ((List<Map<String, Object>>) r.get("muster")).get(0);
        assertEquals(false, m.get("quittiert"));
        String key = (String) m.get("schlüssel");
        f.ack(key, (String) m.get("muster"), true, java.time.LocalDateTime.of(today, java.time.LocalTime.of(11, 0)));
        @SuppressWarnings("unchecked")
        Map<String, Object> after = ((List<Map<String, Object>>) f.patterns(0, today).get("muster")).get(0);
        assertEquals(true, after.get("quittiert"), "vor der Quittung aufgetreten: ausgeblendet");
        assertEquals(1, f.patterns(0, today).get("quittiert"));
        Files.writeString(logs.resolve("latest.log"), "[12:00:00] [Server thread/ERROR]: "
                + "[PlotSquared/SQLManager] PLOT AREA CANNOT BE NULL! SKIPPING PLOT!\n", StandardOpenOption.APPEND);
        @SuppressWarnings("unchecked")
        Map<String, Object> again = ((List<Map<String, Object>>) f.patterns(0, today).get("muster")).get(0);
        assertEquals(false, again.get("quittiert"), "nach der Quittung wieder aufgetreten: wieder sichtbar");
        assertThrows(Dashboard.UserError.class, () -> f.ack("../x", "m", true, java.time.LocalDateTime.now()));
        f.ack(key, "", false, java.time.LocalDateTime.now());
        assertTrue(f.acks().isEmpty(), "zurückgenommen");
    }

    @Test
    void crashReportsShowTheirHeadAndOnlyPlainNamesAreServed() throws Exception {
        Path cr = dir.resolve("mc/crash-reports");
        Files.createDirectories(cr);
        Files.writeString(cr.resolve("crash-2026-10-30_18.59.56-server.txt"), "---- Minecraft Crash Report ----\n"
                + "// Witz\n\nTime: 2026-10-30 18:59:56\nDescription: Exception in server tick loop\n\n"
                + "java.lang.ArrayIndexOutOfBoundsException: Index -1 out of bounds for length 1025\n\tat x.y\n");
        Files.writeString(dir.resolve("mc/geheim.txt"), "nicht ausliefern");
        Fehlerbild f = new Fehlerbild(dir.resolve("mc"));
        List<Map<String, Object>> list = f.reports();
        assertEquals(1, list.size());
        assertEquals("Exception in server tick loop", list.get(0).get("beschreibung"));
        assertEquals("2026-10-30 18:59:56", list.get(0).get("zeit"));
        assertTrue(String.valueOf(list.get(0).get("ausnahme")).startsWith("java.lang.ArrayIndexOutOfBounds"));
        assertTrue(f.report("crash-2026-10-30_18.59.56-server.txt").contains("tick loop"));
        for (String bad : List.of("../geheim.txt", "..", "a/b.txt", "x.log", "")) {
            assertThrows(Dashboard.UserError.class, () -> f.report(bad), bad);
        }
        assertEquals(404, assertThrows(Dashboard.UserError.class, () -> f.report("fehlt.txt")).status);
    }

    // ---------------------------------------------------------------- Aktivität

    @Test
    void heatmapPutsMinutesIntoWeekdayAndHour() throws Exception {
        Metriken m = new Metriken(dir.resolve("metriken.txt"));
        // Montag, 2026-12-07 20:00 UTC: 30 min mit 2 Spielern, 30 min leer; Dienstag 03:00: 60 min leer.
        long mon = Instant.parse("2026-12-07T20:00:00Z").toEpochMilli();
        for (int i = 0; i < 60; i++) {
            m.record(new Metriken.Point(mon + i * 60_000L, 10, 20, i < 30 ? 2 : 0, 20));
        }
        long tue = Instant.parse("2026-12-08T03:00:00Z").toEpochMilli();
        for (int i = 0; i < 60; i++) {
            m.record(new Metriken.Point(tue + i * 60_000L, 10, 20, 0, -1));
        }
        Map<String, Object> h = m.heatmap(ZoneOffset.UTC);
        List<?> cells = (List<?>) h.get("zellen");
        assertEquals(2, cells.size());
        assertEquals(List.of(1, 20, 60L, 30L, 1.0, 2L, 20.0), cells.get(0));
        assertEquals(List.of(2, 3, 60L, 0L, 0.0, 0L, -1.0), cells.get(1), "ohne TPS-Messung -1");
        assertEquals(List.of(1, 20), h.get("voll"));
        assertEquals(1, ((List<?>) m.heatmap(java.time.ZoneId.of("Europe/Berlin")).get("voll")).get(0),
                "21 Uhr Berlin ist auch Montag");
    }

    // ---------------------------------------------------------------- MCP

    @Test
    void newToolsSitOnTheRightLevel() {
        McpEndpoint m = new McpEndpoint(null);
        Map<String, Integer> want = Map.of("speicher", 0, "absturzberichte", 0, "absturzbericht_lesen", 0,
                "log_fehlerbild", 0, "aktivitaet", 0, "server_eigenschaften", 0, "server_eigenschaft_setzen", 2, // umlaut-ok
                "aufraeumen", 2); // umlaut-ok
        for (Map.Entry<String, Integer> w : want.entrySet()) {
            McpEndpoint.Tool t = m.tools().stream().filter(x -> x.name().equals(w.getKey())).findFirst().orElseThrow();
            assertEquals(w.getValue(), t.level(), t.name());
        }
        assertEquals(108, m.tools().size(), "86 + 19 aus dem Ausbau 2026-12-16 (McpAusbauTest) + logbuch, "
                + "wartung_status und wartung_setzen (LogbuchTest, WartungTest)");
    }
}
