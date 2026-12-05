package com.blackn0va.baumeister.town;

import java.util.Locale;

/**
 * Stündliche Logzeile mit dem Takt des Stadtlebens: Mittel und p99 der letzten Minute (TickCost) plus der teuerste
 * Tick der ganzen Stunde samt Ursache.
 *
 * Vorher stand der Takt nur in /bm stadtleben status. Auf dev01 (Celeron, Stadtleben seit 2026-11-22 an) ruft das
 * niemand auf, darum war „Takt auf dem Celeron“ seit T-020 offen – gemessen nur auf dem PC (0,097 ms, p99 0,629 ms,
 * T-026). Mit der Zeile beantwortet das Log die Frage nach einer Stunde Betrieb, ohne Spieler und ohne Konsole. Wer
 * sie wieder entfernt, sieht Lastspitzen auf dem Server nur noch, wenn zufällig jemand im richtigen Moment nachsieht.
 *
 * Messen darf nichts kosten: add() legt nichts an; die Ursache baut der Aufrufer nur bei einem neuen Höchstwert.
 *
 * Threads: nur Hauptthread. Fehler: keine.
 */
public final class TickReport {

    /** Eine Zeile je Stunde: 24 am Tag, neben dem übrigen Log unauffällig. */
    public static final long EVERY_MILLIS = 60L * 60 * 1000;

    private long lastMillis = -1;
    private long hourMaxNanos;
    private String hourMaxCause = "";

    /** Tick zählen. true = neuer Höchstwert der Stunde; dann soll der Aufrufer {@link #cause} setzen. */
    public boolean add(long tickNanos) {
        if (tickNanos > hourMaxNanos) {
            hourMaxNanos = tickNanos;
            return true;
        }
        return false;
    }

    /** Was im teuersten Tick der Stunde geschah. */
    public void cause(String cause) {
        hourMaxCause = cause;
    }

    /** Ist die Stunde um? Der erste Aufruf startet die Uhr (keine Zeile direkt nach dem Start). */
    public boolean due(long nowMillis) {
        if (lastMillis < 0) {
            lastMillis = nowMillis;
            return false;
        }
        return nowMillis - lastMillis >= EVERY_MILLIS;
    }

    /**
     * Die Zeile für die abgelaufene Stunde; beginnt die nächste (Höchstwert und Uhr zurück).
     *
     * @param window {Mittel, p99, Höchstwert} der letzten Minute in ms (TickCost.millis)
     */
    public String line(long nowMillis, double[] window, int windowTicks, int residents) {
        String out = String.format(Locale.ROOT, "stadtleben | takt | bewohner=%d fenster_ticks=%d mittel_ms=%.3f "
                + "p99_ms=%.3f stunde_max_ms=%.3f ursache=%s", residents, windowTicks, window[0], window[1],
                hourMaxNanos / 1e6, hourMaxCause.isEmpty() ? "-" : hourMaxCause.replace(' ', ','));
        lastMillis = nowMillis;
        hourMaxNanos = 0;
        hourMaxCause = "";
        return out;
    }
}
