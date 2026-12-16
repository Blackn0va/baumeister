package com.blackn0va.baumeister.claude;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Ausbau per Cloud-Agent (2026-12-13): Budget, ein Lauf zur Zeit, PR nach dem Ende, main-Wächter, GitHub-REST. */
class AusbauTest {

    @TempDir
    Path dir;

    /** Verstellbare Uhr. */
    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-13T14:00:00Z");

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId z) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    static final class FakeCloud implements Ausbau.Cloud {
        final List<String> started = new ArrayList<>();
        final List<Long> budgets = new ArrayList<>();
        final List<String> interrupted = new ArrayList<>();
        final List<String> models = new ArrayList<>();
        Ausbau.Info info = new Ausbau.Info("running", "", 0, List.of());
        boolean failStart;

        @Override
        public String start(String title, String prompt, String branch, long budgetCents, String model,
                String effort) throws Exception {
            if (failStart) {
                throw new IllegalStateException("beta nicht freigeschaltet");
            }
            started.add(prompt);
            models.add(model + "/" + effort);
            budgets.add(budgetCents);
            return "sesn_test" + started.size();
        }

        @Override
        public Ausbau.Info info(String sessionId) {
            return info;
        }

        @Override
        public void interrupt(String sessionId) {
            interrupted.add(sessionId);
        }
    }

    static final class FakeGit implements Ausbau.Git {
        String main = "aaaaaaaaaaaa";
        boolean branch = true;
        final List<String> prs = new ArrayList<>();

        @Override
        public String headSha(String b) {
            return main;
        }

        @Override
        public boolean branchExists(String b) {
            return branch;
        }

        @Override
        public String pullRequest(String b, String title, String body) {
            prs.add(b + "|" + title + "|" + body);
            return "https://github.com/Blackn0va/baumeister/pull/" + prs.size();
        }

        byte[] zip;

        @Override
        public Optional<Ausbau.Build> latestBuild(Ausbau.Art art) {
            return Optional.of(new Ausbau.Build(7, art == Ausbau.Art.PLUGIN ? "be11a" : "c0ffee", "feat: etwas",
                    "2026-12-13T13:07:52Z", 99, 1234, "x"));
        }

        @Override
        public byte[] artifactZip(Ausbau.Art art, long id) {
            return zip;
        }

        Ausbau.PullState pull;
        List<String> checks = List.of("success");
        final List<String> merges = new ArrayList<>();

        @Override
        public Ausbau.PullState pullState(int number) {
            return pull;
        }

        @Override
        public List<String> checkConclusions(String sha) {
            return checks;
        }

        @Override
        public String merge(int number, String sha, String title) {
            merges.add(number + "|" + sha + "|" + title);
            return "5a32eeede0a29aa37b673d8bfeda69057858084a";
        }
    }

    /** ZIP wie das Artefakt von pruefen.yml: JAR und „<hex>  baumeister-dashboard.jar“. */
    static byte[] artifact(byte[] jar, String sumLine, String extra) throws Exception {
        return artifact("baumeister-dashboard.jar", jar, sumLine, extra);
    }

    static byte[] artifact(String jarName, byte[] jar, String sumLine, String extra) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(out)) {
            z.putNextEntry(new java.util.zip.ZipEntry(jarName));
            z.write(jar);
            z.putNextEntry(new java.util.zip.ZipEntry(jarName + ".sha256"));
            z.write(sumLine.getBytes(StandardCharsets.US_ASCII));
            if (extra != null) {
                z.putNextEntry(new java.util.zip.ZipEntry(extra));
                z.write(1);
            }
        }
        return out.toByteArray();
    }

    private final MutableClock clock = new MutableClock();
    private final FakeCloud cloud = new FakeCloud();
    private final FakeGit git = new FakeGit();

    private Budget budget(double limitEur) throws Exception {
        return new Budget(dir.resolve("verbrauch.properties"), clock, limitEur, 1.0);
    }

    private Ausbau ausbau(Budget b) throws Exception {
        return new Ausbau(dir.resolve("ausbau.json"), clock, b, Optional.of(cloud), Optional.of(git));
    }

    @Test
    void fullRunReservesBudgetOpensPullRequestAndSettlesRealCost() throws Exception {
        Budget b = budget(90);
        Ausbau a = ausbau(b);
        Map<String, Object> run = a.start("Zeig auf der Übersicht die Uhrzeit des letzten Neustarts an.", 10);
        assertEquals("running", run.get("status"));
        assertEquals("ausbau/20261213-140000", run.get("zweig"));
        assertEquals(List.of(1000L), cloud.budgets, "Obergrenze geht als harte Session-Grenze mit (Cent)");
        assertTrue(cloud.started.get(0).contains("git push -u origin ausbau/20261213-140000"));
        assertEquals(10.0, (double) b.status().get("ausgegeben_eur"), 1e-9, "Obergrenze ist reserviert");
        assertThrows(ClaudeService.Failure.class, () -> a.start("noch ein zweiter Wunsch bitte", 5),
                "ein Lauf zur Zeit");
        cloud.info = new Ausbau.Info("idle", "end_turn", 237, List.of("Erledigt: Uhrzeit ergänzt, Tests grün."));
        clock.now = clock.now.plusSeconds(60);
        Map<String, Object> done = a.list().get(0);
        assertEquals(true, done.get("fertig"));
        assertEquals("https://github.com/Blackn0va/baumeister/pull/1", done.get("pr"));
        assertTrue(git.prs.get(0).startsWith("ausbau/20261213-140000|Ausbau: Zeig auf der Übersicht"));
        assertTrue(git.prs.get(0).contains("Erledigt: Uhrzeit ergänzt") && git.prs.get(0).contains("2,37 USD"));
        assertEquals(2.37, (double) b.status().get("ausgegeben_eur"), 1e-9, "Reservierung durch echte Kosten ersetzt");
        assertNull(done.get("warnung"));
        // Nach dem Neuladen (Neustart der Anbindung) ist alles noch da und wird nicht doppelt abgerechnet.
        Ausbau again = ausbau(budget(90));
        assertEquals("https://github.com/Blackn0va/baumeister/pull/1", again.list().get(0).get("pr"));
        assertEquals(2.37, (double) budget(90).status().get("ausgegeben_eur"), 1e-9);
    }

    @Test
    void refusesWithoutTokenWithoutBudgetAndBadInput() throws Exception {
        Ausbau noGit = new Ausbau(dir.resolve("a1.json"), clock, budget(90), Optional.of(cloud), Optional.empty());
        assertTrue(noGit.missing().contains("GitHub-Zeichen"));
        // Wie in Main: ohne Zeichen gibt es auch keine Cloud – trotzdem muss das Zeichen als Ursache genannt werden.
        Ausbau wieMain = new Ausbau(dir.resolve("a2.json"), clock, budget(90), Optional.empty(), Optional.empty(), true);
        assertTrue(wieMain.missing().contains("GitHub-Zeichen"), wieMain.missing());
        Ausbau ohneSchlüssel = new Ausbau(dir.resolve("a3.json"), clock, budget(90), Optional.empty(), Optional.empty(),
                false);
        assertTrue(ohneSchlüssel.missing().contains("API-Schlüssel"));
        assertEquals(503, assertThrows(ClaudeService.Failure.class, () -> noGit.start("ein gültiger Wunsch hier", 5))
                .status);
        Ausbau a = ausbau(budget(3));
        assertEquals(402, assertThrows(ClaudeService.Failure.class, () -> a.start("ein gültiger Wunsch hier", 5))
                .status, "5 USD Obergrenze passen nicht in 3 € Monatsbudget");
        assertEquals(400, assertThrows(ClaudeService.Failure.class, () -> a.start("kurz", 1)).status);
        assertEquals(400, assertThrows(ClaudeService.Failure.class, () -> a.start("ein gültiger Wunsch hier", 51))
                .status);
        assertEquals(400, assertThrows(ClaudeService.Failure.class, () -> a.start("ein Wunsch mit \u0007 Glocke", 1))
                .status);
        assertTrue(cloud.started.isEmpty());
    }

    @Test
    void modelAndEffortComeOnlyFromTheFixedListAndDefaultToOpusHigh() throws Exception {
        Budget b = budget(90);
        Ausbau a = ausbau(b);
        // Nicht erlaubt: frei erfundenes Modell, Mythos (nur verifizierte Organisationen), unbekannter Aufwand.
        for (String[] bad : new String[][] {{"gpt-9", "high"}, {"claude-mythos-5-2", "high"},
                {"claude-fable-5-2", "ultra"}, {"claude-opus-5-5\n", "high"}}) {
            assertEquals(400, assertThrows(ClaudeService.Failure.class,
                    () -> a.start("ein gültiger Wunsch hier", 5, bad[0], bad[1])).status, String.join("/", bad));
        }
        assertTrue(cloud.started.isEmpty(), "abgelehnt wird vor der Cloud");
        assertEquals(0.0, (double) b.status().get("ausgegeben_eur"), 1e-9, "und vor der Reservierung");
        Map<String, Object> run = a.start("ein gültiger Wunsch mit dem stärksten Modell", 30, "claude-fable-5-2", "max");
        assertEquals(List.of("claude-fable-5-2/max"), cloud.models);
        assertEquals("claude-fable-5-2", run.get("modell"));
        assertEquals("max", run.get("aufwand"));
        assertEquals("claude-fable-5-2", ausbau(budget(90)).list().get(0).get("modell"), "bleibt nach Neustart");
        a.stop(String.valueOf(run.get("id")));
        cloud.info = new Ausbau.Info("idle", "end_turn", 0, List.of());
        clock.now = clock.now.plusSeconds(60);
        a.list();
        a.start("ohne Angabe gilt die Vorgabe", 1);
        assertEquals("claude-opus-5-5/high", cloud.models.get(1));
    }

    @Test
    void failedStartGivesTheReservationBack() throws Exception {
        Budget b = budget(90);
        Ausbau a = ausbau(b);
        cloud.failStart = true;
        Map<String, Object> run = a.start("ein gültiger Wunsch für den Test", 20);
        assertEquals("fehler", run.get("status"));
        assertTrue(String.valueOf(run.get("fehler")).contains("beta nicht freigeschaltet"));
        assertEquals(0.0, (double) b.status().get("ausgegeben_eur"), 1e-9);
        cloud.failStart = false;
        assertEquals("running", a.start("danach geht ein neuer Lauf", 1).get("status"));
    }

    @Test
    void noBranchMeansNoPullRequestAndChangedMainIsFlagged() throws Exception {
        Ausbau a = ausbau(budget(90));
        a.start("ein Wunsch, der nichts ändern wird", 2);
        git.branch = false;
        git.main = "bbbbbbbbbbbb";
        cloud.info = new Ausbau.Info("idle", "end_turn", 40, List.of("Der Wunsch ist zu groß, nichts geschoben."));
        Map<String, Object> done = a.list().get(0);
        assertNull(done.get("pr"));
        assertTrue(String.valueOf(done.get("ergebnis")).startsWith("Kein Zweig"));
        assertTrue(String.valueOf(done.get("warnung")).contains("aaaaaaa → bbbbbbb"));
        assertTrue(git.prs.isEmpty());
    }

    @Test
    void stopInterruptsTheRunningSessionAndBudgetReachedEndsTheRun() throws Exception {
        Ausbau a = ausbau(budget(90));
        String id = (String) a.start("ein Wunsch zum Anhalten im Test", 3).get("id");
        a.stop(id);
        assertEquals(List.of("sesn_test1"), cloud.interrupted);
        assertThrows(ClaudeService.Failure.class, () -> a.stop("gibtsnicht"));
        cloud.info = new Ausbau.Info("idle", "budget_reached", 300, List.of("…"));
        assertEquals(true, a.list().get(0).get("fertig"));
        // Nur alle 15 s neu fragen – derselbe Abruf direkt danach geht nicht an die Cloud.
        cloud.info = new Ausbau.Info("running", "", 0, List.of());
        assertEquals("budget_reached", a.list().get(0).get("stopp"));
    }

    @Test
    void fetchChecksTheJarAgainstItsChecksumFile() throws Exception {
        Ausbau a = ausbau(budget(90));
        byte[] jar = "PK-fake-jar".getBytes(StandardCharsets.US_ASCII);
        String hex = Ausbau.sha256(jar);
        git.zip = artifact(jar, hex + "  baumeister-dashboard.jar\n", null);
        Map<String, Object> m = a.fetch(99);
        assertEquals(hex, m.get("sha256"));
        assertEquals("PK-fake-jar", new String(java.util.Base64.getDecoder().decode((String) m.get("jar_base64")),
                StandardCharsets.US_ASCII));
        git.zip = artifact(jar, "0".repeat(64) + "  baumeister-dashboard.jar\n", null);
        assertTrue(assertThrows(ClaudeService.Failure.class, () -> a.fetch(99)).getMessage().contains("Prüfsumme"));
        git.zip = artifact(jar, hex + "  baumeister-dashboard.jar\n", "boese.sh");
        assertTrue(assertThrows(ClaudeService.Failure.class, () -> a.fetch(99)).getMessage().contains("boese.sh"));
        git.zip = "kein zip".getBytes(StandardCharsets.US_ASCII);
        assertThrows(ClaudeService.Failure.class, () -> a.fetch(99));
        assertEquals("c0ffee", a.build().get("commit"));
    }

    @Test
    void mergeOnlyWhenOpenOwnBranchMergeableAndAllChecksGreen() throws Exception {
        Ausbau a = ausbau(budget(90));
        Map<String, Object> run = a.start("Bitte eine Kachel ergänzen.", 5);
        String id = (String) run.get("id");
        String branch = (String) run.get("zweig");
        assertEquals(409, assertThrows(ClaudeService.Failure.class, () -> a.merge(id)).status, "läuft noch");
        cloud.info = new Ausbau.Info("idle", "end_turn", 120, List.of("fertig"));
        clock.now = clock.now.plusSeconds(60);
        a.list();
        String head = "a".repeat(40);
        git.pull = new Ausbau.PullState("open", false, true, "ausbau/fremd", head, "Ausbau: x");
        assertTrue(assertThrows(ClaudeService.Failure.class, () -> a.merge(id)).getMessage().contains("nicht zu"));
        git.pull = new Ausbau.PullState("open", false, null, branch, head, "Ausbau: x");
        assertTrue(assertThrows(ClaudeService.Failure.class, () -> a.merge(id)).getMessage().contains("prüft noch"));
        git.pull = new Ausbau.PullState("open", false, false, branch, head, "Ausbau: x");
        assertTrue(assertThrows(ClaudeService.Failure.class, () -> a.merge(id)).getMessage().contains("Konflikt"));
        git.pull = new Ausbau.PullState("open", false, true, branch, head, "Ausbau: x");
        git.checks = List.of();
        assertTrue(assertThrows(ClaudeService.Failure.class, () -> a.merge(id)).getMessage().contains("keine Prüfung"));
        git.checks = java.util.Arrays.asList("success", null);
        assertTrue(assertThrows(ClaudeService.Failure.class, () -> a.merge(id)).getMessage().contains("laufen noch"));
        git.checks = List.of("success", "failure");
        assertTrue(assertThrows(ClaudeService.Failure.class, () -> a.merge(id)).getMessage().contains("rot"));
        assertTrue(git.merges.isEmpty(), "keiner der Fälle hat gemergt");
        git.checks = List.of("success", "skipped");
        assertTrue(a.merge(id).contains("5a32eee"));
        assertEquals("1|" + head + "|Ausbau: x (#1)", git.merges.get(0), "genau der geprüfte Kopf");
        assertEquals(409, assertThrows(ClaudeService.Failure.class, () -> a.merge(id)).status, "nur einmal");
    }

    @Test
    void prMergedOnGitHubIsMarkedAndNotOfferedAgain() throws Exception {
        Ausbau a = ausbau(budget(90));
        String id = (String) a.start("Bitte eine Kachel ergänzen.", 5).get("id");
        String branch = "ausbau/" + id;
        cloud.info = new Ausbau.Info("idle", "end_turn", 120, List.of("fertig"));
        git.pull = new Ausbau.PullState("open", false, true, branch, "a".repeat(40), "t");
        clock.now = clock.now.plusSeconds(60);
        assertNull(a.list().get(0).get("gemergt"), "offen: nichts markiert");
        git.pull = new Ausbau.PullState("closed", true, null, branch, "a".repeat(40), "t");
        clock.now = clock.now.plusSeconds(60);
        assertNull(a.list().get(0).get("gemergt"), "erst nach PR_SYNC_MS wieder gefragt");
        clock.now = clock.now.plusMillis(Ausbau.PR_SYNC_MS);
        assertEquals("auf GitHub", a.list().get(0).get("gemergt"));
        assertTrue(assertThrows(ClaudeService.Failure.class, () -> a.merge(id)).getMessage().contains("Schon"));
    }

    @Test
    void pluginArtifactsAreFetchedByTheirOwnNameOnly() throws Exception {
        Ausbau a = ausbau(budget(90));
        byte[] jar = "PK-plugin".getBytes(StandardCharsets.US_ASCII);
        String hex = Ausbau.sha256(jar);
        git.zip = artifact("Baumeister-0.2.0.jar", jar, hex + "  Baumeister-0.2.0.jar\n", null);
        Map<String, Object> m = a.fetch(Ausbau.Art.PLUGIN, 99);
        assertEquals("Baumeister-0.2.0.jar", m.get("datei"));
        assertEquals(hex, m.get("sha256"));
        assertEquals("be11a", a.build(Ausbau.Art.PLUGIN).get("commit"));
        // Ein Dashboard-JAR geht nicht als Plugin durch und umgekehrt.
        assertTrue(assertThrows(ClaudeService.Failure.class, () -> a.fetch(Ausbau.Art.DASHBOARD, 99)).getMessage()
                .contains("Unerwartete Datei"));
        git.zip = artifact(jar, hex + "  baumeister-dashboard.jar\n", null);
        assertThrows(ClaudeService.Failure.class, () -> a.fetch(Ausbau.Art.PLUGIN, 99));
        // Pfade und fremde Namen werden abgewiesen, ebenso eine Prüfsumme mit anderem Dateinamen.
        git.zip = artifact("../Baumeister-0.2.0.jar", jar, hex + "  ../Baumeister-0.2.0.jar\n", null);
        assertThrows(ClaudeService.Failure.class, () -> a.fetch(Ausbau.Art.PLUGIN, 99));
        git.zip = artifact("Baumeister-0.2.0.jar", jar, hex + "  Baumeister-9.9.9.jar\n", null);
        assertTrue(assertThrows(ClaudeService.Failure.class, () -> a.fetch(Ausbau.Art.PLUGIN, 99)).getMessage()
                .contains("Prüfsumme"));
    }

    @Test
    void gitHubRestOnlyTakesMainArtifactsWithMatchingDigest() throws Exception {
        byte[] zip = "das-zip".getBytes(StandardCharsets.US_ASCII);
        String digest = "sha256:" + Ausbau.sha256(zip);
        java.util.Map<String, String> meta = new java.util.concurrent.ConcurrentHashMap<>();
        meta.put("5", "{\"name\":\"baumeister-dashboard-abc\",\"expired\":false,\"digest\":\"" + digest
                + "\",\"workflow_run\":{\"head_branch\":\"main\"}}");
        meta.put("6", "{\"name\":\"baumeister-dashboard-abc\",\"expired\":false,\"digest\":\"" + digest
                + "\",\"workflow_run\":{\"head_branch\":\"ausbau/x\"}}");
        meta.put("7", "{\"name\":\"baumeister-dashboard-abc\",\"expired\":false,\"digest\":\"sha256:"
                + "0".repeat(64) + "\",\"workflow_run\":{\"head_branch\":\"main\"}}");
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
        s.createContext("/", ex -> {
            String path = ex.getRequestURI().getPath();
            byte[] b;
            int code = 200;
            if (path.matches("/repos/o/r/actions/artifacts/\\d+")) {
                b = meta.getOrDefault(path.substring(path.lastIndexOf('/') + 1), "{}").getBytes(StandardCharsets.UTF_8);
            } else if (path.matches("/repos/o/r/actions/artifacts/\\d+/zip")) {
                b = zip;
            } else {
                code = 404;
                b = "{}".getBytes(StandardCharsets.UTF_8);
            }
            ex.sendResponseHeaders(code, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        s.start();
        try {
            GitHubRest g = new GitHubRest(URI.create("http://127.0.0.1:" + s.getAddress().getPort()), "o/r", "tok");
            assertEquals("das-zip", new String(g.artifactZip(Ausbau.Art.DASHBOARD, 5), StandardCharsets.US_ASCII));
            assertTrue(assertThrows(Exception.class, () -> g.artifactZip(Ausbau.Art.DASHBOARD, 6)).getMessage()
                    .contains("nicht von main"));
            assertTrue(assertThrows(Exception.class, () -> g.artifactZip(Ausbau.Art.DASHBOARD, 7)).getMessage()
                    .contains("Prüfsumme"));
            // Ein Dashboard-Artefakt ist kein Plugin-Artefakt (Präfix).
            assertTrue(assertThrows(Exception.class, () -> g.artifactZip(Ausbau.Art.PLUGIN, 5)).getMessage()
                    .contains("nicht von main"));
            assertTrue(GitHubRest.BLOB.matcher("productionresultssa15.blob.core.windows.net").matches());
            assertFalse(GitHubRest.BLOB.matcher("evil.example.net").matches());
            assertFalse(GitHubRest.BLOB.matcher("x.blob.core.windows.net.evil.example").matches());
        } finally {
            s.stop(0);
        }
    }

    @Test
    void systemPromptKeepsTheRules() {
        String s = Ausbau.system();
        assertTrue(s.contains("Nie auf main schieben"));
        assertTrue(s.contains("script-src 'self'"));
        assertTrue(s.contains("Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"));
        assertTrue(s.contains("Offene Wünsche") && s.contains("1 bis 3"), "offene Wünsche werden umgesetzt");
        assertTrue(s.contains("src/ (Plugin)") && s.contains("bash lib/holen.sh && mvn -q"), "Plugin gehört dazu");
        assertTrue(Ausbau.prompt("x", "ausbau/1").contains("bash lib/holen.sh && mvn -q package"),
                "Auftrag nennt den Plugin-Bau");
        assertTrue(SdkCloud.HOSTS.containsAll(List.of("hub.spigotmc.org", "cdn.modrinth.com", "maven.maxhenkel.de",
                "repo.codemc.io")), "Container erreicht die Quellen von lib/holen.sh");
        assertEquals("Ausbau: erste Zeile", Ausbau.title("erste Zeile\nzweite Zeile"));
    }

    @Test
    void gitHubRestUsesFixedPathsTokenAndNoRedirects() throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 4);
        s.createContext("/", ex -> {
            String path = ex.getRequestURI().getRawPath() + (ex.getRequestURI().getRawQuery() == null ? ""
                    : "?" + ex.getRequestURI().getRawQuery());
            seen.add(ex.getRequestMethod() + " " + path + " " + ex.getRequestHeaders().getFirst("Authorization"));
            String body;
            int code;
            if (path.equals("/repos/o/r/git/ref/heads/main")) {
                code = 200;
                body = "{\"object\":{\"sha\":\"abc123\"}}";
            } else if (path.equals("/repos/o/r/branches/ausbau%2F1")) {
                code = 200;
                body = "{}";
            } else if (path.equals("/repos/o/r/branches/ausbau%2F2")) {
                code = 302;
                body = "";
                // Ziel am selben Fake-Server: Folgte der Client, stünde „/falle“ in seen (vorher evil.example – das
                // scheiterte auch beim Folgen, der Test unterschied NEVER und NORMAL nicht; Gegenprobe 2026-12-13).
                ex.getResponseHeaders().set("Location", "http://127.0.0.1:" + ex.getLocalAddress().getPort() + "/falle");
            } else if (path.equals("/repos/o/r/pulls") && ex.getRequestMethod().equals("POST")) {
                code = 422;
                body = "{\"message\":\"exists\"}";
            } else if (path.startsWith("/repos/o/r/pulls?state=all&head=o%3Aausbau%2F1")) {
                code = 200;
                body = "[{\"html_url\":\"https://github.com/o/r/pull/7\"}]";
            } else {
                code = 404;
                body = "{}";
            }
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(code, b.length == 0 ? -1 : b.length);
            if (b.length > 0) {
                ex.getResponseBody().write(b);
            }
            ex.close();
        });
        s.start();
        try {
            GitHubRest g = new GitHubRest(URI.create("http://127.0.0.1:" + s.getAddress().getPort()), "o/r", "tok");
            assertEquals("abc123", g.headSha("main"));
            assertTrue(g.branchExists("ausbau/1"));
            assertFalse(g.branchExists("ausbau/9"));
            assertThrows(Exception.class, () -> g.branchExists("ausbau/2"), "Weiterleitung wird nicht verfolgt");
            assertEquals("https://github.com/o/r/pull/7", g.pullRequest("ausbau/1", "t", "b"));
            assertTrue(seen.stream().allMatch(x -> x.endsWith(" Bearer tok")), seen.toString());
            assertTrue(seen.stream().noneMatch(x -> x.contains("/falle")), seen.toString());
            assertThrows(IllegalArgumentException.class, () -> new GitHubRest("o/r/../x", "t"));
        } finally {
            s.stop(0);
        }
    }
}
