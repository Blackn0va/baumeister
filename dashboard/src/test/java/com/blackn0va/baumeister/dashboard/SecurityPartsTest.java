package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class SecurityPartsTest {

    private static final Instant T0 = Instant.parse("2026-12-06T12:00:00Z");

    @Test
    void passwordHashVerifiesOnlyTheRightPassword() {
        String line = Passwords.hash("richtig-und-lang".toCharArray(), Passwords.MIN_ITERATIONS);
        assertTrue(line.startsWith("pbkdf2-sha256$100000$"));
        assertTrue(Passwords.verify("richtig-und-lang".toCharArray(), line));
        assertFalse(Passwords.verify("richtig-und-lanG".toCharArray(), line));
        assertFalse(Passwords.verify(new char[0], line));
        // Gleiches Passwort, anderes Salz: zwei Zeilen, beide gültig.
        String other = Passwords.hash("richtig-und-lang".toCharArray(), Passwords.MIN_ITERATIONS);
        assertNotEquals(line, other);
        assertTrue(Passwords.verify("richtig-und-lang".toCharArray(), other));
    }

    @Test
    void brokenOrWeakenedAccessLineNeverVerifies() {
        String line = Passwords.hash("richtig-und-lang".toCharArray(), Passwords.MIN_ITERATIONS);
        String[] p = line.split("\\$");
        char[] pw = "richtig-und-lang".toCharArray();
        assertFalse(Passwords.verify(pw, ""));
        assertFalse(Passwords.verify(pw, null));
        assertFalse(Passwords.verify(pw, "klartext"));
        assertFalse(Passwords.verify(pw, "md5$" + p[1] + "$" + p[2] + "$" + p[3]));
        assertFalse(Passwords.verify(pw, p[0] + "$x$" + p[2] + "$" + p[3]));
        assertFalse(Passwords.verify(pw, p[0] + "$" + p[1] + "$" + p[2] + "$###"));
        // Manipulierte Datei mit wenigen Runden: Der passende Hash dazu wird trotzdem abgelehnt (fail-closed).
        String weak = Passwords.hash(pw, 1000);
        assertFalse(Passwords.verify("richtig-und-lang".toCharArray(), weak));
    }

    @Test
    void passwordRulesRejectShortAndMonotonous() {
        assertFalse(Passwords.problem("kurz".toCharArray()).isEmpty());
        assertFalse(Passwords.problem("aaaaaaaaaaaaaaaa".toCharArray()).isEmpty());
        assertFalse(Passwords.problem("x".repeat(129).toCharArray()).isEmpty());
        assertTrue(Passwords.problem("zwölf Zeichen!".toCharArray()).isEmpty());
    }

    @Test
    void sessionsExpireAfterIdleAndAbsoluteLimit() {
        TestClock clock = new TestClock(T0);
        Sessions s = new Sessions(clock, Duration.ofMinutes(30), Duration.ofHours(12), 5);
        Sessions.Session a = s.create("10.0.0.1");
        clock.advance(Duration.ofMinutes(29));
        assertTrue(s.touch(a.id).isPresent(), "innerhalb des Leerlaufs gültig");
        clock.advance(Duration.ofMinutes(31));
        assertTrue(s.touch(a.id).isEmpty(), "nach 31 min Leerlauf abgelaufen");

        Sessions.Session b = s.create("10.0.0.1");
        for (int i = 0; i < 24; i++) {
            clock.advance(Duration.ofMinutes(29));
            s.touch(b.id);
        }
        // 24 × 29 min = 11 h 36 min: noch gültig; nach weiteren 29 min (12 h 05 min) absolut abgelaufen.
        assertTrue(s.touch(b.id).isPresent());
        clock.advance(Duration.ofMinutes(29));
        assertTrue(s.touch(b.id).isEmpty(), "absolute Grenze 12 h greift trotz Aktivität");
        assertTrue(s.touch("erfunden").isEmpty());
        assertTrue(s.touch(null).isEmpty());
    }

    @Test
    void sessionLimitEvictsOldestAndPasswordChangeEndsOthers() {
        TestClock clock = new TestClock(T0);
        Sessions s = new Sessions(clock, Duration.ofMinutes(30), Duration.ofHours(12), 2);
        Sessions.Session a = s.create("a");
        clock.advance(Duration.ofSeconds(1));
        Sessions.Session b = s.create("b");
        clock.advance(Duration.ofSeconds(1));
        Sessions.Session c = s.create("c");
        assertTrue(s.touch(a.id).isEmpty(), "älteste fliegt bei voller Liste");
        assertTrue(s.touch(b.id).isPresent());
        s.removeAllExcept(c);
        assertTrue(s.touch(b.id).isEmpty());
        assertTrue(s.touch(c.id).isPresent());
        assertTrue(Sessions.csrfMatches(c, c.csrf));
        assertFalse(Sessions.csrfMatches(c, b.csrf));
        assertFalse(Sessions.csrfMatches(c, null));
        assertNotEquals(c.id, c.csrf);
    }

    @Test
    void throttleLocksAfterFreeFailuresWithGrowingWait() {
        TestClock clock = new TestClock(T0);
        LoginThrottle t = new LoginThrottle(clock);
        for (int i = 0; i < LoginThrottle.FREE_FAILURES; i++) {
            assertTrue(t.blocked("10.0.0.9").isEmpty(), "Versuch " + (i + 1) + " frei");
            t.failure("10.0.0.9");
        }
        assertTrue(t.blocked("10.0.0.9").isEmpty(), "fünf Vertipper kosten nichts");
        t.failure("10.0.0.9");
        assertEquals(Duration.ofSeconds(30), t.blocked("10.0.0.9").orElseThrow());
        assertTrue(t.blocked("10.0.0.8").isEmpty(), "andere Adresse nicht betroffen");
        clock.advance(Duration.ofSeconds(31));
        t.failure("10.0.0.9");
        assertEquals(Duration.ofSeconds(60), t.blocked("10.0.0.9").orElseThrow());
        clock.advance(Duration.ofSeconds(61));
        t.success("10.0.0.9");
        t.failure("10.0.0.9");
        assertTrue(t.blocked("10.0.0.9").isEmpty(), "Erfolg setzt zurück");
    }

    @Test
    void throttleLocksEveryoneAfterManyFailuresFromManyAddresses() {
        TestClock clock = new TestClock(T0);
        LoginThrottle t = new LoginThrottle(clock);
        for (int i = 0; i <= LoginThrottle.GLOBAL_LIMIT; i++) {
            t.failure("fd00::" + Integer.toHexString(i));
        }
        assertTrue(t.blocked("10.0.0.1").isPresent(), "Gesamtsperre trifft auch neue Adressen");
        clock.advance(LoginThrottle.GLOBAL_WINDOW.plusSeconds(1));
        assertTrue(t.blocked("10.0.0.1").isEmpty());
    }

    @Test
    void configRejectsPlainHttpOffLocalhostUnknownKeysAndPlaintextSecrets() {
        Properties p = new Properties();
        p.setProperty("tls", "nein");
        p.setProperty("adresse", "0.0.0.0");
        assertThrows(IllegalArgumentException.class, () -> DashboardConfig.from(p, null));
        p.setProperty("adresse", "127.0.0.1");
        assertEquals(false, assertDoesNotThrowConfig(p).tls());

        Properties unknown = new Properties();
        unknown.setProperty("tls", "nein");
        unknown.setProperty("adresse", "127.0.0.1");
        unknown.setProperty("passwort", "geheim");
        assertThrows(IllegalArgumentException.class, () -> DashboardConfig.from(unknown, null));

        Properties plain = new Properties();
        plain.setProperty("tls", "nein");
        plain.setProperty("adresse", "127.0.0.1");
        plain.setProperty("rcon.passwort", "geheim");
        assertThrows(IllegalArgumentException.class, () -> DashboardConfig.from(plain, null));

        Properties badUnit = new Properties();
        badUnit.setProperty("tls", "nein");
        badUnit.setProperty("adresse", "127.0.0.1");
        badUnit.setProperty("dienste", "minecraft.service,--all");
        assertThrows(IllegalArgumentException.class, () -> DashboardConfig.from(badUnit, null));
    }

    private static DashboardConfig assertDoesNotThrowConfig(Properties p) {
        try {
            return DashboardConfig.from(p, null);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void jsonWriterEscapesAndNests() {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("text", "<b>\"x\"\n");
        m.put("liste", java.util.List.of(1, 2.5, true));
        m.put("leer", null);
        m.put("nan", Double.NaN);
        assertEquals("{\"text\":\"<b>\\\"x\\\"\\n\",\"liste\":[1,2.5,true],\"leer\":null,\"nan\":null}",
                Json.write(m));
    }
}
