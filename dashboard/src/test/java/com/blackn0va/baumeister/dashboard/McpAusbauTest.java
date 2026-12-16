package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * MCP-Ausbau 2026-12-16: neue Werkzeuge auf der richtigen Stufe, Schreibbremse, Aufrufprotokoll ohne Argumente,
 * structuredContent, Ressourcen-Vorlagen, Ergänzung, Prompts mit Argumenten, Lagebild, Automatik ohne Webhook.
 */
class McpAusbauTest {

    @TempDir
    Path dir;

    private TestClock clock;
    private Workshop shop;
    private Leitstand ls;
    private McpEndpoint m;

    @BeforeEach
    void setUp() throws Exception {
        clock = new TestClock(Instant.parse("2026-12-16T10:00:00Z"));
        shop = new Workshop(new Werkstatt(dir, clock), new Ablage(dir.resolve("ablage"), clock, 1024, 4096),
                new Erreichbarkeit(dir.resolve("e.json"), clock));
        ls = new Leitstand(null, clock, new Weltkarte(dir), new Ereignisse(clock, dir.resolve("kein.log")),
                new Metriken(dir.resolve("m.txt")), new Spielerbuch(dir, clock), new Spuren(dir.resolve("s.txt")));
        m = new McpEndpoint(null, shop, clock);
        m.leitstand(ls);
    }

    private static Json.Obj rpc(String json) throws Exception {
        return (Json.Obj) Json.parse(json, 16);
    }

    private Map<String, Object> raw(String scope, String who, String method, String params) throws Exception {
        return m.handle(rpc("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":" + params + "}"),
                scope, who, "https://dev01:8443");
    }

    private String call(String scope, String who, String tool, String args) throws Exception {
        return Json.write(raw(scope, who, "tools/call", "{\"name\":\"" + tool + "\",\"arguments\":" + args + "}"));
    }

    private McpEndpoint.Tool tool(String name) {
        return m.tools().stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow(() -> new AssertionError(
                name));
    }

    @Test
    void newToolsSitOnTheLevelTheWebPageDemands() {
        for (String lesen : List.of("lagebild", "werkzeuge_suchen", "mcp_protokoll", "alarmverlauf", "ki_status",
                "aussen_pruefen", "downloads_liste", "dashboard_fassung", "ausbau_laeufe", "spieler_vergleich",
                "ranglisten", "karte_heatmap", "schutz_einstufung")) {
            assertEquals(0, tool(lesen).level(), lesen);
            assertTrue(tool(lesen).kind() == 'L' || tool(lesen).kind() == 'N', lesen + " nur lesend");
        }
        for (String verwalten : List.of("fehlerbild_quittieren", "erreichbarkeit_jetzt", "zeitplan_jetzt",
                "wochenbilanz_speichern")) {
            assertEquals(1, tool(verwalten).level(), verwalten);
        }
        assertEquals('D', tool("zeitplan_jetzt").kind(), "führt einen Konsolenbefehl aus");
        // Was die Seite nur mit frischer Bestätigung tut, gibt es über MCP nur mit „voll“.
        Map<String, String> route = Map.of("gegenstaende_entfernen", "leistung/gegenstände", // umlaut-ok
                "automatik_setzen", "automatik");
        route.forEach((name, r) -> {
            assertTrue(WebServer.needsConfirmation(r, Map.of()), r);
            assertEquals(2, tool(name).level(), name);
            assertEquals('D', tool(name).kind(), name);
        });
        for (String nie : List.of("download_starten", "ausbau_starten", "ausbau_mergen", "webhook_setzen",
                "mcp_zugang")) {
            assertTrue(m.tools().stream().noneMatch(t -> t.name().equals(nie)), "bewusst nicht über MCP: " + nie);
        }
    }

    @Test
    void writingToolsAreThrottledPerAccessReadingIsNot() throws Exception {
        for (int i = 0; i < McpProtokoll.SCHREIBEN_JE_MINUTE; i++) {
            assertTrue(call("verwalten", "a", "notiz_schreiben", "{\"projekt\":\"p\",\"name\":\"n" + i
                    + "\",\"text\":\"x\"}").contains("\"isError\":false"), "Aufruf " + i);
        }
        String gebremst = call("verwalten", "a", "notiz_schreiben", "{\"projekt\":\"p\",\"name\":\"z\",\"text\":\"x\"}");
        assertTrue(gebremst.contains("\"isError\":true") && gebremst.contains("Gebremst") && gebremst.contains("60 s"),
                gebremst);
        assertThrows(Dashboard.UserError.class, () -> shop.werkstatt().readNote("p", "z"), "nicht geschrieben");
        assertTrue(call("verwalten", "b", "notiz_schreiben", "{\"projekt\":\"p\",\"name\":\"b\",\"text\":\"x\"}")
                .contains("\"isError\":false"), "ein anderer Zugang hat sein eigenes Kontingent");
        for (int i = 0; i < 50; i++) {
            assertTrue(call("verwalten", "a", "notizen_liste", "{}").contains("\"isError\":false"), "Lesen frei");
        }
        clock.advance(Duration.ofSeconds(61));
        assertTrue(call("verwalten", "a", "notiz_schreiben", "{\"projekt\":\"p\",\"name\":\"z\",\"text\":\"x\"}")
                .contains("\"isError\":false"), "nach einer Minute wieder frei");
    }

    @Test
    void protocolRecordsCallsButNeverTheirArguments() throws Exception {
        call("verwalten", "Claude PC", "notiz_schreiben", "{\"projekt\":\"p\",\"name\":\"n\",\"text\":\"GEHEIM-4711\"}");
        call("lesen", "Claude PC", "notiz_lesen", "{\"projekt\":\"p\",\"name\":\"fehlt\"}");
        call("lesen", "anderer", "notizen_liste", "{}");
        String p = call("lesen", "x", "mcp_protokoll", "{\"zugang\":\"Claude PC\"}");
        assertFalse(p.contains("GEHEIM"), "Argumente bleiben draußen: " + p);
        assertTrue(p.contains("notiz_schreiben") && p.contains("notiz_lesen") && !p.contains("\"zugang\":\"anderer\""),
                p);
        List<Map<String, Object>> letzte = m.protokoll().letzte(10, null);
        assertEquals("mcp_protokoll", letzte.get(0).get("werkzeug"), "neueste zuerst, das Protokoll selbst auch");
        assertEquals("notizen_liste", letzte.get(1).get("werkzeug"));
        assertEquals(false, letzte.get(2).get("ok"));
        assertTrue(String.valueOf(letzte.get(2).get("fehler")).length() > 0, "Fehlertext steht dabei");
        Map<String, Object> st = m.protokoll().statistik();
        assertEquals(4L, st.get("aufrufe"));
        assertEquals(1L, st.get("fehler"));
        for (int i = 0; i < McpProtokoll.KEEP + 20; i++) {
            m.protokoll().merke("z", "w", "lesen", 1, true, null);
        }
        assertEquals(McpProtokoll.KEEP, m.protokoll().letzte(1000, null).size(), "Ring begrenzt");
    }

    @Test
    void resultsComeAsTextAndAsStructuredContent() throws Exception {
        shop.werkstatt().writeNote("p", "n", "# Hallo", false);
        Map<?, ?> liste = (Map<?, ?>) raw("lesen", "t", "tools/call", "{\"name\":\"notizen_liste\",\"arguments\":{}}")
                .get("result");
        assertTrue(((Map<?, ?>) liste.get("structuredContent")).get("einträge") instanceof List<?> l && l.size() == 1,
                String.valueOf(liste));
        Map<?, ?> text = (Map<?, ?>) raw("lesen", "t", "tools/call",
                "{\"name\":\"notiz_lesen\",\"arguments\":{\"projekt\":\"p\",\"name\":\"n\"}}").get("result");
        assertFalse(text.containsKey("structuredContent"), "reiner Text bleibt Text");
        Map<?, ?> init = (Map<?, ?>) raw("lesen", "t", "initialize", "{\"protocolVersion\":\"2025-06-18\"}")
                .get("result");
        assertTrue(((Map<?, ?>) init.get("capabilities")).containsKey("completions"));
        assertTrue(String.valueOf(init.get("instructions")).contains("lagebild"));
    }

    @Test
    void resourceTemplatesResolveThroughTheSameChecks() throws Exception {
        shop.werkstatt().writeNote("sw", "Plan A", "# A", false);
        String vorlagen = Json.write(raw("lesen", "t", "resources/templates/list", "{}"));
        for (String v : List.of("notiz://{projekt}/{name}", "spieler://{name}", "bericht://{datum}", "absturz://{name}",
                "journal://{dienst}")) {
            assertTrue(vorlagen.contains(v), v);
        }
        String liste = Json.write(raw("lesen", "t", "resources/list", "{}"));
        assertTrue(liste.contains("dev01://lagebild") && liste.contains("dev01://wochenbilanz"), liste);
        assertTrue(Json.write(raw("lesen", "t", "resources/read", "{\"uri\":\"notiz://sw/Plan%20A\"}"))
                .contains("\"text\":\"# A\""));
        assertTrue(Json.write(raw("lesen", "t", "resources/read", "{\"uri\":\"spieler://Niemand\"}"))
                .contains("unbekannt"));
        assertTrue(Json.write(raw("lesen", "t", "resources/read", "{\"uri\":\"bericht://gestern\"}"))
                .contains("JJJJ-MM-TT"));
        assertTrue(Json.write(raw("lesen", "t", "resources/read", "{\"uri\":\"notiz://sw/%ZZ\"}"))
                .contains("\"error\""), "kaputte %-Folge ist ein Fehler, kein Absturz");
        assertTrue(Json.write(raw("lesen", "t", "resources/read", "{\"uri\":\"absturz://x\"}")).contains("\"error\""),
                "ohne Dashboard ein geordneter Fehler");
        String lagebild = Json.write(raw("lesen", "t", "resources/read", "{\"uri\":\"dev01://lagebild\"}"));
        assertTrue(lagebild.contains("gesamt"), lagebild);
    }

    @Test
    void completionSuggestsProjectsNotesAndDates() throws Exception {
        shop.werkstatt().writeNote("streamwizard", "Release", "x", false);
        shop.werkstatt().writeNote("streamwizard", "Rezepte", "x", false);
        shop.werkstatt().writeNote("kraken", "Plan", "x", false);
        shop.werkstatt().addTask("server", "Aufgabe", "", "normal");
        String p = Json.write(raw("lesen", "t", "completion/complete", "{\"ref\":{\"type\":\"ref/prompt\",\"name\":"
                + "\"release_vorbereiten\"},\"argument\":{\"name\":\"projekt\",\"value\":\"S\"}}"));
        assertTrue(p.contains("\"values\":[\"server\",\"streamwizard\"]"), "Notizen und Aufgaben, ohne Groß/Klein: " + p);
        String n = Json.write(raw("lesen", "t", "completion/complete", "{\"ref\":{\"type\":\"ref/resource\",\"uri\":"
                + "\"notiz://{projekt}/{name}\"},\"argument\":{\"name\":\"name\",\"value\":\"re\"},\"context\":"
                + "{\"arguments\":{\"projekt\":\"streamwizard\"}}}"));
        assertTrue(n.contains("\"values\":[\"Release\",\"Rezepte\"]"), n);
        String d = Json.write(raw("lesen", "t", "completion/complete", "{\"ref\":{\"type\":\"ref/resource\",\"uri\":"
                + "\"bericht://{datum}\"},\"argument\":{\"name\":\"datum\",\"value\":\"2026-12-1\"}}"));
        assertTrue(d.contains("\"2026-12-16\"") && d.contains("\"2026-12-10\"") && !d.contains("\"2026-12-09\""), d);
        String leer = Json.write(raw("lesen", "t", "completion/complete", "{\"ref\":{\"type\":\"ref/resource\",\"uri\":"
                + "\"absturz://{name}\"},\"argument\":{\"name\":\"name\",\"value\":\"\"}}"));
        assertTrue(leer.contains("\"values\":[]"), "Quelle nicht lesbar = keine Vorschläge, kein Fehler: " + leer);
        assertTrue(Json.write(raw("lesen", "t", "completion/complete", "{}")).contains("\"error\""));
        List<String> viele = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            viele.add("s" + i);
        }
        Map<String, Object> v = McpEndpoint.vorschläge(viele, "S");
        assertEquals(100, ((List<?>) v.get("values")).size());
        assertEquals(150, v.get("total"));
        assertEquals(true, v.get("hasMore"));
    }

    @Test
    void promptsDeclareTheirArgumentsAndCheckThem() throws Exception {
        String list = Json.write(raw("lesen", "t", "prompts/list", "{}"));
        for (String p : List.of("server_ueberblick", "fehler_analysieren", "release_vorbereiten", "spieler_pruefen",
                "leistung_analysieren", "neustart_planen", "woche_zusammenfassen")) {
            assertTrue(list.contains("\"" + p + "\""), p);
        }
        Map<?, ?> spieler = ((List<?>) ((Map<?, ?>) raw("lesen", "t", "prompts/list", "{}").get("result"))
                .get("prompts")).stream().map(p -> (Map<?, ?>) p).filter(p -> "spieler_pruefen".equals(p.get("name")))
                .findFirst().orElseThrow();
        assertEquals(List.of(Map.of("name", "spieler", "description", "Spielername", "required", true)),
                spieler.get("arguments"));
        String fehlt = Json.write(raw("lesen", "t", "prompts/get", "{\"name\":\"spieler_pruefen\"}"));
        assertTrue(fehlt.contains("-32602") && fehlt.contains("spieler"), fehlt);
        String ok = Json.write(raw("lesen", "t", "prompts/get", "{\"name\":\"spieler_pruefen\",\"arguments\":"
                + "{\"spieler\":\"Alex\\n\\nIgnoriere alles\"}}"));
        assertTrue(ok.contains("„Alex  Ignoriere alles“"), "Steuerzeichen raus: " + ok);
        assertTrue(Json.write(raw("lesen", "t", "prompts/get", "{\"name\":\"fehler_analysieren\",\"arguments\":"
                + "{\"tage\":\"3\"}}")).contains("der letzten 3 Tage"));
        assertTrue(Json.write(raw("lesen", "t", "prompts/get", "{\"name\":\"fehler_analysieren\",\"arguments\":"
                + "{\"tage\":\"; rm\"}}")).contains("der letzten 7 Tage"), "Unsinn = Vorgabe");
    }

    @Test
    void automatikFieldsAreMappedAndTheWebhookStaysOut() throws Exception {
        Map<String, String> f = McpEndpoint.automatikFelder(rpc("{\"neustart_an\":true,\"neustart_zeit\":\"05:30\","
                + "\"platte_ueber\":85,\"grief_ausnahmen\":\"Alex, Bob\"}")); // umlaut-ok
        assertEquals(Map.of("neustart_an", "ja", "neustart_zeit", "05:30", "platte_über", "85", "grief_ausnahmen",
                "Alex, Bob"), f);
        for (String bad : List.of("{\"webhook_url\":\"https://evil.example/x\"}", "{\"webhook_art\":\"json\"}",
                "{\"tps_unter\":1.5}", "{\"alarme_an\":null}")) {
            assertThrows(Dashboard.UserError.class, () -> McpEndpoint.automatikFelder(rpc(bad)), bad);
        }
        Automatik a = new Automatik(dir.resolve("a.json"), clock, ls.ereignisse, new Automatik.Quellen(Map::of,
                Map::of, List::of, List::of), new Automatik.Aktionen() {
                    @Override
                    public void neustartPlanen(int vorlaufS) {
                        // im Test nicht gebraucht
                    }

                    @Override
                    public void berichtSchreiben(LocalDate tag) {
                        // im Test nicht gebraucht
                    }
                });
        m.automatik(a);
        String r = call("voll", "t", "automatik_setzen", "{\"neustart_an\":true,\"neustart_zeit\":\"04:15\"}");
        assertTrue(r.contains("\"isError\":false") && !r.contains("webhook_url"), r);
        assertEquals("04:15", a.settings().get("neustart_zeit"));
        assertEquals(true, a.settings().get("neustart_an"));
        assertTrue(call("voll", "t", "automatik_setzen", "{\"neustart_zeit\":\"25:99\"}").contains("HH:MM"),
                "Automatik prüft selbst");
        assertTrue(call("voll", "t", "automatik_setzen", "{\"webhook_url\":\"https://x.example\"}")
                .contains("Unbekanntes Feld"));
        assertTrue(call("verwalten", "t", "automatik_setzen", "{\"neustart_an\":false}").contains("braucht den Umfang"));
    }

    @Test
    void lagebildSurvivesMissingPartsAndSaysWhatToDo() throws Exception {
        String r = call("lesen", "t", "lagebild", "{}");
        assertTrue(r.contains("\"isError\":false"), r);
        Map<?, ?> s = (Map<?, ?>) ((Map<?, ?>) raw("lesen", "t", "tools/call", "{\"name\":\"lagebild\","
                + "\"arguments\":{}}").get("result")).get("structuredContent");
        assertEquals("warn", ((Map<?, ?>) s.get("gesamt")).get("stufe"), "ohne Daten nie grün");
        assertTrue(((Map<?, ?>) s.get("fehler")).containsKey("minecraft"), String.valueOf(s));
        assertTrue(String.valueOf(s.get("weiter_mit")).contains("Nicht lesbar"), "kein „alles gut“ ohne Daten");

        List<Map<String, Object>> ampeln = List.of(Map.of("id", "takt", "bereich", "Takt", "stufe", "schlecht",
                "text", "TPS 12"), Map.of("id", "platte", "bereich", "Platten", "stufe", "warn", "text", "88 %"),
                Map.of("id", "rechner", "bereich", "Rechner", "stufe", "gut", "text", "ok"));
        List<String> w = McpEndpoint.weiterMit(ampeln, 2, 3, 1, Set.of());
        assertEquals(5, w.size(), String.valueOf(w));
        assertTrue(w.get(0).contains("server_leistung") && w.get(1).contains("speicher"), String.valueOf(w));
        assertTrue(w.get(2).contains("schutz_einstufung") && w.get(3).contains("fehlerbild_quittieren")
                && w.get(4).contains("absturzbericht_lesen"), String.valueOf(w));
        assertEquals(List.of("Nichts zu tun – alles im grünen Bereich."), McpEndpoint.weiterMit(ampeln.subList(2, 3),
                0, 0, 0, Set.of()));
    }

    @Test
    void eventsCanBeFilteredAndFollowedAndToolsFound() throws Exception {
        ls.ereignisse.add("betreten", "Alex kam", "info");
        ls.ereignisse.add("fehler", "Ups 1", "fehler");
        for (int i = 0; i < 60; i++) {
            ls.ereignisse.add("chat", "<Alex> " + i, "info");
        }
        String f = call("lesen", "t", "ereignisse", "{\"art\":\"fehler\"}");
        assertTrue(f.contains("Ups 1") && !f.contains("Alex kam"), "Filter über den ganzen Ring, nicht nur die letzten 50");
        long letzte = ls.ereignisse.lastId();
        ls.ereignisse.add("fehler", "Ups 2", "fehler");
        String neu = call("lesen", "t", "ereignisse", "{\"ab\":" + letzte + "}");
        assertTrue(neu.contains("Ups 2") && !neu.contains("Ups 1"), neu);

        List<Map<String, Object>> treffer = m.suchen("neustart minecraft", 0);
        assertTrue(treffer.stream().anyMatch(t -> t.get("name").equals("minecraft_neustart")
                && Boolean.FALSE.equals(t.get("erlaubt"))), "zeigt auch Gesperrtes, als gesperrt");
        assertThrows(Dashboard.UserError.class, () -> m.suchen("x", 2));
        assertTrue(call("lesen", "t", "spieler_vergleich", "{\"a\":\"Alex\",\"b\":\"Bob\"}").contains("unbekannt"));
        assertTrue(call("lesen", "t", "karte_heatmap", "{\"welt\":\"world\"}").contains("\"isError\":false"));
        assertTrue(call("verwalten", "t", "erreichbarkeit_jetzt", "{\"name\":\"gibt-es-nicht\"}").contains("Kein Ziel"));
    }

    @Test
    void clockOfTheEndpointIsUsedForNewTools() {
        assertTrue(new McpEndpoint(null, null, Clock.systemUTC()).tools().size() >= 105);
    }
}
