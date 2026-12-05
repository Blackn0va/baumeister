package com.blackn0va.baumeister.relay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

import org.junit.jupiter.api.Test;

/**
 * Drossel des Relay-Logs. Vorfall dev01 2026-11-25 bis 2026-12-05: ohne verbundene App 306 195 gleiche Zeilen
 * „lokal_ohne_app“ und 15 297 Summen in 10 Tagen, 99 % des Relay-Journals.
 */
class RelayLogTest {

    private static final long SECOND = TimeUnit.SECONDS.toNanos(1);

    private static List<String> capture(Runnable body) {
        List<String> lines = new CopyOnWriteArrayList<>();
        Handler h = new Handler() {
            @Override
            public void publish(LogRecord r) {
                lines.add(r.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        RelayLog.LOG.addHandler(h);
        try {
            body.run();
        } finally {
            RelayLog.LOG.removeHandler(h);
        }
        return lines;
    }

    /** Ein Tag ohne App, Plugin klopft alle 2,5 s an (wie gemessen): 1 Zeile + 24 Summen statt ~30 000. */
    @Test
    void aDayWithoutAppWritesOneLinePlusHourlySums() {
        AtomicLong now = new AtomicLong(0);
        RelayLog.Throttle t = new RelayLog.Throttle(20, TimeUnit.MINUTES.toNanos(1), now::get);
        List<String> lines = capture(() -> {
            for (long ms = 0; ms <= TimeUnit.DAYS.toMillis(1); ms += 2_500) {
                now.set(TimeUnit.MILLISECONDS.toNanos(ms));
                t.state("lokal_ohne_app", "relay | lokal_ohne_app | aktion=rst");
                t.flush();
            }
        });
        assertEquals(1, lines.stream().filter(l -> l.startsWith("relay | lokal_ohne_app")).count(), "eine Zeile");
        long sums = lines.stream().filter(l -> l.startsWith("relay | zustand_zusammengefasst")).count();
        assertEquals(24, sums, "eine Summe je Stunde");
        assertEquals(25, lines.size(), "sonst nichts: " + lines.subList(0, Math.min(5, lines.size())));
        // 1440 Meldungen in der ersten Stunde: die erste als Zeile, 1439 gezählt.
        assertTrue(lines.get(1).contains("lokal_ohne_app=1439 fenster_min=60"), lines.get(1));
    }

    /** Kommt die App zurück und fällt eine Stunde später wieder weg, steht der neue Ausfall sofort als Zeile da. */
    @Test
    void aNewEpisodeAfterAQuietHourIsLoggedAgain() {
        AtomicLong now = new AtomicLong(0);
        RelayLog.Throttle t = new RelayLog.Throttle(20, TimeUnit.MINUTES.toNanos(1), now::get);
        List<String> lines = capture(() -> {
            t.state("lokal_ohne_app", "relay | lokal_ohne_app | aktion=rst");
            now.set(10 * SECOND);
            t.state("lokal_ohne_app", "relay | lokal_ohne_app | aktion=rst");
            now.set(TimeUnit.HOURS.toNanos(1) + SECOND);
            t.flush();
            now.set(TimeUnit.HOURS.toNanos(2) + 2 * SECOND);
            t.flush();
            now.set(TimeUnit.HOURS.toNanos(2) + 3 * SECOND);
            t.state("lokal_ohne_app", "relay | lokal_ohne_app | aktion=rst");
        });
        assertEquals(List.of("relay | lokal_ohne_app | aktion=rst",
                "relay | zustand_zusammengefasst | lokal_ohne_app=1 fenster_min=60",
                "relay | lokal_ohne_app | aktion=rst"), lines);
    }

    /**
     * Verdrahtung im echten Relay (LocalListener): 30 Plugin-Verbindungen ohne App → genau eine Zeile „lokal_ohne_app“.
     * Lief der Zustand über reject(), kämen 20.
     */
    @Test
    void theRealListenerReportsMissingAppAsState() throws Exception {
        List<String> lines = new CopyOnWriteArrayList<>();
        Handler h = new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (r.getMessage() != null && r.getMessage().startsWith("relay | lokal_ohne_app")) {
                    lines.add(r.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        RelayLog.LOG.addHandler(h);
        try (RelayFixture f = RelayFixture.start(RelayFixture.fast().build())) {
            int resets = 0;
            for (int i = 0; i < 30; i++) {
                try {
                    if (f.plugin(RelayFixture.get(f.local(), "/health")).reset()) {
                        resets++;
                    }
                } catch (java.net.SocketException e) {
                    // Unter Windows kommt das RST manchmal schon beim Senden an („Connection reset by peer“) –
                    // gemessen in 3 von 3 Läufen. Das ist dieselbe Abweisung, nur früher bemerkt.
                    resets++;
                }
            }
            assertEquals(30, resets, "ohne App jede Verbindung RST");
        } finally {
            RelayLog.LOG.removeHandler(h);
        }
        assertEquals(1, lines.size(), "Zeilen: " + lines.size());
    }

    /** Abweisungen von außen bleiben bei der Minutenregel (ASVS V7.1.4): 20 Zeilen, dann Summe. */
    @Test
    void rejectionsKeepThePerMinuteRule() {
        AtomicLong now = new AtomicLong(0);
        RelayLog.Throttle t = new RelayLog.Throttle(20, TimeUnit.MINUTES.toNanos(1), now::get);
        List<String> lines = capture(() -> {
            for (int i = 0; i < 30; i++) {
                t.reject("tls_gesperrt", "relay | abgewiesen | grund=gesperrt");
            }
            now.set(TimeUnit.MINUTES.toNanos(1));
            t.flush();
        });
        assertEquals(21, lines.size());
        assertEquals("relay | abweisungen_zusammengefasst | tls_gesperrt=10", lines.get(20));
    }
}
