package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Automatik 2026-12-06: Zeitpläne, Alarme, Webhook, Tagesbericht, MCP-Ressourcen. */
class AutomatikTest {

    @TempDir
    Path dir;

    /** Verstellbare Uhr mit Zone (TestClock ist UTC). */
    static final class ZoneClock extends Clock {
        Instant now;
        final ZoneId zone;

        ZoneClock(String start, ZoneId zone) {
            this.now = Instant.parse(start);
            this.zone = zone;
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId z) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Test
    void dueWindowIncludingLateEvening() {
        ZoneId z = ZoneOffset.UTC;
        assertTrue(Automatik.due(ZonedDateTime.of(2026, 12, 6, 5, 0, 30, 0, z), "05:00", ""));
        assertFalse(Automatik.due(ZonedDateTime.of(2026, 12, 6, 5, 0, 30, 0, z), "05:00", "2026-12-06"),
                "heute schon gelaufen");
        assertFalse(Automatik.due(ZonedDateTime.of(2026, 12, 6, 4, 59, 0, 0, z), "05:00", ""));
        assertFalse(Automatik.due(ZonedDateTime.of(2026, 12, 6, 8, 0, 0, 0, z), "05:00", ""),
                "nach 2 h keine Nachholung");
        assertTrue(Automatik.due(ZonedDateTime.of(2026, 12, 6, 23, 57, 0, 0, z), "23:55", ""), "spät am Abend");
    }

    private final Map<String, Object> host = new HashMap<>();
    private final Map<String, Object> mc = new HashMap<>();
    private final List<Map<String, String>> dienste = new ArrayList<>();
    private final List<String> aufrufe = new ArrayList<>();

    private Automatik automatik(Clock clock, Ereignisse e) throws Exception {
        return new Automatik(dir.resolve("a.json"), clock, e, new Automatik.Quellen(() -> host, () -> mc,
                () -> dienste, List::of), new Automatik.Aktionen() {
                    @Override
                    public void neustartPlanen(int vorlaufS) {
                        aufrufe.add("neustart " + vorlaufS);
                    }

                    @Override
                    public void berichtSchreiben(LocalDate tag) {
                        aufrufe.add("bericht " + tag);
                    }
                });
    }

    @Test
    void schedulesRunOncePerDayAndRestartIsOffByDefault() throws Exception {
        ZoneClock clock = new ZoneClock("2026-12-06T05:01:00Z", ZoneOffset.UTC);
        Ereignisse e = new Ereignisse(clock, dir.resolve("kein.log"));
        Automatik a = automatik(clock, e);
        a.tick();
        assertEquals(List.of(), aufrufe, "Neustart ab Werk aus, Bericht erst 23:55");
        a.update(Map.of("neustart_an", "ja", "neustart_zeit", "05:00", "neustart_vorlauf_s", "300"));
        a.tick();
        a.tick();
        assertEquals(List.of("neustart 300"), aufrufe, "genau einmal am Tag");
        clock.now = Instant.parse("2026-12-06T23:56:00Z");
        a.tick();
        assertEquals("bericht 2026-12-06", aufrufe.get(1));
        Automatik again = automatik(clock, e);
        again.tick();
        assertEquals(2, aufrufe.size(), "Einstellung und „heute gelaufen“ überstehen Neustart");
        assertThrows(Dashboard.UserError.class, () -> a.update(Map.of("neustart_zeit", "25:00")));
        assertThrows(Dashboard.UserError.class, () -> a.update(Map.of("webhook_url", "http://unsicher.example/x")));
        assertThrows(Dashboard.UserError.class, () -> a.update(Map.of("neustart_vorlauf_s", "99999")));
    }

    @Test
    void griefAlarmForNonOpsOnlyWhileSomeoneIsOnline() throws Exception {
        ZoneClock clock = new ZoneClock("2026-12-09T01:00:00Z", ZoneOffset.UTC);
        Ereignisse e = new Ereignisse(clock, dir.resolve("kein.log"));
        Map<String, Object> report = new HashMap<>();
        List<String> befehle = new ArrayList<>();
        Automatik a = new Automatik(dir.resolve("a.json"), clock, e, new Automatik.Quellen(() -> host, () -> mc,
                () -> dienste, List::of, Map::of, () -> report, () -> java.util.Set.of("Blackkn0va")),
                new Automatik.Aktionen() {
                    @Override
                    public void neustartPlanen(int vorlaufS) {
                    }

                    @Override
                    public void berichtSchreiben(LocalDate tag) {
                    }

                    @Override
                    public String befehl(String command) {
                        befehle.add(command);
                        return "";
                    }
                });
        mc.put("online", 0);
        a.tick();
        assertEquals(List.of(), befehle, "niemand online: keine Auswertung");
        mc.put("online", 2);
        a.tick();
        a.tick();
        assertEquals(List.of("bm protokoll 1"), befehle, "einmal je Takt (15 min)");
        report.putAll(Map.of("zeit_ms", 1000L, "stunden", 1L, "spieler", List.of(
                Map.of("name", "Blackkn0va", "abgebaut", 5000L, "orte", List.of()),
                Map.of("name", "Griefer_42", "abgebaut", 600L, "orte", List.of(Map.of("welt", "world", "x", -840L,
                        "z", -1064L))))));
        a.tick();
        List<String> texte = e.since(0, 100).stream().map(x -> String.valueOf(x.get("text"))).toList();
        assertTrue(texte.stream().anyMatch(t -> t.contains("Grief-Verdacht: Griefer_42 hat in der letzten Stunde 600 "
                + "Blöcke abgebaut – meist bei world -840 / -1064")), texte.toString());
        assertFalse(texte.stream().anyMatch(t -> t.contains("Blackkn0va")), "Op löst nichts aus");
        // Handauswertung über 7 Tage: kein Alarm daraus
        report.putAll(Map.of("zeit_ms", 2000L, "stunden", 168L, "spieler", List.of()));
        a.tick();
        clock.now = clock.now.plus(Duration.ofMinutes(16));
        a.tick();
        assertEquals(2, befehle.size());
        report.putAll(Map.of("zeit_ms", 3000L, "stunden", 1L, "spieler", List.of(
                Map.of("name", "Griefer_42", "abgebaut", 100L, "orte", List.of()))));
        a.tick();
        texte = e.since(0, 100).stream().map(x -> String.valueOf(x.get("text"))).toList();
        assertTrue(texte.stream().anyMatch(t -> t.contains("Grief-Verdacht Griefer_42 erledigt")), texte.toString());
        assertThrows(Dashboard.UserError.class, () -> a.update(Map.of("grief_grenze", "10")));
    }

    @Test
    void slowTicksAlarmNamesTheBusiestChunk() throws Exception {
        ZoneClock clock = new ZoneClock("2026-12-09T01:00:00Z", ZoneOffset.UTC);
        Ereignisse e = new Ereignisse(clock, dir.resolve("kein.log"));
        Map<String, Object> tick = new HashMap<>(Map.of("mspt", 55.0));
        Map<String, Object> lg = new HashMap<>(Map.of("veraltet", false, "aktuell", Map.of("tick", tick,
                "hotspots", List.of(Map.of("welt", "world", "cx", -53L, "cz", -67L, "anzahl", 312L, "art", "item")))));
        Automatik a = new Automatik(dir.resolve("a.json"), clock, e, new Automatik.Quellen(() -> host, () -> mc,
                () -> dienste, List::of, Map::of, null, java.util.Set::of, () -> lg), new Automatik.Aktionen() {
                    @Override
                    public void neustartPlanen(int vorlaufS) {
                    }

                    @Override
                    public void berichtSchreiben(LocalDate tag) {
                    }
                });
        mc.put("online", 0);
        a.tick();
        a.tick();
        a.tick();
        assertFalse(texte(e).stream().anyMatch(t -> t.contains("Rechenzeit")), "ohne Spieler kein Takt-Alarm");
        mc.put("online", 1);
        a.tick();
        a.tick();
        assertFalse(texte(e).stream().anyMatch(t -> t.contains("Rechenzeit")), "erst nach 3 Messungen");
        a.tick();
        assertTrue(texte(e).stream().anyMatch(t -> t.contains("Rechenzeit je Tick seit 3 Messungen über 40 ms (jetzt "
                + "55 ms, 1 Spieler) – meiste Objekte: world Chunk -53 / -67 (312, meist item)")), texte(e).toString());
        tick.put("mspt", 12.0);
        a.tick();
        assertTrue(texte(e).stream().anyMatch(t -> t.contains("Rechenzeit je Tick wieder unter 40 ms")));
        lg.put("veraltet", true);
        tick.put("mspt", 99.0);
        a.tick();
        a.tick();
        a.tick();
        assertEquals(1, texte(e).stream().filter(t -> t.startsWith("Alarm: Rechenzeit")).count(),
                "veraltete Datei (Server aus) löst nichts aus");
    }

    @Test
    void staleOrMissingBackupRaisesAlarmButUnreachableHelperDoesNot() throws Exception {
        ZoneClock clock = new ZoneClock("2026-12-09T10:00:00Z", ZoneOffset.UTC);
        Ereignisse e = new Ereignisse(clock, dir.resolve("kein.log"));
        long now = clock.now.getEpochSecond();
        Map<String, Object> b = new HashMap<>(Map.of("ok", true, "sicherungen", List.of(
                Map.of("name", "a", "bytes", 1L, "zeit_s", now - 40 * 3600L),
                Map.of("name", "b", "bytes", 1L, "zeit_s", now - 50 * 3600L))));
        Automatik a = new Automatik(dir.resolve("a.json"), clock, e, new Automatik.Quellen(() -> host, () -> mc,
                () -> dienste, List::of, Map::of, null, java.util.Set::of, Map::of, () -> b), new Automatik.Aktionen() {
                    @Override
                    public void neustartPlanen(int vorlaufS) {
                    }

                    @Override
                    public void berichtSchreiben(LocalDate tag) {
                    }
                });
        a.tick();
        assertTrue(texte(e).stream().anyMatch(t -> t.contains("Neueste Sicherung ist 40 h alt (Grenze 36 h)")),
                texte(e).toString());
        b.put("sicherungen", List.of(Map.of("name", "c", "bytes", 1L, "zeit_s", now - 3600L)));
        a.tick();
        assertFalse(texte(e).stream().anyMatch(t -> t.contains("Sicherung wieder aktuell")), "erst nach 10 min");
        clock.now = clock.now.plus(Duration.ofMinutes(11));
        a.tick();
        assertTrue(texte(e).stream().anyMatch(t -> t.contains("Sicherung wieder aktuell")));
        b.put("ok", false);
        b.put("sicherungen", List.of());
        clock.now = clock.now.plus(Duration.ofMinutes(11));
        a.tick();
        assertEquals(1, texte(e).stream().filter(t -> t.startsWith("Alarm: ")).count(), "Helfer weg: kein Urteil");
        assertEquals(-1, Automatik.sicherungAlterS(Map.of("sicherungen", List.of()), now));
    }

    @Test
    void griefExceptionsAndRecoveryWithoutPlayers() throws Exception {
        ZoneClock clock = new ZoneClock("2026-12-13T12:00:00Z", ZoneOffset.UTC);
        Ereignisse e = new Ereignisse(clock, dir.resolve("kein.log"));
        Map<String, Object> report = new HashMap<>();
        List<String> befehle = new ArrayList<>();
        Automatik a = new Automatik(dir.resolve("a.json"), clock, e, new Automatik.Quellen(() -> host, () -> mc,
                () -> dienste, List::of, Map::of, () -> report, java.util.Set::of), new Automatik.Aktionen() {
                    @Override
                    public void neustartPlanen(int vorlaufS) {
                    }

                    @Override
                    public void berichtSchreiben(LocalDate tag) {
                    }

                    @Override
                    public String befehl(String command) {
                        befehle.add(command);
                        return "";
                    }
                });
        a.update(Map.of("grief_ausnahmen", "Blackkn0va, .Bedrock_Admin"));
        assertEquals(List.of("Blackkn0va", ".Bedrock_Admin"), a.settings().get("grief_ausnahmen"));
        assertThrows(Dashboard.UserError.class, () -> a.update(Map.of("grief_ausnahmen", "ok, x;op y")));
        mc.put("online", 1);
        a.tick();
        report.putAll(Map.of("zeit_ms", 1L, "stunden", 1L, "spieler", List.of(
                Map.of("name", "blackkn0va", "abgebaut", 9000L, "orte", List.of()),
                Map.of("name", "Griefer_42", "abgebaut", 900L, "orte", List.of()))));
        a.tick();
        assertFalse(texte(e).stream().anyMatch(t -> t.contains("blackkn0va")), "Ausnahme, auch klein geschrieben");
        assertTrue(texte(e).stream().anyMatch(t -> t.contains("Grief-Verdacht: Griefer_42")));
        // Griefer geht – trotzdem nach dem Takt neu auswerten, damit sich der Alarm erholen kann
        mc.put("online", 0);
        clock.now = clock.now.plus(Duration.ofMinutes(16));
        a.tick();
        assertEquals(2, befehle.size(), "auswerten, solange ein Grief-Alarm offen ist");
        report.putAll(Map.of("zeit_ms", 2L, "stunden", 1L, "spieler", List.of()));
        a.tick();
        assertTrue(texte(e).stream().anyMatch(t -> t.contains("Grief-Verdacht Griefer_42 erledigt")));
        clock.now = clock.now.plus(Duration.ofMinutes(16));
        a.tick();
        assertEquals(2, befehle.size(), "kein offener Alarm, niemand online: keine Auswertung mehr");
    }

    @Test
    void finishedAusbauIsAnnouncedOnceButNotTheOnesAlreadyDoneAtStart() throws Exception {
        ZoneClock clock = new ZoneClock("2026-12-13T15:00:00Z", ZoneOffset.UTC);
        Ereignisse e = new Ereignisse(clock, dir.resolve("kein.log"));
        Automatik a = automatik(clock, e);
        java.util.List<Map<String, Object>> runs = new java.util.ArrayList<>();
        runs.add(Map.of("id", "alt", "fertig", true, "wunsch", "alter Wunsch", "pr", "https://github.com/x/y/pull/1"));
        runs.add(new HashMap<>(Map.of("id", "neu", "fertig", false, "wunsch", "Kurve der Spielerzahl\nmit Details")));
        a.ausbau(() -> Map.of("läufe", runs));
        a.tick();
        assertFalse(texte(e).stream().anyMatch(t -> t.startsWith("Ausbau")), "schon beim Start fertig: still");
        runs.set(1, Map.of("id", "neu", "fertig", true, "wunsch", "Kurve der Spielerzahl\nmit Details",
                "pr", "https://github.com/x/y/pull/2"));
        a.tick();
        assertFalse(texte(e).stream().anyMatch(t -> t.startsWith("Ausbau")), "erst nach 2 min wieder fragen");
        clock.now = clock.now.plus(Duration.ofMinutes(3));
        a.tick();
        clock.now = clock.now.plus(Duration.ofMinutes(3));
        a.tick();
        assertEquals(List.of("Ausbau fertig: „Kurve der Spielerzahl“ – Pull Request: https://github.com/x/y/pull/2"),
                texte(e).stream().filter(t -> t.startsWith("Ausbau")).toList(), "genau einmal");
    }

    private static List<String> texte(Ereignisse e) {
        return e.since(0, 100).stream().map(x -> String.valueOf(x.get("text"))).toList();
    }

    @Test
    void claudeBudgetAndPluginErrorsRaiseAlarms() throws Exception {
        ZoneClock clock = new ZoneClock("2026-12-08T12:00:00Z", ZoneOffset.UTC);
        Ereignisse e = new Ereignisse(clock, dir.resolve("kein.log"));
        Map<String, Object> claude = new HashMap<>(Map.of("ausgegeben_eur", 70.0, "limit_eur", 90.0,
                "plugin_fehler", ""));
        Automatik a = new Automatik(dir.resolve("a.json"), clock, e, new Automatik.Quellen(() -> host, () -> mc,
                () -> dienste, List::of, () -> claude), new Automatik.Aktionen() {
                    @Override
                    public void neustartPlanen(int vorlaufS) {
                    }

                    @Override
                    public void berichtSchreiben(LocalDate tag) {
                    }
                });
        a.tick();
        assertFalse(e.since(0, 100).stream().anyMatch(x -> String.valueOf(x.get("text")).contains("Claude")),
                "78 % – noch kein Alarm");
        claude.put("ausgegeben_eur", 75.0);
        claude.put("plugin_fehler", "Budget aufgebraucht");
        a.tick();
        List<String> texte = e.since(0, 100).stream().map(x -> String.valueOf(x.get("text"))).toList();
        assertTrue(texte.stream().anyMatch(t -> t.contains("Claude-Budget zu 83 %")), texte.toString());
        assertTrue(texte.stream().anyMatch(t -> t.contains("Claude im Baumeister meldet: Budget aufgebraucht")),
                texte.toString());
        claude.put("plugin_fehler", "");
        a.tick();
        assertTrue(e.since(0, 100).stream().anyMatch(x -> String.valueOf(x.get("text"))
                .equals("Erledigt: Claude im Baumeister läuft wieder.")));
    }

    @Test
    void alarmsFireOnEnterAndRecoveryOnlyAndGoToWebhook() throws Exception {
        List<String> empfangen = new CopyOnWriteArrayList<>();
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
        s.createContext("/", ex -> {
            empfangen.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(204, -1);
            ex.close();
        });
        s.start();
        try {
            ZoneClock clock = new ZoneClock("2026-12-06T12:00:00Z", ZoneOffset.UTC);
            Ereignisse e = new Ereignisse(clock, dir.resolve("kein.log"));
            Automatik a = automatik(clock, e);
            // Test-Umweg: https verlangt die Einstellung; der lokale Empfänger spricht http – direkt eintragen.
            Files.writeString(dir.resolve("a.json"), "{\"webhook_url\":\"http://127.0.0.1:" + s.getAddress().getPort()
                    + "/hook\",\"webhook_art\":\"discord\"}");
            a = automatik(clock, e);
            host.put("platten", List.of(Map.of("pfad", "/", "gesamt", 100L, "frei", 5L)));
            host.put("ram_gesamt", 100L);
            host.put("ram_verfügbar", 50L);
            mc.put("online", 2);
            mc.put("tps", List.of(12.0));
            dienste.add(new HashMap<>(Map.of("Id", "minecraft.service", "ActiveState", "failed")));
            a.tick();
            a.tick();
            List<String> texte = e.since(0, 100).stream().map(x -> String.valueOf(x.get("text"))).toList();
            assertEquals(1, texte.stream().filter(t -> t.contains("Platte / zu 95 %")).count(), "nur beim Eintreten");
            assertEquals(1, texte.stream().filter(t -> t.contains("minecraft.service ist ausgefallen")).count());
            assertFalse(texte.stream().anyMatch(t -> t.contains("TPS")), "TPS erst nach 3 Messungen");
            a.tick();
            assertTrue(e.since(0, 100).stream().anyMatch(x -> String.valueOf(x.get("text")).contains("TPS seit 3")));
            host.put("platten", List.of(Map.of("pfad", "/", "gesamt", 100L, "frei", 50L)));
            a.tick();
            assertTrue(e.since(0, 100).stream().anyMatch(x -> String.valueOf(x.get("text"))
                    .startsWith("Erledigt: Platte / wieder")));
            for (int i = 0; i < 50 && empfangen.size() < 4; i++) {
                Thread.sleep(100);
            }
            assertTrue(empfangen.size() >= 4, "Webhook bekam die Alarme: " + empfangen);
            assertTrue(empfangen.get(0).startsWith("{\"content\":\"**dev01** "), empfangen.get(0));
        } finally {
            s.stop(0);
        }
    }

    @Test
    void newPlayersGoToTheWebhookButNotAfterARestart() throws Exception {
        List<String> empfangen = new CopyOnWriteArrayList<>();
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
        s.createContext("/", ex -> {
            empfangen.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(204, -1);
            ex.close();
        });
        s.start();
        try {
            ZoneClock clock = new ZoneClock("2026-12-09T09:00:00Z", ZoneOffset.UTC);
            Ereignisse e = new Ereignisse(clock, dir.resolve("kein.log"), dir.resolve("bekannt.txt"), null);
            e.classify("[08:59:00] [Server thread/INFO]: Alt_Neu joined the game");  // vor dem Start der Automatik
            Files.writeString(dir.resolve("a.json"), "{\"webhook_url\":\"http://127.0.0.1:" + s.getAddress().getPort()
                    + "/hook\",\"webhook_art\":\"ntfy\"}");
            Automatik a = automatik(clock, e);
            a.tick();
            e.classify("[09:00:10] [Server thread/INFO]: Griefer_42 joined the game");
            a.tick();
            a.tick();
            for (int i = 0; i < 50 && empfangen.isEmpty(); i++) {
                Thread.sleep(100);
            }
            Thread.sleep(200);
            assertEquals(List.of("🆕 Neuer Spieler: Griefer_42 ist zum ersten Mal da."), empfangen);
        } finally {
            s.stop(0);
        }
    }

    @Test
    void reportSummarisesTheDay() {
        ZoneId z = ZoneOffset.UTC;
        long t0 = Instant.parse("2026-12-06T10:00:00Z").toEpochMilli();
        List<Object> punkte = List.of(List.of(t0, 10.0, 60.0, 3.0, 19.5), List.of(t0 + 60_000, 20.0, 70.0, 5.0, 17.0),
                List.of(Instant.parse("2026-12-05T10:00:00Z").toEpochMilli(), 99.0, 99.0, 50.0, 1.0));
        List<Map<String, Object>> ev = List.of(Map.of("zeit_ms", t0, "art", "betreten", "text", "Alex kam"),
                Map.of("zeit_ms", t0 + 1, "art", "fehler", "text", "Ups"),
                Map.of("zeit_ms", t0 + 2, "art", "alarm", "text", "Alarm: Platte"));
        List<Map<String, Object>> spieler = List.of(Map.of("name", "Alex", "zuletzt_ms", t0),
                Map.of("name", "Alt", "zuletzt_ms", t0 - 86_400_000L * 3));
        String r = Tagesbericht.build(LocalDate.of(2026, 12, 6), z, punkte, ev, spieler,
                Map.of("dienste", List.of(Map.of("Id", "minecraft.service", "ActiveState", "active", "NRestarts", "0"))));
        assertTrue(r.contains("Höchstens gleichzeitig: 5"), r);
        assertTrue(r.contains("TPS: Mittel 18,3, Tief 17,0"), r);
        assertTrue(r.contains("Zuletzt online an diesem Tag: Alex\n"), "Vortage zählen nicht");
        assertTrue(r.contains("Beitritte: 1, Fehler: 1"), r);
        assertTrue(r.contains("Alarm: Platte") && r.contains("minecraft.service: active"), r);
    }

    @Test
    void mcpOffersNotesAsResourcesAndPrompts() throws Exception {
        TestClock clock = new TestClock(Instant.parse("2026-12-06T12:00:00Z"));
        Workshop shop = new Workshop(new Werkstatt(dir, clock), new Ablage(dir.resolve("ab"), clock, 10, 10),
                new Erreichbarkeit(dir.resolve("e.json"), clock));
        shop.werkstatt().writeNote("streamwizard", "Release Plan", "# Plan", false);
        McpEndpoint m = new McpEndpoint(null, shop);
        String list = Json.write(m.handle((Json.Obj) Json.parse("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":"
                + "\"resources/list\"}", 8), "lesen", "t"));
        assertTrue(list.contains("notiz://streamwizard/Release%20Plan"), list);
        String read = Json.write(m.handle((Json.Obj) Json.parse("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":"
                + "\"resources/read\",\"params\":{\"uri\":\"notiz://streamwizard/Release%20Plan\"}}", 8), "lesen", "t"));
        assertTrue(read.contains("\"text\":\"# Plan\""), read);
        String bad = Json.write(m.handle((Json.Obj) Json.parse("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":"
                + "\"resources/read\",\"params\":{\"uri\":\"notiz://../../etc/passwd\"}}", 8), "lesen", "t"));
        assertTrue(bad.contains("\"error\""), bad);
        String prompts = Json.write(m.handle((Json.Obj) Json.parse("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":"
                + "\"prompts/get\",\"params\":{\"name\":\"release_vorbereiten\",\"arguments\":{\"projekt\":\"kraken\"}}}",
                8), "lesen", "t"));
        assertTrue(prompts.contains("„kraken“"), prompts);
        assertEquals(Duration.ofSeconds(0), Duration.ZERO);
    }
}
