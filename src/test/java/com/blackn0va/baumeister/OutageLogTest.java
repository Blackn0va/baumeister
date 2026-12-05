package com.blackn0va.baumeister;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

/** Ausfall des Hosts: eine Zeile, Erinnerung alle 15 min, eine Zeile bei Rückkehr (dev01 2026-11-04 19:26–20:19). */
class OutageLogTest {

    private static final long MINUTE = 60_000_000_000L;

    @Test
    void anHourOfOutageWritesFiveLinesInsteadOfSixty() {
        AtomicLong now = new AtomicLong(1_000);
        OutageLog log = new OutageLog(now::get);
        int lines = 0;
        for (int m = 0; m < 60; m++) {
            now.set(1_000 + m * MINUTE);
            if (log.failure() != OutageLog.UP) {
                lines++;
            }
        }
        assertEquals(4, lines, "Beginn plus Erinnerung bei 15, 30, 45 min");
        now.set(1_000 + 61 * MINUTE);
        assertEquals(61, log.success(), "Rückkehr nennt die Dauer");
        assertEquals(OutageLog.UP, log.success(), "nur einmal");
    }

    @Test
    void theFirstFailureAfterRecoveryIsLoggedAgain() {
        AtomicLong now = new AtomicLong(0);
        OutageLog log = new OutageLog(now::get);
        assertEquals(OutageLog.UP, log.success(), "ohne Ausfall keine Zeile");
        assertEquals(0, log.failure());
        assertEquals(OutageLog.UP, log.failure());
        now.set(2 * MINUTE);
        assertEquals(2, log.success());
        assertEquals(0, log.failure(), "neuer Ausfall sofort sichtbar");
        now.set(17 * MINUTE + 1);
        assertEquals(15, log.failure(), "Erinnerung mit Dauer seit Beginn");
    }

    /**
     * Langer Ausfall wie auf dev01 (KI-Host vom 2026-11-25 bis mindestens 2026-12-05 aus, Abfrage je Minute): Die
     * Erinnerung wird seltener – erste Stunde alle 15 min, bis zu einem Tag stündlich, danach alle 6 h. Vorher blieb
     * es bei 15 min: gemessen je Dienst ~1000 Zeilen in 10 Tagen, drei Dienste zusammen 2978 von 3362 Logzeilen.
     */
    @Test
    void longOutagesRemindLessOften() {
        AtomicLong now = new AtomicLong(0);
        OutageLog log = new OutageLog(now::get);
        java.util.List<Long> at = new java.util.ArrayList<>();
        for (long m = 0; m <= 10L * 24 * 60; m++) {
            now.set(m * MINUTE);
            long minutes = log.failure();
            if (minutes != OutageLog.UP) {
                at.add(minutes);
            }
        }
        // Der Abstand zählt ab der letzten Zeile: nach 45 kommt 105, nach 1425 (letzte stündliche) 1785.
        assertEquals(java.util.List.of(0L, 15L, 30L, 45L, 105L, 165L), at.subList(0, 6), "erste Stunde wie bisher");
        assertEquals(java.util.List.of(1365L, 1425L, 1785L, 2145L), at.subList(25, 29), "ab einem Tag alle 6 h");
        assertEquals(63, at.size(), "10 Tage: 4 + 23 stündlich + 36 alle 6 h statt 961");
    }
}
