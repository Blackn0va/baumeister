package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Automatik 2026-12-13: Alarmverlauf über Neustarts, Webhook-Test mit Ergebnis, nächster Lauf. */
class AlarmverlaufTest {

    @TempDir
    Path dir;

    private final Map<String, Object> host = new HashMap<>();
    private final Map<String, Object> mc = new HashMap<>();

    private Automatik automatik(AutomatikTest.ZoneClock clock) throws Exception {
        return new Automatik(dir.resolve("a.json"), clock, new Ereignisse(clock, dir.resolve("kein.log")),
                new Automatik.Quellen(() -> host, () -> mc, List::of, List::of), new Automatik.Aktionen() {
                    @Override
                    public void neustartPlanen(int vorlaufS) {
                        // im Test nicht gebraucht
                    }

                    @Override
                    public void berichtSchreiben(LocalDate tag) {
                        // im Test nicht gebraucht
                    }
                });
    }

    @Test
    void alarmsLandInThePersistentHistoryWithDuration() throws Exception {
        AutomatikTest.ZoneClock clock = new AutomatikTest.ZoneClock("2026-12-13T08:00:00Z", ZoneOffset.UTC);
        Automatik a = automatik(clock);
        a.alarmverlauf(new Alarmverlauf(dir.resolve("verlauf.json")));
        host.put("platten", List.of(Map.of("pfad", "/srv", "gesamt", 100L, "frei", 3L)));
        a.tick();
        clock.now = clock.now.plus(Duration.ofMinutes(25));
        host.put("platten", List.of(Map.of("pfad", "/srv", "gesamt", 100L, "frei", 40L)));
        a.tick();
        clock.now = clock.now.plus(Duration.ofMinutes(5));
        host.put("ram_gesamt", 100L);
        host.put("ram_verfügbar", 1L);
        a.tick();
        clock.now = clock.now.plus(Duration.ofMinutes(10));
        Map<String, Object> v = a.verlauf(50);
        List<?> l = (List<?>) v.get("einträge");
        assertEquals(3, l.size());
        Map<?, ?> ram = (Map<?, ?>) l.get(0);
        assertEquals("Arbeitsspeicher", ram.get("name"));
        assertEquals(true, ram.get("an"));
        assertEquals(600L, ram.get("offen_s"), "seit 10 min offen");
        Map<?, ?> erholt = (Map<?, ?>) l.get(1);
        assertEquals("Platte /srv", erholt.get("name"));
        assertEquals(false, erholt.get("an"));
        assertEquals(1500L, erholt.get("dauer_s"), "25 min voll");
        assertTrue(erholt.get("text").toString().startsWith("Platte /srv wieder unter"));
        List<?> stat = (List<?>) v.get("statistik");
        assertEquals(2, stat.size());
        // Übersteht einen Neustart des Dashboards.
        Alarmverlauf neu = new Alarmverlauf(dir.resolve("verlauf.json"));
        assertEquals(3, neu.list(clock.millis(), List.of(), 10).size());
        Map<?, ?> alt = (Map<?, ?>) neu.list(clock.millis(), List.of(), 10).get(0);
        assertNull(alt.get("offen_s"), "nach Neustart nicht mehr aktiv – keine erfundene Dauer");
        assertEquals(List.of("Arbeitsspeicher"), a.settings().get("alarme_namen"), "nur RAM ist noch aktiv");
    }

    @Test
    void historyIsCappedAndABrokenFileIsSetAside() throws Exception {
        Path f = dir.resolve("verlauf.json");
        Alarmverlauf v = new Alarmverlauf(f);
        for (int i = 0; i < Alarmverlauf.MAX + 20; i++) {
            v.add(i * 1000L, "tps", i % 2 == 0, "x");
        }
        assertEquals(Alarmverlauf.MAX, v.list(1_000_000, List.of(), 10_000).size());
        Files.writeString(f, "[kaputt");
        assertEquals(0, new Alarmverlauf(f).list(0, List.of(), 10).size());
        assertTrue(Files.exists(dir.resolve("verlauf.json.kaputt")));
        Alarmverlauf s = new Alarmverlauf(null);
        s.add(0, "dienst:minecraft.service", true, "aus");
        s.add(60_000, "dienst:minecraft.service", false, "wieder da");
        s.add(120_000, "dienst:minecraft.service", true, "aus");
        List<Map<String, Object>> st = s.statistik(200_000, 7);
        assertEquals(List.of(Map.of("name", "Dienst minecraft", "anzahl", 2L, "dauer_s", 60L)), st);
    }

    @Test
    void webhookTestReportsTheRealAnswer() throws Exception {
        List<String> empfangen = new CopyOnWriteArrayList<>();
        int[] antwort = {204};
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
        s.createContext("/", ex -> {
            empfangen.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(antwort[0], -1);
            ex.close();
        });
        s.start();
        try {
            AutomatikTest.ZoneClock clock = new AutomatikTest.ZoneClock("2026-12-13T08:00:00Z", ZoneOffset.UTC);
            Automatik leer = automatik(clock);
            assertEquals(400, assertThrows(Dashboard.UserError.class, leer::testeWebhook).status, "ohne Adresse");
            // Test-Umweg wie im AutomatikTest: https verlangt die Einstellung, der Empfänger spricht http.
            Files.writeString(dir.resolve("a.json"), "{\"webhook_url\":\"http://127.0.0.1:" + s.getAddress().getPort()
                    + "/geheim\",\"webhook_art\":\"json\"}");
            Automatik a = automatik(clock);
            Map<String, Object> z = a.testeWebhook();
            assertEquals(true, z.get("ok"));
            assertEquals(204, z.get("status"));
            assertEquals(true, z.get("test"));
            assertTrue(empfangen.get(0).contains("Testmeldung"), empfangen.toString());
            assertEquals(429, assertThrows(Dashboard.UserError.class, a::testeWebhook).status, "Doppelklick");
            clock.now = clock.now.plusSeconds(11);
            antwort[0] = 404;
            Map<String, Object> falsch = a.testeWebhook();
            assertEquals(false, falsch.get("ok"));
            assertEquals(404, falsch.get("status"));
            assertEquals(falsch, a.settings().get("webhook_zuletzt"), "die Seite zeigt die letzte Zustellung");
        } finally {
            s.stop(0);
        }
        AutomatikTest.ZoneClock clock = new AutomatikTest.ZoneClock("2026-12-13T08:00:00Z", ZoneOffset.UTC);
        Files.writeString(dir.resolve("a.json"), "{\"webhook_url\":\"http://127.0.0.1:1/x\",\"webhook_art\":\"ntfy\"}");
        Map<String, Object> weg = automatik(clock).testeWebhook();
        assertEquals(false, weg.get("ok"));
        assertEquals(-1, weg.get("status"));
        assertFalse(weg.get("fehler").toString().contains("127.0.0.1"), "keine Adresse im Text (Geheimnis im Pfad)");
    }

    @Test
    void nextRunIsTodayOrTomorrow() {
        ZoneId z = ZoneOffset.UTC;
        ZonedDateTime früh = ZonedDateTime.of(2026, 12, 13, 4, 0, 0, 0, z);
        assertEquals(Instant.parse("2026-12-13T05:00:00Z").toEpochMilli(), Automatik.nächsterLauf(früh, "05:00", ""));
        assertEquals(Instant.parse("2026-12-14T05:00:00Z").toEpochMilli(),
                Automatik.nächsterLauf(früh.withHour(6), "05:00", "2026-12-13"), "heute schon gelaufen");
        assertEquals(Instant.parse("2026-12-14T05:00:00Z").toEpochMilli(),
                Automatik.nächsterLauf(früh.withHour(9), "05:00", ""), "Fenster vorbei – keine Nachholung");
        assertEquals(Instant.parse("2026-12-13T05:00:00Z").toEpochMilli(),
                Automatik.nächsterLauf(früh.withHour(5).withMinute(30), "05:00", ""), "im Fenster: gleich");
    }

    @Test
    void settingsShowNextRunsOnlyWhenSwitchedOn() throws Exception {
        AutomatikTest.ZoneClock clock = new AutomatikTest.ZoneClock("2026-12-13T08:00:00Z", ZoneOffset.UTC);
        Automatik a = automatik(clock);
        assertEquals(-1L, a.settings().get("nächster_neustart_ms"), "Neustart ab Werk aus");
        assertEquals(Instant.parse("2026-12-13T23:55:00Z").toEpochMilli(), a.settings().get("nächster_bericht_ms"));
        a.update(Map.of("neustart_an", "ja", "neustart_zeit", "05:00"));
        assertEquals(Instant.parse("2026-12-14T05:00:00Z").toEpochMilli(), a.settings().get("nächster_neustart_ms"));
        assertEquals(List.of(), a.verlauf(10).get("einträge"), "ohne Verlauf leer, kein Fehler");
    }
}
