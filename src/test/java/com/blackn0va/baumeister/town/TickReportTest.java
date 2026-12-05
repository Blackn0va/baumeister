package com.blackn0va.baumeister.town;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TickReportTest {

    private static final long HOUR = TickReport.EVERY_MILLIS;

    @Test
    void oneLinePerHourAndNoneRightAfterStart() {
        TickReport r = new TickReport();
        assertFalse(r.due(5_000), "erster Aufruf startet nur die Uhr");
        assertFalse(r.due(5_000 + HOUR - 1));
        assertTrue(r.due(5_000 + HOUR));
        r.line(5_000 + HOUR, new double[] {0, 0, 0}, 0, 0);
        assertFalse(r.due(5_000 + HOUR + 1), "nach der Zeile beginnt die nächste Stunde");
        assertTrue(r.due(5_000 + 2 * HOUR));
    }

    @Test
    void hourMaximumCarriesItsCauseAndResets() {
        TickReport r = new TickReport();
        assertTrue(r.add(2_000_000));
        r.cause("bewohner=4 erschienen=1 teleports=0 wegsuchen=2");
        assertFalse(r.add(1_000_000), "kleiner ist kein neuer Höchstwert");
        String line = r.line(0, new double[] {0.1, 0.6, 1.9}, 1200, 4);
        assertEquals("stadtleben | takt | bewohner=4 fenster_ticks=1200 mittel_ms=0.100 p99_ms=0.600 stunde_max_ms=2.000 "
                + "ursache=bewohner=4,erschienen=1,teleports=0,wegsuchen=2", line);
        assertTrue(r.add(500_000), "neue Stunde, neuer Höchstwert");
        assertTrue(r.line(0, new double[] {0, 0, 0}, 0, 0).endsWith("stunde_max_ms=0.500 ursache=-"), "Ursache zurück");
    }
}
