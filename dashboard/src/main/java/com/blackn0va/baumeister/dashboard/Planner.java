package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Geplanter Neustart/Stopp mit Ansage im Spiel.
 *
 * Vorher: Auf dem Server gab es keine Konsole und kein RCON – ein Neustart kam für Spieler ohne Vorwarnung
 * (Gedaechtnis.md, „Vor einem Neustart kann man im Spiel nichts ankündigen“). Jetzt sagt der Planer über RCON
 * {@code say} an: beim Planen und bei 10/5/2/1 min sowie 30/10/5–1 s Rest. Erst dann geht die Aktion an den Helfer.
 * Ohne RCON (Server aus, RCON nicht eingerichtet) läuft der Plan trotzdem – die Ansage ist Komfort, kein Schutz.
 *
 * Es gibt höchstens einen Plan zur Zeit. Wer einen zweiten will, bricht den ersten ab – sonst liefe ein Stopp in
 * einen gerade geplanten Rechnerneustart hinein.
 *
 * Threads: {@link #tick()} läuft aus dem Takt-Thread (jede Sekunde), die übrigen aus HTTP-Threads; alles synchronized.
 * Fehler: Scheitert die Aktion, steht der Grund in {@link #lastResult()} und im Log; der Plan ist danach beendet.
 */
final class Planner {

    enum Kind {
        MC_RESTART("Neustart des Minecraft-Servers", "dienst restart minecraft"),
        MC_STOP("Stopp des Minecraft-Servers", "dienst stop minecraft"),
        HOST_REBOOT("Neustart des ganzen Servers", "rechner neustart");

        final String text;
        final String request;

        Kind(String text, String request) {
            this.text = text;
            this.request = request;
        }
    }

    record Plan(Kind kind, Instant due, String by) {
    }

    static final int MAX_DELAY_SECONDS = 3600;
    private static final List<Integer> MARKS = List.of(600, 300, 120, 60, 30, 10, 5, 4, 3, 2, 1);
    private static final Logger LOG = Logger.getLogger("dashboard");

    private final Clock clock;
    private final Consumer<String> announce;
    private final Commands.Privileged helper;
    private Plan plan;
    private int lastMark = Integer.MAX_VALUE;
    private String lastResult = "";

    Planner(Clock clock, Consumer<String> announce, Commands.Privileged helper) {
        this.clock = clock;
        this.announce = announce;
        this.helper = helper;
    }

    synchronized Plan schedule(Kind kind, int seconds, String by) {
        if (plan != null) {
            throw new IllegalStateException("Es ist schon ein " + plan.kind.text + " geplant – erst abbrechen.");
        }
        if (seconds < 0 || seconds > MAX_DELAY_SECONDS) {
            throw new IllegalArgumentException("Vorlauf muss zwischen 0 und " + MAX_DELAY_SECONDS + " s liegen.");
        }
        plan = new Plan(kind, clock.instant().plusSeconds(seconds), by);
        lastMark = seconds;
        LOG.info("dashboard | plan_angelegt | art=" + kind + " vorlauf_s=" + seconds + " von=" + by);
        if (seconds > 0) {
            announce.accept(kind.text + " in " + human(seconds) + ".");
        }
        if (seconds == 0) {
            tick();
        }
        return plan;
    }

    synchronized boolean cancel(String by) {
        if (plan == null) {
            return false;
        }
        LOG.info("dashboard | plan_abgebrochen | art=" + plan.kind + " von=" + by);
        announce.accept(plan.kind.text + " abgebrochen.");
        lastResult = plan.kind.text + " abgebrochen.";
        plan = null;
        return true;
    }

    synchronized Optional<Plan> current() {
        return Optional.ofNullable(plan);
    }

    synchronized String lastResult() {
        return lastResult;
    }

    /** Einmal je Sekunde: Ansagen und, wenn fällig, die Aktion. */
    synchronized void tick() {
        if (plan == null) {
            return;
        }
        long remaining = Duration.between(clock.instant(), plan.due).toMillis();
        int seconds = (int) Math.ceil(remaining / 1000.0);
        if (seconds > 0) {
            for (int mark : MARKS) {
                if (seconds <= mark && mark < lastMark) {
                    // Eine Marke überschritten. Ging ein Takt verloren (GC-Pause), stimmt „seconds“ und nicht die
                    // Marke – deshalb wird die tatsächliche Restzeit angesagt.
                    lastMark = mark;
                    announce.accept(plan.kind.text + " in " + human(seconds) + ".");
                    break;
                }
            }
            return;
        }
        Plan p = plan;
        plan = null;
        announce.accept(p.kind.text + " – jetzt.");
        try {
            Commands.Result r = helper.call(p.kind.request);
            lastResult = r.ok() ? p.kind.text + " ausgelöst." : p.kind.text + " gescheitert: " + r.output().strip();
            LOG.info("dashboard | plan_ausgeführt | art=" + p.kind + " exit=" + r.exit() + " von=" + p.by);
        } catch (IOException e) {
            lastResult = p.kind.text + " gescheitert: " + e.getMessage();
            LOG.warning("dashboard | plan_fehler | art=" + p.kind + " grund=" + e.getMessage());
        }
    }

    synchronized Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        if (plan != null) {
            m.put("art", plan.kind.name());
            m.put("text", plan.kind.text);
            m.put("fällig_ms", plan.due.toEpochMilli());
            m.put("rest_s", Math.max(0, (int) Math.ceil(Duration.between(clock.instant(), plan.due).toMillis()
                    / 1000.0)));
            m.put("von", plan.by);
        }
        m.put("letztes", lastResult);
        return m;
    }

    static String human(int seconds) {
        if (seconds >= 60 && seconds % 60 == 0) {
            int min = seconds / 60;
            return min == 1 ? "1 Minute" : min + " Minuten";
        }
        return seconds == 1 ? "1 Sekunde" : seconds + " Sekunden";
    }
}
