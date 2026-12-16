package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Logbuch 2026-12-16: Kette über Neustart und Dateiwechsel, jede Art von Eingriff in die Datei fällt auf, nur
 * freigegebene Feldinhalte, Drossel, Filter, Schreibfehler ohne Folgen für die Kette.
 */
class LogbuchTest {

    @TempDir
    Path dir;
    private Path file;
    private TestClock clock;

    @BeforeEach
    void setUp() {
        file = dir.resolve(Logbuch.DATEI);
        clock = new TestClock(Instant.parse("2026-12-16T10:00:00Z"));
    }

    private Logbuch drei() {
        Logbuch l = new Logbuch(file, clock);
        l.web("spieler", Map.of("aktion", "kick", "name", "Alex"), "192.168.178.20 (passwort)", 200, "", 12);
        clock.advance(Duration.ofSeconds(5));
        l.web("konsole", Map.of("befehl", "time set day"), "192.168.178.20 (passwort)", 200, "", 3);
        clock.advance(Duration.ofSeconds(5));
        l.web("plan", Map.of("ziel", "rechner", "aktion", "neustart", "vorlauf", "60"), "192.168.178.31 (gerät)", 428,
                "Bitte bestätigen", 1);
        return l;
    }

    private List<String> lines() throws Exception {
        return new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8));
    }

    private void write(List<String> lines) throws Exception {
        Files.writeString(file, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> einträge(Map<String, Object> liste) {
        return (List<Map<String, Object>>) liste.get("einträge");
    }

    @Test
    void entriesCarryTheResultAndTheChainSurvivesARestart() throws Exception {
        Logbuch l = drei();
        List<Map<String, Object>> e = einträge(l.liste(10, null, null, false));
        assertEquals(3, e.size());
        assertEquals("plan", e.get(0).get("aktion"), "neueste zuerst");
        assertEquals("abgelehnt", e.get(0).get("ergebnis"));
        assertEquals("Bitte bestätigen", e.get(0).get("meldung"));
        assertEquals("ziel=rechner aktion=neustart vorlauf=60", e.get(0).get("details"));
        assertEquals("ok", e.get(2).get("ergebnis"));
        assertEquals("", e.get(2).get("meldung"), "bei Erfolg keine Meldung");
        assertEquals("aktion=kick name=Alex", e.get(2).get("details"));
        assertFalse(e.get(0).containsKey("vor"), "Kettenfelder sind nichts für die Seite");
        assertEquals(3, lines().size());
        assertEquals(true, l.prüfen().get("ok"));
        assertEquals(3L, l.prüfen().get("einträge"));

        Logbuch again = new Logbuch(file, clock);
        assertEquals(3L, again.stand().get("gesamt"), "nach dem Neustart des Dienstes ist alles noch da");
        assertEquals("", again.stand().get("lade_befund"));
        assertEquals(e, einträge(again.liste(10, null, null, false)), "gelesen wie geschrieben");
        again.add("system", "dashboard", "start", "", 200, "", 0);
        assertEquals(true, again.prüfen().get("ok"), "die Kette läuft über den Neustart weiter");
        assertEquals(4L, again.prüfen().get("kopf_nr"));
        // Jede Zeile nennt den Hash der Zeile davor.
        List<String> ls = lines();
        for (int i = 1; i < ls.size(); i++) {
            assertEquals(Logbuch.lese(ls.get(i - 1)).hash(), Logbuch.lese(ls.get(i)).vor(), "Zeile " + (i + 1));
        }
        assertEquals(Logbuch.START, Logbuch.lese(ls.get(0)).vor());
    }

    /**
     * Der Kern: ändern, löschen, einfügen, vertauschen, abschneiden – alles fällt auf, mit Datei und Zeile.
     * Gegenprobe 2026-12-16: lese() ohne Hash-Vergleich → „geändert“ blieb unbemerkt; prüfen() ohne Blick auf „vor“ →
     * „gelöscht“ und „vertauscht“ blieben unbemerkt (je Test rot).
     */
    @Test
    void anyChangeToTheFileIsFound() throws Exception {
        drei();
        List<String> original = lines();

        List<String> geändert = new ArrayList<>(original);
        geändert.set(1, geändert.get(1).replace("time set day", "op Fremder"));
        write(geändert);
        Map<String, Object> k = new Logbuch(file, clock).prüfen();
        assertEquals(false, k.get("ok"));
        assertTrue(String.valueOf(k.get("grund")).contains("Zeile 2") && String.valueOf(k.get("grund"))
                .contains("verändert"), String.valueOf(k.get("grund")));
        assertTrue(String.valueOf(new Logbuch(file, clock).stand().get("lade_befund")).contains("Zeile 2"),
                "fällt schon beim Start auf, nicht erst beim Prüfen");

        List<String> gelöscht = new ArrayList<>(original);
        gelöscht.remove(1);
        write(gelöscht);
        k = new Logbuch(file, clock).prüfen();
        assertEquals(false, k.get("ok"));
        assertTrue(String.valueOf(k.get("grund")).contains("Zeile 2"), String.valueOf(k.get("grund")));

        List<String> vertauscht = List.of(original.get(1), original.get(0), original.get(2));
        write(vertauscht);
        assertEquals(false, new Logbuch(file, clock).prüfen().get("ok"));

        // Eingefügt: eine in sich stimmige Zeile (eigener Hash passt), die aber nirgends anschließt.
        Path fremd = dir.resolve("fremd").resolve(Logbuch.DATEI);
        Files.createDirectories(fremd.getParent());
        Logbuch anderes = new Logbuch(fremd, clock);
        anderes.add("web", "10.0.0.9", "konsole", "befehl=op Fremder", 200, "", 0);
        List<String> eingefügt = new ArrayList<>(original);
        eingefügt.add(1, Files.readAllLines(fremd, StandardCharsets.UTF_8).get(0));
        write(eingefügt);
        k = new Logbuch(file, clock).prüfen();
        assertEquals(false, k.get("ok"));
        assertTrue(String.valueOf(k.get("grund")).contains("Zeile 2"), String.valueOf(k.get("grund")));

        // Hinten abgeschnitten, während der Dienst läuft: Das Ende passt nicht mehr zum Stand im Speicher.
        write(original);
        Logbuch läuft = new Logbuch(file, clock);
        assertEquals(true, läuft.prüfen().get("ok"));
        write(original.subList(0, 2));
        k = läuft.prüfen();
        assertEquals(false, k.get("ok"));
        assertTrue(String.valueOf(k.get("grund")).contains("Stand im Speicher"), String.valueOf(k.get("grund")));
        Files.delete(file);
        assertEquals(false, läuft.prüfen().get("ok"), "ganz gelöscht fällt auch auf");

        write(original);
        assertEquals(true, new Logbuch(file, clock).prüfen().get("ok"), "unverändert bleibt unauffällig");
    }

    @Test
    void aLineCutOffByACrashIsRemovedSoTheChainStaysWhole() throws Exception {
        drei();
        long vorher = Files.size(file);
        Files.writeString(file, "{\"nr\":4,\"zeit_ms\":17658", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        Logbuch l = new Logbuch(file, clock);
        assertEquals(vorher, Files.size(file), "der Rest ohne Zeilenende ist weg");
        assertEquals("", l.stand().get("lade_befund"), "kein Eingriff, nur ein Absturz beim Schreiben");
        l.add("system", "dashboard", "start", "", 200, "", 0);
        assertEquals(true, l.prüfen().get("ok"));
        assertEquals(4L, l.prüfen().get("einträge"));
    }

    @Test
    void fullFilesRotateTheChainContinuesAndOldOnesGo() throws Exception {
        Logbuch l = new Logbuch(file, clock, 1500, 3);
        for (int i = 0; i < 60; i++) {
            l.web("spieler", Map.of("aktion", "kick", "name", "Spieler" + i), "192.168.178.20 (passwort)", 200, "", 1);
        }
        List<String> alt;
        try (Stream<Path> s = Files.list(dir)) {
            alt = s.map(p -> p.getFileName().toString()).filter(n -> n.matches("logbuch-\\d{10}\\.jsonl")).sorted()
                    .toList();
        }
        assertEquals(3, alt.size(), "nur die neuesten alten Dateien bleiben: " + alt);
        assertTrue(Files.size(file) <= 1500, "die laufende Datei bleibt unter der Grenze");
        Map<String, Object> k = l.prüfen();
        assertEquals(true, k.get("ok"), String.valueOf(k.get("grund")));
        assertEquals(4, k.get("dateien"));
        assertEquals(60L, k.get("kopf_nr"));
        assertTrue((long) k.get("erste_nr") > 1, "Älteres ist aufgeräumt, die Kette beginnt später");
        // Neustart mitten im Betrieb: Anschluss an die alten Dateien, Nummern laufen weiter.
        Logbuch again = new Logbuch(file, clock, 1500, 3);
        assertEquals("", again.stand().get("lade_befund"));
        again.add("system", "dashboard", "start", "", 200, "", 0);
        assertEquals(61L, again.stand().get("gesamt"));
        assertEquals(true, again.prüfen().get("ok"));
        // Eine der alten Dateien verändert: fällt auf, mit ihrem Namen.
        Path erste = dir.resolve(alt.get(1));
        Files.writeString(erste, Files.readString(erste, StandardCharsets.UTF_8).replace("Spieler", "Spielerin"),
                StandardCharsets.UTF_8);
        k = again.prüfen();
        assertEquals(false, k.get("ok"));
        assertTrue(String.valueOf(k.get("grund")).startsWith(alt.get(1)), String.valueOf(k.get("grund")));
    }

    @Test
    void onlyReleasedFieldsReachTheLogAndSettingsOnlyByName() {
        assertEquals("befehl=say hallo", Logbuch.details("konsole", Map.of("befehl", "say hallo")));
        assertEquals("", Logbuch.details("passwort", Map.of("alt", "ganz-geheim", "neu", "noch-geheimer")));
        assertEquals("", Logbuch.details("ki/schlüssel", Map.of("schlüssel", "sk-ant-abc")));
        assertEquals("", Logbuch.details("ausbau/zeichen", Map.of("zeichen", "github_pat_abc")));
        assertEquals("", Logbuch.details("bestätigen", Map.of("passwort", "ganz-geheim")));
        assertEquals("", Logbuch.details("gibt-es-noch-nicht", Map.of("geheim", "x")), "neue Route: nichts (fail-closed)");
        assertEquals("name=Lotte", Logbuch.details("erreichbarkeit", Map.of("name", "Lotte", "url",
                "https://nutzer:passwort@example.org/")), "Adressen können Zugangsdaten tragen");
        assertEquals("obergrenze=5 modell=opus", Logbuch.details("ausbau/start", Map.of("wunsch", "langer Text",
                "obergrenze", "5", "modell", "opus")));
        String auto = Logbuch.details("automatik", Map.of("webhook_url", "https://discord.com/api/webhooks/1/geheim",
                "neustart_an", "ja"));
        assertEquals("geändert=neustart_an,webhook_url", auto, "welche Einstellung, nicht ihr Wert");
        assertEquals("geändert=llm.url,stadtleben.an", Logbuch.details("plugin/einstellungen", Map.of("stand", "abc123",
                "w.llm.url", "http://x/?token=geheim", "w.stadtleben.an", "true")));
        String lang = Logbuch.details("konsole", Map.of("befehl", "say a\nop Fremder\t" + "y".repeat(500)));
        assertFalse(lang.contains("\n") || lang.contains("\t"), "nichts aus einer Anfrage zerlegt die Zeile");
        assertTrue(lang.codePointCount(0, lang.length()) <= 301, "gekürzt: " + lang.length());

        Set<String> nie = Set.of("passwort", "alt", "neu", "schlüssel", "zeichen", "text", "url", "wunsch", "auftrag",
                "verlauf", "frage", "notiz", "signatur", "clientData", "authData", "attestation", "webhook_url");
        Logbuch.WEB_FELDER.forEach((route, felder) -> felder.forEach(f -> assertFalse(nie.contains(f),
                route + " gibt „" + f + "“ frei")));
        Logbuch.MCP_FELDER.forEach((werkzeug, felder) -> felder.forEach(f -> assertFalse(nie.contains(f),
                werkzeug + " gibt „" + f + "“ frei")));
        assertFalse(Logbuch.MCP_FELDER.get("plugin_einstellung_setzen").contains("wert"), "Werte der config.yml nie");
        assertFalse(Logbuch.MCP_FELDER.get("server_eigenschaft_setzen").contains("wert"));
    }

    @Test
    void mcpDetailsFollowTheSameRule() throws Exception {
        Json.Obj kick = (Json.Obj) Json.parse("{\"aktion\":\"kick\",\"name\":\"Alex\",\"sonst\":\"x\"}", 4);
        assertEquals("aktion=kick name=Alex", Logbuch.mcpDetails("spieler_aktion", kick));
        Json.Obj neustart = (Json.Obj) Json.parse("{\"vorlauf_s\":60,\"stopp\":true}", 4);
        assertEquals("vorlauf_s=60 stopp=ja", Logbuch.mcpDetails("minecraft_neustart", neustart));
        Json.Obj wert = (Json.Obj) Json.parse("{\"pfad\":\"llm.url\",\"wert\":\"http://x/?token=geheim\"}", 4);
        assertEquals("pfad=llm.url", Logbuch.mcpDetails("plugin_einstellung_setzen", wert));
        Json.Obj auto = (Json.Obj) Json.parse("{\"tps_unter\":12,\"neustart_an\":true}", 4);
        assertEquals("geändert=neustart_an,tps_unter", Logbuch.mcpDetails("automatik_setzen", auto));
        assertEquals("", Logbuch.mcpDetails("notiz_schreiben", (Json.Obj) Json.parse("{\"text\":\"geheim\"}", 4)));
        assertEquals("", Logbuch.mcpDetails("gibt_es_nicht", kick));

        Logbuch l = new Logbuch(file, clock);
        l.mcp("Claude Code", "spieler_aktion", kick, false, "RCON ist nicht eingerichtet", 4);
        l.mcp("Claude Code", "notiz_schreiben", kick, true, "", 4);
        l.mcp("Claude Code", "ki_claude", kick, true, "", 4);
        List<Map<String, Object>> e = einträge(l.liste(10, null, null, false));
        assertEquals(1, e.size(), "Arbeitsmittel (Notizen, KI) stehen nur im Aufrufprotokoll");
        assertEquals("mcp:Claude Code", e.get(0).get("wer"));
        assertEquals("mcp", e.get(0).get("weg"));
        assertEquals("abgelehnt", e.get(0).get("ergebnis"));
        assertEquals("RCON ist nicht eingerichtet", e.get(0).get("meldung"));
    }

    /** Die Freigabelisten nennen nur, was es gibt – sonst veralten sie still. */
    @Test
    void theReleaseListsOnlyNameRoutesToolsAndArgumentsThatExist() {
        Set<String> routen = new HashSet<>(RobustheitTest.POST);
        // Routen, die RobustheitTest bewusst oder noch nicht mit Müll beschickt (Abmelden beendete seine Sitzung).
        routen.addAll(List.of("abmelden", "bestätigen", "fido/nur-schlüssel", "downloads/start", "downloads/stopp",
                "downloads/löschen", "downloads/aufbewahren", "ausbau/plugin-einspielen", "ausbau/mergen"));
        for (String r : Logbuch.WEB_FELDER.keySet()) {
            assertTrue(routen.contains(r), "Route „" + r + "“ gibt es nicht (WEB_FELDER)");
        }
        for (String r : Logbuch.NUR_NAMEN) {
            assertTrue(routen.contains(r), r);
        }
        for (String r : Logbuch.LEISE) {
            assertTrue(routen.contains(r), r);
        }
        McpEndpoint m = new McpEndpoint(null);
        Logbuch.MCP_FELDER.forEach((name, felder) -> {
            McpEndpoint.Tool t = m.tools().stream().filter(x -> x.name().equals(name)).findFirst().orElseThrow(
                    () -> new AssertionError("Werkzeug „" + name + "“ gibt es nicht (MCP_FELDER)"));
            assertTrue(t.level() >= 1, name + " ist nur lesend und kommt nie ins Logbuch");
            Map<?, ?> props = (Map<?, ?>) t.schema().get("properties");
            felder.forEach(f -> assertTrue(props.containsKey(f), name + " hat kein Argument „" + f + "“"));
        });
        for (String name : Logbuch.MCP_LEISE) {
            assertTrue(m.tools().stream().anyMatch(x -> x.name().equals(name)), name);
        }
        for (String name : Logbuch.MCP_NUR_NAMEN) {
            assertTrue(m.tools().stream().anyMatch(x -> x.name().equals(name)), name);
        }
    }

    @Test
    void quietRoutesStayOutAndResultsFollowTheStatus() {
        Logbuch l = new Logbuch(file, clock);
        l.web("werkstatt/notiz", Map.of("projekt", "dev01", "name", "x", "text", "…"), "a", 200, "", 1);
        l.web("ki/frage", Map.of("verlauf", "[]"), "a", 200, "", 1);
        l.web("pakete", Map.of("aktion", "neu-lesen"), "a", 200, "", 1);
        assertEquals(0L, l.stand().get("gesamt"));
        l.web("pakete", Map.of("aktion", "einspielen"), "a", 200, "", 1);
        l.web("werkstatt/notiz-löschen", Map.of("projekt", "dev01", "name", "x"), "a", 200, "", 1);
        assertEquals(2L, l.stand().get("gesamt"), "Löschen und echte Eingriffe bleiben drin");
        assertEquals("ok", Logbuch.ergebnisVon(200));
        assertEquals("abgelehnt", Logbuch.ergebnisVon(400));
        assertEquals("abgelehnt", Logbuch.ergebnisVon(409));
        assertEquals("störung", Logbuch.ergebnisVon(502));
        assertEquals("fehler", Logbuch.ergebnisVon(500));
        assertEquals("fehler", Logbuch.ergebnisVon(0));
    }

    /** Gegenprobe 2026-12-16: gedrosselt() ohne Fenster → 51 Einträge statt 1 (Test rot). */
    @Test
    void messagesAnyoneCanTriggerAreThrottledAndCounted() {
        Logbuch l = new Logbuch(file, clock);
        for (int i = 0; i < 51; i++) {
            l.gedrosselt("mcp:10.0.0.9", "mcp", "10.0.0.9", "mcp_zugang", 401, "Anfrage ohne Zeichen abgewiesen");
            clock.advance(Duration.ofSeconds(1));
        }
        assertEquals(1L, l.stand().get("gesamt"), "ein Skript schreibt das Logbuch nicht voll");
        l.gedrosselt("mcp:10.0.0.7", "mcp", "10.0.0.7", "mcp_zugang", 401, "Anfrage ohne Zeichen abgewiesen");
        assertEquals(2L, l.stand().get("gesamt"), "andere Adresse, eigener Zähler");
        clock.advance(Duration.ofSeconds(15));
        l.gedrosselt("mcp:10.0.0.9", "mcp", "10.0.0.9", "mcp_zugang", 401, "Anfrage ohne Zeichen abgewiesen");
        List<Map<String, Object>> e = einträge(l.liste(10, "10.0.0.9", null, false));
        assertEquals(2, e.size());
        assertTrue(String.valueOf(e.get(0).get("meldung")).contains("+50 weitere"), String.valueOf(e.get(0)));
    }

    @Test
    void listFiltersBySearchWayAndResult() {
        Logbuch l = drei();
        l.mcp("Claude Code", "konsole", new Json.Obj(Map.of("befehl", new Json.Str("list"))), true, "", 2);
        assertEquals(4, einträge(l.liste(10, null, null, false)).size());
        assertEquals(2, einträge(l.liste(10, "KONSOLE", null, false)).size(), "ohne Groß/Klein, über Web und MCP");
        assertEquals(1, einträge(l.liste(10, "konsole list", null, false)).size(), "alle Wörter müssen vorkommen");
        assertEquals(1, einträge(l.liste(10, null, "mcp", false)).size());
        assertEquals(3, einträge(l.liste(10, null, "web", false)).size());
        assertEquals(1, einträge(l.liste(10, null, null, true)).size(), "nur Auffälliges");
        assertEquals("plan", einträge(l.liste(10, null, null, true)).get(0).get("aktion"));
        Map<String, Object> zwei = l.liste(2, null, null, false);
        assertEquals(2, einträge(zwei).size());
        assertEquals(4, zwei.get("treffer"), "Trefferzahl auch über die Kappung hinaus");
        assertEquals(1L, l.stand().get("auffällig_24h"));
        clock.advance(Duration.ofHours(25));
        assertEquals(0L, l.stand().get("auffällig_24h"));
    }

    @Test
    void aWriteErrorNeitherStopsTheActionNorBreaksTheChain() throws Exception {
        Path weg = dir.resolve("fehlt").resolve(Logbuch.DATEI);
        Logbuch l = new Logbuch(weg, clock);
        l.web("spieler", Map.of("aktion", "kick", "name", "Alex"), "a", 200, "", 1);
        assertFalse(String.valueOf(l.stand().get("schreibfehler")).isEmpty(), "der Fehler steht im Kopf der Seite");
        Map<String, Object> e = einträge(l.liste(10, null, null, false)).get(0);
        assertEquals(false, e.get("gespeichert"));
        assertEquals(0L, l.stand().get("gesamt"), "ein nicht geschriebener Eintrag verbraucht keine Nummer");
        Files.createDirectories(weg.getParent());
        l.web("spieler", Map.of("aktion", "ban", "name", "Alex"), "a", 200, "", 1);
        assertEquals("", l.stand().get("schreibfehler"));
        assertEquals(1L, l.stand().get("gesamt"));
        assertEquals(true, l.prüfen().get("ok"), "die Datei bleibt in sich stimmig");
    }

    @Test
    void nothingFromARequestCanForgeALine() throws Exception {
        Logbuch l = new Logbuch(file, clock);
        // Versuch, über den Konsolenbefehl ein zweites Hash-Feld oder eine zweite Zeile einzuschleusen.
        String böse = "x\",\"hash\":\"" + "0".repeat(64) + "\"}\n{\"nr\":99";
        l.web("konsole", Map.of("befehl", böse), "a", 200, "", 1);
        l.web("konsole", Map.of("befehl", "list"), "a", 200, "", 1);
        assertEquals(2, lines().size(), "eine Zeile je Eintrag");
        assertEquals(true, l.prüfen().get("ok"));
        assertEquals(true, new Logbuch(file, clock).prüfen().get("ok"));
        assertEquals("", new Logbuch(file, clock).stand().get("lade_befund"));
    }
}
