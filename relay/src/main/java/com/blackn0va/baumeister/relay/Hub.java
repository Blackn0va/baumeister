package com.blackn0va.baumeister.relay;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Verteilt Plugin-Anfragen auf angemeldete Apps (docs/kanal-v1.md, Abschnitt 4).
 *
 * - Je Pin höchstens eine Sitzung; eine neue mit demselben Pin ersetzt die alte (Close 1001 „ersetzt“).
 * - Je Sitzung höchstens max Anfragen gleichzeitig (aus dem hallo der App, ≤ 6); weitere warten in einer Schlange
 *   (≤ 64, in Ankunftsreihenfolge). Die Frist von 30 s je wartender Anfrage überwacht LocalExchange selbst.
 * - Klassen (Vertrag v014): Rechenknoten (knoten.*) bekommen nur Anfragen mit openToNodes; alles andere geht nur an
 *   eigene Apps (erlaubt.*), auch wenn ein Knoten der einzige freie ist. Wer das lockert, schickt Sprachaufnahmen,
 *   Vera-Gespräche und Admin-Bauten an fremde PCs.
 * - Verteilung nach Leistung (v014, vorher feste Reihenfolge „zuerst angemeldet“): Unter den freien zulässigen
 *   Sitzungen bekommt die mit der höchsten Leistung (rank) die Anfrage; Gleichstand → zuerst angemeldet. Eine Anfrage,
 *   für die gerade nichts frei ist, hält die dahinter nicht auf (kein Head-of-line: eine Vera-Anfrage wartet auf die
 *   eigene App, während ein Bauplan an einen freien Knoten geht).
 * - Zurückhalten: Ist eine belegte zulässige Sitzung mindestens HOLD_FACTOR-mal so schnell wie die beste freie, wartet
 *   die Anfrage bis zu HOLD_NANOS auf sie – ein 14B auf einer RTX braucht für einen Plan Sekunden bis Minuten, eine NPU
 *   ein Vielfaches. Danach nimmt sie den freien Platz (die Wartefrist von 30 s in LocalExchange bleibt unberührt).
 * - Byte-Budget: Ist es voll, wird die größte offene Antwort abgebrochen (abbruch an die App, RST zum Plugin).
 *
 * Sperrreihenfolge: Hub-Sperre nie während Ein-/Ausgabe und nie beim Aufruf von Session oder LocalExchange halten –
 * Zuteilungen werden unter der Sperre gesammelt und danach zugestellt.
 *
 * Threads: alle Methoden threadsicher. Fehler: keine.
 */
final class Hub {

    private final Limits limits;
    private final ByteBudget budget;
    private final StatusFile status;
    private final ReentrantLock lock = new ReentrantLock();
    private final List<Session> sessions = new ArrayList<>();
    private final ArrayDeque<LocalExchange> waiting = new ArrayDeque<>();
    private final Set<LocalExchange> exchanges = ConcurrentHashMap.newKeySet();
    private volatile int sessionCount;

    private record Assignment(LocalExchange exchange, Session session) {
    }

    /** So lange darf eine Anfrage auf eine deutlich schnellere, belegte App warten. */
    static final long HOLD_NANOS = 10_000_000_000L;
    static final double HOLD_FACTOR = 4.0;
    /** Gleitender Mittelwert der Messung. */
    static final double ALPHA = 0.3;
    /**
     * Antwort-Bytes je Sekunde je Token/s aus dem hallo, solange keine Sitzung beides hat (gemessen T-024/AK-34: Plan
     * ~2 000 Token, ~6 000 Bytes JSON, mit Lesen des Prompts ~3,6 B/s je Token/s). Danach eicht sich der Faktor an
     * der ersten Sitzung, die leistung meldet und schon gemessen ist.
     */
    static final double DEFAULT_BYTES_PER_TOKEN = 3.0;

    Hub(Limits limits, ByteBudget budget, StatusFile status) {
        this.limits = limits;
        this.budget = budget;
        this.status = status;
    }

    boolean hasApp() {
        return sessionCount > 0;
    }

    List<Session> sessions() {
        lock.lock();
        try {
            return List.copyOf(sessions);
        } finally {
            lock.unlock();
        }
    }

    int waitingCount() {
        lock.lock();
        try {
            return waiting.size();
        } finally {
            lock.unlock();
        }
    }

    /** Neue Sitzung nach gelungenem hallo; eine alte mit demselben Pin-Namen geht mit 1001. */
    void attach(Session s) {
        Session old = null;
        List<Assignment> out = new ArrayList<>();
        lock.lock();
        try {
            for (Session x : sessions) {
                if (x.app.equals(s.app)) {
                    old = x;
                    break;
                }
            }
            if (old != null) {
                sessions.remove(old);
            }
            sessions.add(s);
            sessionCount = sessions.size();
            dispatch(out);
        } finally {
            lock.unlock();
        }
        if (old != null) {
            old.close(1001, "ersetzt", "ersetzt");
        }
        writeStatus();
        deliver(out);
    }

    /** Sitzung ist zu (von Session.close). */
    void detach(Session s) {
        boolean removed;
        lock.lock();
        try {
            removed = sessions.remove(s);
            sessionCount = sessions.size();
        } finally {
            lock.unlock();
        }
        if (removed) {
            writeStatus();
        }
    }

    /** Anfrage einreihen; false: Schlange voll (dann RST). */
    boolean enqueue(LocalExchange e) {
        List<Assignment> out = new ArrayList<>();
        lock.lock();
        try {
            if (waiting.size() >= limits.maxQueue()) {
                return false;
            }
            waiting.add(e);
            dispatch(out);
        } finally {
            lock.unlock();
        }
        deliver(out);
        return true;
    }

    /** Aus der Schlange nehmen; false: Sie war schon zugeteilt (die Zuteilung kommt gleich an). */
    boolean withdraw(LocalExchange e) {
        lock.lock();
        try {
            return waiting.remove(e);
        } finally {
            lock.unlock();
        }
    }

    /** Ein Platz der Sitzung ist frei (Antwort komplett, Abbruch, Zuteilung nicht genutzt). */
    void release(Session s) {
        List<Assignment> out = new ArrayList<>();
        lock.lock();
        try {
            if (s.slots > 0) {
                s.slots--;
            }
            dispatch(out);
        } finally {
            lock.unlock();
        }
        deliver(out);
    }

    void register(LocalExchange e) {
        exchanges.add(e);
    }

    void unregister(LocalExchange e) {
        exchanges.remove(e);
    }

    Set<LocalExchange> exchanges() {
        return exchanges;
    }

    /**
     * Antwortstück reservieren. Budget voll: die größte offene Antwort abbrechen (Abschnitt 4) und noch einmal
     * versuchen. false: Die größte war diese hier – sie ist schon abgebrochen, das Stück verfällt.
     */
    boolean reserveResponse(LocalExchange ex, int n) {
        for (int attempt = 0; attempt < 8; attempt++) {
            if (budget.tryReserve(n)) {
                return true;
            }
            LocalExchange victim = largestOpenResponse();
            if (victim == null || victim == ex) {
                break;
            }
            victim.abortForBudget();
        }
        ex.abortForBudget();
        return false;
    }

    /** Anfragestück reservieren; Budget voll: größte offene Antwort abbrechen. false: kein Platz. */
    boolean reserveRequest(int n) {
        for (int attempt = 0; attempt < 8; attempt++) {
            if (budget.tryReserve(n)) {
                return true;
            }
            LocalExchange victim = largestOpenResponse();
            if (victim == null) {
                return false;
            }
            victim.abortForBudget();
        }
        return false;
    }

    private LocalExchange largestOpenResponse() {
        LocalExchange best = null;
        long bestBytes = 0;
        for (LocalExchange e : exchanges) {
            long b = e.buffered();
            if (e.responseOpen() && b > bestBytes) {
                best = e;
                bestBytes = b;
            }
        }
        return best;
    }

    /** Zurückgehaltene Anfragen erneut verteilen (Takt des Relays, alle paar 100 ms). */
    void tick() {
        List<Assignment> out = new ArrayList<>();
        lock.lock();
        try {
            dispatch(out);
        } finally {
            lock.unlock();
        }
        deliver(out);
    }

    /** Fertige Chat-Antwort: Bytes und Dauer seit der Zuteilung in die Leistung der Sitzung. */
    void measured(Session s, long bytes, long nanos) {
        if (bytes <= 0 || nanos <= 0) {
            return;
        }
        double bps = bytes * 1e9 / nanos;
        lock.lock();
        try {
            s.measured = s.measured == 0 ? bps : ALPHA * bps + (1 - ALPHA) * s.measured;
            s.completed++;
        } finally {
            lock.unlock();
        }
        writeStatus();
    }

    /** Leistung einer Sitzung für die Verteilung (Antwort-Bytes/s); unter der Sperre. */
    double rank(Session s) {
        if (s.measured > 0) {
            return s.measured;
        }
        if (s.leistung > 0) {
            return s.leistung / 10.0 * bytesPerToken();
        }
        // Weder gemessen noch gemeldet (App vor v014): zuerst ausprobieren, dann zählt die Messung.
        return Double.MAX_VALUE;
    }

    /** Eichung: gemessene B/s je gemeldetem Token/s der ersten Sitzung, die beides hat. */
    private double bytesPerToken() {
        for (Session s : sessions) {
            if (s.measured > 0 && s.leistung > 0) {
                return s.measured / (s.leistung / 10.0);
            }
        }
        return DEFAULT_BYTES_PER_TOKEN;
    }

    private static boolean eligible(Session s, LocalExchange e) {
        return !s.isClosing() && (!s.node || e.openToNodes());
    }

    /** Unter der Sperre: wartende Anfragen auf freie Plätze verteilen (Reihenfolge der Ankunft, ohne Head-of-line). */
    private void dispatch(List<Assignment> out) {
        long now = System.nanoTime();
        var it = waiting.iterator();
        while (it.hasNext()) {
            LocalExchange e = it.next();
            Session free = null;
            double freeRank = -1;
            double busyRank = -1;
            for (Session s : sessions) {
                if (!eligible(s, e)) {
                    continue;
                }
                double r = rank(s);
                if (s.slots < s.max) {
                    if (r > freeRank) {
                        free = s;
                        freeRank = r;
                    }
                } else if (r > busyRank) {
                    busyRank = r;
                }
            }
            if (free == null) {
                continue;
            }
            if (busyRank >= HOLD_FACTOR * freeRank && now - e.started() < HOLD_NANOS) {
                continue;
            }
            free.slots++;
            it.remove();
            out.add(new Assignment(e, free));
        }
    }

    private void deliver(List<Assignment> out) {
        for (Assignment a : out) {
            if (!a.exchange().assign(a.session())) {
                release(a.session());
            }
        }
    }

    /**
     * Stand erst unter der Sperre der Statusdatei abfragen: Sonst könnten zwei Threads (Anmelden, Trennen) ihre Stände
     * in vertauschter Reihenfolge schreiben, und die Datei zeigte eine App, die längst weg ist.
     */
    void writeStatus() {
        synchronized (status) {
            List<StatusFile.Entry> apps = new ArrayList<>();
            lock.lock();
            try {
                for (Session s : sessions) {
                    apps.add(new StatusFile.Entry(s.app, s.since, s.node, s.leistung, s.measured, s.completed,
                            s.slots, s.max, s.device));
                }
            } finally {
                lock.unlock();
            }
            status.write(apps);
        }
    }
}
