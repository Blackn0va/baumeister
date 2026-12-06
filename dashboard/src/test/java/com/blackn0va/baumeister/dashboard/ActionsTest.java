package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/** Planer, erlaubte Aktionen im Java-Teil und die Aktionsliste des root-Helfers (im Probelauf). */
class ActionsTest {

    private static final Instant T0 = Instant.parse("2026-12-06T12:00:00Z");

    /** Helfer-Attrappe: merkt sich jede Zeile, antwortet „#ende 0“. */
    static final class RecordingHelper implements Commands.Privileged {
        final List<String> calls = new ArrayList<>();
        final List<byte[]> bodies = new ArrayList<>();

        @Override
        public synchronized Commands.Result call(String request, byte[] body) {
            calls.add(request);
            bodies.add(body);
            return new Commands.Result(0, "");
        }
    }

    @Test
    void plannerAnnouncesAtMarksAndRunsHelperWhenDue() {
        TestClock clock = new TestClock(T0);
        List<String> said = new ArrayList<>();
        RecordingHelper helper = new RecordingHelper();
        Planner p = new Planner(clock, said::add, helper);
        p.schedule(Planner.Kind.MC_RESTART, 65, "10.0.0.2");
        assertEquals(List.of("Neustart des Minecraft-Servers in 65 Sekunden."), said);
        for (int i = 0; i < 64; i++) {
            clock.advance(Duration.ofSeconds(1));
            p.tick();
        }
        assertEquals(List.of(), helper.calls, "vor Ablauf nichts ausgeführt");
        assertTrue(said.contains("Neustart des Minecraft-Servers in 1 Minute."));
        assertTrue(said.contains("Neustart des Minecraft-Servers in 10 Sekunden."));
        assertTrue(said.contains("Neustart des Minecraft-Servers in 1 Sekunde."));
        clock.advance(Duration.ofSeconds(1));
        p.tick();
        assertEquals(List.of("dienst restart minecraft"), helper.calls);
        assertTrue(p.current().isEmpty());
        p.tick();
        assertEquals(1, helper.calls.size(), "genau einmal");
    }

    @Test
    void plannerAllowsOnlyOnePlanAndCancels() {
        TestClock clock = new TestClock(T0);
        List<String> said = new ArrayList<>();
        RecordingHelper helper = new RecordingHelper();
        Planner p = new Planner(clock, said::add, helper);
        p.schedule(Planner.Kind.HOST_REBOOT, 300, "a");
        assertThrows(IllegalStateException.class, () -> p.schedule(Planner.Kind.MC_STOP, 0, "b"));
        assertThrows(IllegalArgumentException.class, () -> new Planner(clock, said::add, helper)
                .schedule(Planner.Kind.MC_STOP, Planner.MAX_DELAY_SECONDS + 1, "c"));
        assertTrue(p.cancel("a"));
        clock.advance(Duration.ofSeconds(400));
        p.tick();
        assertEquals(List.of(), helper.calls, "abgebrochen heißt: nie ausgeführt");
        p.schedule(Planner.Kind.MC_STOP, 0, "b");
        assertEquals(List.of("dienst stop minecraft"), helper.calls, "Vorlauf 0 sofort");
    }

    private Dashboard dashboard(RecordingHelper helper, List<List<String>> localCalls) throws IOException {
        Properties p = new Properties();
        p.setProperty("tls", "nein");
        p.setProperty("adresse", "127.0.0.1");
        DashboardConfig cfg = DashboardConfig.from(p, null);
        Commands.Local local = (argv, timeout) -> {
            localCalls.add(argv);
            return new Commands.Result(0, "");
        };
        return new Dashboard(cfg, new TestClock(T0), local, helper,
                new Rcon("127.0.0.1", 1, "", Duration.ofSeconds(1)), new HostStats(Path.of("."), Path.of("."),
                List.of()));
    }

    @Test
    void javaSideAllowsOnlyListedServiceActionsAndUnits() throws Exception {
        RecordingHelper helper = new RecordingHelper();
        List<List<String>> local = new ArrayList<>();
        Dashboard d = dashboard(helper, local);
        d.serviceAction("baumeister-relay", "restart", "x");
        d.serviceAction("minecraft", "start", "x");
        assertThrows(Dashboard.UserError.class, () -> d.serviceAction("ssh", "restart", "x"));
        assertThrows(Dashboard.UserError.class, () -> d.serviceAction("minecraft", "stop", "x"),
                "Stopp nur über den Planer (mit Ansage)");
        assertThrows(Dashboard.UserError.class, () -> d.serviceAction("minecraft", "start; reboot", "x"));
        assertThrows(Dashboard.UserError.class, () -> d.packageAction("dist-upgrade", "x"));
        assertThrows(Dashboard.UserError.class, () -> d.plan("rechner", "aus", 0, "x"));
        assertEquals(List.of("dienst restart baumeister-relay", "dienst start minecraft"), helper.calls);

        d.journal("minecraft.service", 50);
        assertThrows(Dashboard.UserError.class, () -> d.journal("ssh.service --since=yesterday", 50));
        assertThrows(Dashboard.UserError.class, () -> d.journal("nginx.service", 50));
        assertEquals(List.of("journalctl", "-u", "minecraft.service", "-n", "50", "--no-pager", "-q", "-o",
                "short-iso"), local.get(local.size() - 1));
    }

    @Test
    void playerActionsValidateNamesAndNeedRcon() throws Exception {
        Dashboard d = dashboard(new RecordingHelper(), new ArrayList<>());
        Dashboard.UserError bad = assertThrows(Dashboard.UserError.class,
                () -> d.playerAction("kick", "Alex op Eve", "x"));
        assertEquals(400, bad.status);
        assertThrows(Dashboard.UserError.class, () -> d.playerAction("execute", "Alex", "x"));
        Dashboard.UserError noRcon = assertThrows(Dashboard.UserError.class, () -> d.playerAction("kick", "Alex", "x"));
        assertEquals(409, noRcon.status, "ohne RCON klare Meldung statt Absturz");
        assertTrue(Dashboard.PLAYER.matcher(".BedrockSpieler").matches(), "Floodgate-Präfix erlaubt");
        assertThrows(Dashboard.UserError.class, () -> d.console("list\nop Eve", "x"));
    }

    @Test
    void helperOutputWithoutEndLineCountsAsFailure() throws IOException {
        assertEquals(new Commands.Result(0, "ok"), Commands.parseHelperOutput("ok\n#ende 0\n"));
        assertEquals(new Commands.Result(3, "läuft"), Commands.parseHelperOutput("läuft\n#ende 3"));
        assertThrows(IOException.class, () -> Commands.parseHelperOutput("halb fertig"));
        assertThrows(IOException.class, () -> Commands.parseHelperOutput(""));
        assertTrue(Commands.REQUEST.matcher("dienst restart minecraft").matches());
        assertTrue(!Commands.REQUEST.matcher("dienst restart minecraft;reboot").matches());
        assertTrue(!Commands.REQUEST.matcher("dienst  restart").matches());
    }

    // ---------------------------------------------------------------- Helfer-Skript im Probelauf

    private static String helper(Path dir, String input) throws Exception {
        Path script = Path.of("deploy", "baumeister-dashboard-helfer").toAbsolutePath();
        Path in = dir.resolve("eingabe");
        Files.write(in, input.getBytes(StandardCharsets.UTF_8));
        ProcessBuilder pb = new ProcessBuilder("bash", script.toString()).redirectErrorStream(true)
                .redirectInput(in.toFile());
        pb.environment().put("BAUMEISTER_HELFER_PROBELAUF", "1");
        Process pr;
        try {
            pr = pb.start();
        } catch (IOException e) {
            Assumptions.abort("bash fehlt – Helfer-Test nur mit bash (Git Bash/Linux)");
            throw e;
        }
        String out = new String(pr.getInputStream().readAllBytes(), StandardCharsets.UTF_8).replace("\r", "");
        assertTrue(pr.waitFor(20, TimeUnit.SECONDS));
        return out;
    }

    @Test
    void helperScriptRunsOnlyListedActions(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        assertEquals("probelauf: systemctl restart --no-block minecraft.service\n#ende 0\n",
                helper(dir, "dienst restart minecraft\n"));
        assertEquals("probelauf: systemctl restart baumeister-relay.service\n#ende 0\n",
                helper(dir, "dienst restart baumeister-relay\n"));
        assertEquals("probelauf: systemctl --no-block reboot\n#ende 0\n", helper(dir, "rechner neustart"));
        assertEquals("probelauf: systemctl start --no-block minecraft-backup.service\n#ende 0\n",
                helper(dir, "dienst start minecraft-backup\n"));
        for (String evil : List.of("dienst restart ssh\n", "dienst restart minecraft; reboot\n",
                "$(reboot)\n", "dienst stop baumeister-relay\n", "dienst restart minecraft \n",
                "rechner aus\n", "\n", "")) {
            String out = helper(dir, evil);
            assertTrue(out.endsWith("#ende 2\n"), "abgelehnt: " + evil.strip() + " → " + out);
            assertTrue(!out.contains("probelauf:"), "nichts ausgeführt: " + evil.strip());
        }
        // Nur die erste Zeile zählt: Eine zweite Zeile wird nie ausgeführt.
        assertEquals("probelauf: systemctl stop --no-block minecraft.service\n#ende 0\n",
                helper(dir, "dienst stop minecraft\nrechner neustart\n"));
    }
}
