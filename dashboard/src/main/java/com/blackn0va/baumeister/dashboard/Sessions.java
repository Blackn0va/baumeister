package com.blackn0va.baumeister.dashboard;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Anmeldungen im Speicher. Kennung und CSRF-Zeichen je 32 Zufallsbytes (ASVS V3.2.2: mindestens 64 Bit Entropie).
 * Ablauf nach Leerlauf UND absolut (ASVS V3.3.2): Wer den Tab offen lässt, ist trotzdem nach {@code absolute} draußen.
 * Ein Neustart des Dienstes meldet alle ab – gewollt, es gibt nichts zu speichern, das ein Angreifer stehlen könnte.
 *
 * Gesucht wird über den SHA-256 der Kennung, nicht über die Kennung selbst: Die Map vergleicht mit equals(), und ein
 * Zeitunterschied beim Vergleich der rohen Kennung wäre ein (theoretischer) Seitenkanal.
 *
 * Threads: sicher (ConcurrentHashMap, Sitzungen unveränderlich bis auf den Zeitstempel). Fehler: keine.
 */
final class Sessions {

    /** Eine Anmeldung. {@code id} ist der Wert im Cookie, {@code csrf} muss jede ändernde Anfrage im Kopf tragen. */
    static final class Session {
        final String id;
        final String csrf;
        final String address;
        final Instant created;
        private volatile Instant lastSeen;

        Session(String id, String csrf, String address, Instant created) {
            this.id = id;
            this.csrf = csrf;
            this.address = address;
            this.created = created;
            this.lastSeen = created;
        }

        Instant lastSeen() {
            return lastSeen;
        }
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final Clock clock;
    private final Duration idle;
    private final Duration absolute;
    private final int max;
    private final Map<String, Session> byHash = new ConcurrentHashMap<>();

    Sessions(Clock clock, Duration idle, Duration absolute, int max) {
        this.clock = clock;
        this.idle = idle;
        this.absolute = absolute;
        this.max = max;
    }

    Session create(String address) {
        purge();
        // Höchstens max gleichzeitig: Die älteste fliegt. Sonst wüchse die Map mit jeder Anmeldung ohne Abmeldung.
        while (byHash.size() >= max) {
            byHash.entrySet().stream()
                    .min(Comparator.comparing(e -> e.getValue().created))
                    .ifPresent(e -> byHash.remove(e.getKey()));
        }
        Session s = new Session(token(), token(), address, clock.instant());
        byHash.put(hash(s.id), s);
        return s;
    }

    /** Gültige Sitzung zur Kennung aus dem Cookie; verlängert den Leerlauf. Abgelaufene werden entfernt. */
    Optional<Session> touch(String id) {
        if (id == null || id.isEmpty() || id.length() > 100) {
            return Optional.empty();
        }
        String key = hash(id);
        Session s = byHash.get(key);
        if (s == null) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        if (expired(s, now)) {
            byHash.remove(key);
            return Optional.empty();
        }
        s.lastSeen = now;
        return Optional.of(s);
    }

    void remove(String id) {
        if (id != null) {
            byHash.remove(hash(id));
        }
    }

    /** Nach einer Passwortänderung: alle anderen Sitzungen beenden (ASVS V3.3.3). */
    void removeAllExcept(Session keep) {
        byHash.values().removeIf(s -> s != keep);
    }

    int size() {
        purge();
        return byHash.size();
    }

    Duration idle() {
        return idle;
    }

    Duration absolute() {
        return absolute;
    }

    private boolean expired(Session s, Instant now) {
        return now.isAfter(s.lastSeen.plus(idle)) || now.isAfter(s.created.plus(absolute));
    }

    private void purge() {
        Instant now = clock.instant();
        byHash.values().removeIf(s -> expired(s, now));
    }

    static boolean csrfMatches(Session s, String header) {
        if (header == null) {
            return false;
        }
        return MessageDigest.isEqual(s.csrf.getBytes(StandardCharsets.US_ASCII),
                header.getBytes(StandardCharsets.US_ASCII));
    }

    private static String token() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String hash(String id) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(d);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 fehlt im JDK", e);
        }
    }
}
