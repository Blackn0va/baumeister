package com.blackn0va.baumeister.dashboard;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bremse gegen Passwortraten (ASVS V2.2.1, OWASP A07).
 *
 * Je Adresse: Die ersten {@link #FREE_FAILURES} Fehlversuche kosten nichts (Vertipper), danach sperrt jeder weitere
 * Fehlversuch die Adresse 30 s, 60 s, 120 s … höchstens 1 h. Ein Erfolg setzt die Adresse zurück.
 * Gesamt: Mehr als {@link #GLOBAL_LIMIT} Fehlversuche in 10 min aus allen Adressen sperren die Anmeldung für alle
 * 10 min. Grund: Im Heimnetz kann ein befallenes Gerät viele Adressen vortäuschen (IPv6-Privacy-Adressen); die
 * Gesamtsperre ist dann die einzige Grenze. Der Preis – auch der Besitzer kommt 10 min nicht hinein – ist im Heimnetz
 * tragbar und landet im Log.
 *
 * Threads: sicher (synchronized auf dem Objekt; die Methoden sind kurz). Fehler: keine.
 */
final class LoginThrottle {

    static final int FREE_FAILURES = 5;
    static final int GLOBAL_LIMIT = 50;
    static final Duration GLOBAL_WINDOW = Duration.ofMinutes(10);
    static final Duration MAX_LOCK = Duration.ofHours(1);
    private static final int MAX_TRACKED = 1000;

    private record Entry(int failures, Instant lockedUntil) {
    }

    private final Clock clock;
    private final Map<String, Entry> byAddress = new ConcurrentHashMap<>();
    private final Deque<Instant> recent = new ArrayDeque<>();
    private Instant globalLockedUntil = Instant.MIN;

    LoginThrottle(Clock clock) {
        this.clock = clock;
    }

    /** Wie lange die Adresse noch warten muss; leer = darf versuchen. */
    synchronized Optional<Duration> blocked(String address) {
        Instant now = clock.instant();
        if (now.isBefore(globalLockedUntil)) {
            return Optional.of(Duration.between(now, globalLockedUntil));
        }
        Entry e = byAddress.get(address);
        if (e != null && now.isBefore(e.lockedUntil)) {
            return Optional.of(Duration.between(now, e.lockedUntil));
        }
        return Optional.empty();
    }

    synchronized void failure(String address) {
        Instant now = clock.instant();
        if (byAddress.size() >= MAX_TRACKED && !byAddress.containsKey(address)) {
            // Speicher begrenzen: Einträge ohne laufende Sperre zuerst vergessen.
            byAddress.values().removeIf(x -> !now.isBefore(x.lockedUntil));
        }
        Entry old = byAddress.getOrDefault(address, new Entry(0, Instant.MIN));
        int failures = old.failures + 1;
        Instant until = Instant.MIN;
        if (failures > FREE_FAILURES) {
            int steps = Math.min(failures - FREE_FAILURES - 1, 7);
            Duration lock = Duration.ofSeconds(30L << steps);
            if (lock.compareTo(MAX_LOCK) > 0) {
                lock = MAX_LOCK;
            }
            until = now.plus(lock);
        }
        byAddress.put(address, new Entry(failures, until));

        recent.addLast(now);
        while (!recent.isEmpty() && recent.peekFirst().isBefore(now.minus(GLOBAL_WINDOW))) {
            recent.removeFirst();
        }
        if (recent.size() > GLOBAL_LIMIT) {
            globalLockedUntil = now.plus(GLOBAL_WINDOW);
            recent.clear();
        }
    }

    synchronized void success(String address) {
        byAddress.remove(address);
    }
}
