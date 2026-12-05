package com.blackn0va.baumeister;

import java.util.function.LongSupplier;

/**
 * Wann ein Ausfall des Hosts ins Log gehört: beim ersten Fehler, danach als Erinnerung (erst alle 15 Minuten, bei langen
 * Ausfällen seltener, siehe remindAfter), und einmal, wenn er wieder antwortet.
 *
 * Vorfall dev01 2026-11-04 19:26–20:19: Die App lief nicht, Begleiter-Abholung und GUI-Bericht schrieben je eine Zeile
 * pro Minute – 106 gleiche Zeilen „host_nicht_erreichbar“ in 53 Minuten, dazwischen gingen die echten Meldungen unter.
 * Die Minutensperre (vorher in CompanionVoiceLink und HostReporter) begrenzte nur die Rate, nicht die Wiederholung.
 * Wer das auf eine Zeitsperre zurückdreht, bekommt das volle Log zurück; ohne die Erinnerung sähe man einem stundenlangen
 * Ausfall im Log nicht an, dass er noch andauert.
 *
 * Threads: aus dem HttpClient-Pool, deshalb synchronisiert. Fehler: keine.
 */
final class OutageLog {

    static final long REMIND_NANOS = 15L * 60 * 1_000_000_000L;
    private static final long HOUR_NANOS = 60L * 60 * 1_000_000_000L;
    static final int UP = -1;

    /**
     * Abstand der Erinnerung nach Dauer des Ausfalls: erste Stunde 15 min, bis zu einem Tag stündlich, danach 6 h.
     * Vorher immer 15 min – gemessen auf dev01 (KI-Host vom 2026-11-25 an aus): je Dienst ~1000 gleiche Zeilen in
     * 10 Tagen, drei Dienste zusammen 2978 von 3362 Logzeilen. Jetzt ~60 je Dienst. Wer das auf feste 15 min
     * zurückdreht, schreibt bei einem Ausfall über Tage wieder das Log voll (OutageLogTest.longOutagesRemindLessOften).
     */
    static long remindAfter(long downNanos) {
        if (downNanos < HOUR_NANOS) {
            return REMIND_NANOS;
        }
        if (downNanos < 24 * HOUR_NANOS) {
            return HOUR_NANOS;
        }
        return 6 * HOUR_NANOS;
    }

    private final LongSupplier clock;
    private boolean down;
    private long downSince;
    private long lastLog;

    OutageLog(LongSupplier clock) {
        this.clock = clock;
    }

    /** Fehler: Minuten seit Beginn des Ausfalls, wenn geloggt werden soll (0 = gerade ausgefallen), sonst UP. */
    synchronized long failure() {
        long now = clock.getAsLong();
        if (!down) {
            down = true;
            downSince = now;
            lastLog = now;
            return 0;
        }
        if (now - lastLog >= remindAfter(now - downSince)) {
            lastLog = now;
            return (now - downSince) / 60_000_000_000L;
        }
        return UP;
    }

    /**
     * Gilt der Host gerade als weg? Nur lesen, ändert keinen Zustand. LlmClient sagt damit ab, ohne die volle
     * Wiederholungskette zu durchlaufen (T-010, 2026-11-21).
     */
    synchronized boolean down() {
        return down;
    }

    /** Erfolg: Minuten des eben beendeten Ausfalls, wenn einer lief (einmal loggen), sonst UP. */
    synchronized long success() {
        if (!down) {
            return UP;
        }
        down = false;
        return (clock.getAsLong() - downSince) / 60_000_000_000L;
    }
}
