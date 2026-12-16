package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Link-Downloader (2026-12-14): Adressprüfung, Auftrag, Fortschritt, Dateizugriff und die Helfer-Befehle. */
class DownloadsTest {

    @TempDir
    Path dir;

    /** Helfer-Attrappe: merkt sich Zeilen, „download aktiv“ liefert die eingetragenen Kennungen. */
    static final class FakeHelper implements Commands.Privileged {
        final List<String> calls = new ArrayList<>();
        final List<String> active = new ArrayList<>();

        @Override
        public synchronized Commands.Result call(String request, byte[] body) {
            calls.add(request);
            if (request.equals("download aktiv")) {
                return new Commands.Result(0, String.join("\n", active) + "\n");
            }
            return new Commands.Result(0, "gestartet");
        }
    }

    @Test
    void urlCheckAcceptsPublicHttpAndRefusesHomeNetworkAndTricks() throws Exception {
        assertEquals("https://example.com/watch?v=abc", Downloads.checkUrl("  https://example.com/watch?v=abc "));
        assertEquals("http://media.example.org/live/index.m3u8", Downloads.checkUrl("http://media.example.org/live/index.m3u8"));
        for (String bad : List.of("ftp://example.com/x.mp4", "file:///etc/passwd", "https://localhost/x",
                "http://127.0.0.1:18090/v1/ausbau", "http://192.168.178.1/", "http://10.0.0.5/a",
                "http://172.20.1.1/a", "http://169.254.169.254/latest", "https://user:pw@example.com/x",
                "https://example.com/a b", "-o /tmp/x https://example.com", "https://router/", "http://[::1]/x",
                "https://dev01.fritz.box/x", "https://nas.local/x", "javascript:alert(1)", "")) {
            assertThrows(Dashboard.UserError.class, () -> Downloads.checkUrl(bad), bad);
        }
    }

    @Test
    void startWritesTheJobAndCallsTheHelperWithAFixedLine() throws Exception {
        FakeHelper h = new FakeHelper();
        Downloads d = new Downloads(dir.resolve("downloads"), new TestClock(Instant.parse("2026-12-14T09:30:00Z")), h);
        String id = (String) d.start("https://example.com/video", "720", 30, "t").get("id");
        assertTrue(Downloads.ID.matcher(id).matches(), id);
        assertEquals("download start " + id + " 720 30", h.calls.get(h.calls.size() - 1));
        assertTrue(Commands.REQUEST.matcher(h.calls.get(h.calls.size() - 1)).matches(), "passt durch die erste Schranke");
        Path job = dir.resolve("downloads").resolve(id);
        assertEquals("https://example.com/video\n", Files.readString(job.resolve("url.txt")));
        assertTrue(Files.exists(job.resolve("ausgabe.log")), "Log legt das Dashboard selbst an (nicht root)");

        assertThrows(Dashboard.UserError.class, () -> d.start("https://example.com/v", "4k", 30, "t"));
        assertThrows(Dashboard.UserError.class, () -> d.start("https://example.com/v", "beste", 0, "t"));
        assertThrows(Dashboard.UserError.class, () -> d.start("https://example.com/v", "beste", 361, "t"));
        h.active.add("20261214-093000-aaaa");
        h.active.add("20261214-093001-bbbb");
        assertEquals(409, assertThrows(Dashboard.UserError.class, () -> d.start("https://example.com/v", "beste", 30,
                "t")).status, "höchstens zwei gleichzeitig");
        assertEquals(1, h.calls.stream().filter(c -> c.startsWith("download start")).count());
    }

    @Test
    void listShowsProgressStateAndFilesButNeverInternalOnes() throws Exception {
        FakeHelper h = new FakeHelper();
        Downloads d = new Downloads(dir.resolve("downloads"), new TestClock(Instant.parse("2026-12-14T09:30:00Z")), h);
        String id = (String) d.start("https://example.com/video", "beste", 120, "t").get("id");
        Path job = dir.resolve("downloads").resolve(id);
        Files.writeString(job.resolve("ausgabe.log"), "[generic] Extracting URL\n"
                + "[fortschritt]  12.5% 1.20MiB/s 00:42\n[fortschritt]  47.0% 2.00MiB/s 00:20\n");
        Files.write(job.resolve("Film [abc].mp4"), new byte[1234]);
        h.active.add(id);
        Map<String, Object> a = d.list().get(0);
        assertEquals("läuft", a.get("zustand"));
        assertEquals(47.0, (double) a.get("prozent"), 1e-9);
        assertEquals("00:20", a.get("rest"));
        assertEquals(List.of(Map.of("name", "Film [abc].mp4", "bytes", 1234L)), a.get("dateien"));
        h.active.clear();
        Files.writeString(job.resolve("ende"), "1\n");
        Files.writeString(job.resolve("ausgabe.log"), "ERROR: [generic] Unsupported URL: https://example.com/video\n",
                StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND);
        Downloads fresh = new Downloads(dir.resolve("downloads"), new TestClock(Instant.parse("2026-12-14T09:31:00Z")),
                h);
        Map<String, Object> b = fresh.list().get(0);
        assertEquals("fehler", b.get("zustand"));
        assertTrue(((String) b.get("meldung")).startsWith("[generic] Unsupported URL"));

        assertEquals(job.resolve("Film [abc].mp4"), d.file(id, "Film [abc].mp4"));
        for (String bad : List.of("url.txt", "ausgabe.log", "auftrag.properties", "../" + id + "/url.txt", ".cache",
                "x/y.mp4")) {
            assertThrows(Dashboard.UserError.class, () -> d.file(id, bad), bad);
        }
        assertThrows(Dashboard.UserError.class, () -> d.file("../etc", "passwd"));
        assertTrue(fresh.delete(id, "t").startsWith("Gelöscht"));
        assertFalse(Files.exists(job));
    }

    @Test
    void progressParsesTheTemplateLines() {
        Map<String, Object> m = Downloads.progress(List.of("[fortschritt]  10.0% 1.00MiB/s 00:30",
                "[fortschritt]   3.1% Unknown Unknown"));
        assertEquals(3.1, (double) m.get("prozent"), 1e-9, "die letzte Zeile gilt");
        assertEquals("", m.get("tempo"), "Unknown wird nicht angezeigt");
        assertEquals(99.9, (double) Downloads.progress(List.of("[fortschritt]  N/A% x y", "[fortschritt] 99.9% 5MiB/s 00:01"))
                .get("prozent"), 1e-9);
    }

    @Test
    void helperRefusesBadLinesAndStartsASandboxedUnit() throws Exception {
        Path downloads = Files.createDirectories(dir.resolve("dl"));
        Path job = Files.createDirectories(downloads.resolve("20261214-093000-abcd"));
        Files.writeString(job.resolve("url.txt"), "https://example.com/x\n");
        Path yt = Files.createDirectories(dir.resolve("yt"));
        Files.writeString(yt.resolve("yt-dlp"), "#");
        Path resolv = Files.writeString(dir.resolve("resolv.conf"), "nameserver 192.168.178.1\nnameserver evil;rm\n");
        Map<String, String> env = Map.of("BAUMEISTER_DOWNLOADS", unix(downloads), "BAUMEISTER_YTDLP_DIR", unix(yt),
                "BAUMEISTER_RESOLV", unix(resolv));
        String out = helper("download start 20261214-093000-abcd 1080 30", env);
        assertTrue(out.endsWith("#ende 0\n"), out);
        assertTrue(out.contains("systemd-run") && out.contains("--unit=baumeister-download-20261214-093000-abcd"), out);
        assertTrue(out.contains("RuntimeMaxSec=1800") && out.contains("MemoryMax=512M"), out);
        assertTrue(out.contains("IPAddressDeny=0.0.0.0/8") && out.contains("127.0.0.0/8") && out.contains("::1/128") && out.contains("192.168.0.0/16"), out);
        assertTrue(out.contains("IPAddressAllow=192.168.178.1 ") && !out.contains("evil"), "nur gültige Nameserver");
        assertTrue(out.contains("--batch-file url.txt") && out.contains("height<=1080"), out);
        assertFalse(out.contains("https://example.com/x"), "die Adresse geht nie über die Befehlszeile");
        assertFalse(out.contains("--js-runtimes"), "ohne deno keine JS-Laufzeit");
        Path deno = Files.writeString(yt.resolve("deno"), "#!/bin/sh\n"); // Git Bash: -x nur mit Shebang
        deno.toFile().setExecutable(true);
        assertTrue(helper("download start 20261214-093000-abcd beste 30", env).contains("--js-runtimes deno:"
                + unix(yt) + "/deno"), "mit deno wird es benutzt");

        for (String bad : List.of("download start 20261214-093000-abcd 4k 30", "download start 20261214-093000-abcd beste 0",
                "download start 20261214-093000-abcd beste 999", "download start ../x beste 30",
                "download start 20261214-093000-abcd beste 30 mehr", "download stopp x;reboot")) {
            assertTrue(helper(bad, env).endsWith("#ende 2\n"), bad);
        }
        assertTrue(helper("download start 20261214-093000-zzzz beste 30", env).endsWith("#ende 1\n"), "Auftrag fehlt");
    }

    @Test
    void optionsTravelAsSuffixOfTheKindAndTheHelperMapsThemToFixedFlags() throws Exception {
        FakeHelper h = new FakeHelper();
        Downloads d = new Downloads(dir.resolve("downloads"), new TestClock(Instant.parse("2026-12-16T09:30:00Z")), h);
        String id = (String) d.start("https://example.com/live", "720", 60, true, true, "t").get("id");
        String line = h.calls.get(h.calls.size() - 1);
        assertEquals("download start " + id + " 720+ut+live 60", line);
        assertTrue(Commands.REQUEST.matcher(line).matches(), "passt durch die erste Schranke");
        Map<String, Object> a = d.list().get(0);
        assertEquals(true, a.get("untertitel"));
        assertEquals(true, a.get("live"));

        Path downloads = Files.createDirectories(dir.resolve("dl"));
        Files.createDirectories(downloads.resolve("20261216-093000-abcd"));
        Path yt = Files.createDirectories(dir.resolve("yt"));
        Files.writeString(yt.resolve("yt-dlp"), "#");
        Path resolv = Files.writeString(dir.resolve("resolv.conf"), "nameserver 192.168.178.1\n");
        Map<String, String> env = Map.of("BAUMEISTER_DOWNLOADS", unix(downloads), "BAUMEISTER_YTDLP_DIR", unix(yt),
                "BAUMEISTER_RESOLV", unix(resolv));
        String both = helper("download start 20261216-093000-abcd 720+ut+live 60", env);
        assertTrue(both.endsWith("#ende 0\n"), both);
        assertTrue(both.contains("--write-subs") && both.contains("--convert-subs srt") && both.contains("height<=720"),
                both);
        assertTrue(both.contains("--live-from-start") && both.contains("--wait-for-video 15-300"), both);
        String plain = helper("download start 20261216-093000-abcd audio 60", env);
        assertFalse(plain.contains("--write-subs") || plain.contains("--live-from-start"), "ohne Wunsch keine Zusätze");
        assertTrue(helper("download start 20261216-093000-abcd audio+ut 60", env).contains("--write-subs"));
        for (String bad : List.of("720+live+ut", "720+ut+ut", "720+exec", "+ut", "720+")) {
            assertTrue(helper("download start 20261216-093000-abcd " + bad + " 60", env).endsWith("#ende 2\n"), bad);
        }
    }

    @Test
    void cleanUpDeletesOldFinishedJobsButNeverRunningOnesAndNothingWithoutHelper() throws Exception {
        FakeHelper h = new FakeHelper();
        TestClock clock = new TestClock(Instant.parse("2026-12-01T09:00:00Z"));
        Downloads d = new Downloads(dir.resolve("downloads"), clock, h);
        String alt = (String) d.start("https://example.com/a", "beste", 30, "t").get("id");
        String läuft = (String) d.start("https://example.com/b", "beste", 30, "t").get("id");
        clock.advance(java.time.Duration.ofDays(10));
        String neu = (String) d.start("https://example.com/c", "beste", 30, "t").get("id");
        Files.write(dir.resolve("downloads").resolve(alt).resolve("x.mp4"), new byte[100]);
        h.active.add(läuft);

        assertEquals(7, d.keepDays(), "Standard ohne Einstellung");
        d.cleanUpTick();
        assertFalse(Files.exists(dir.resolve("downloads").resolve(alt)), "älter als 7 Tage und fertig: weg");
        assertTrue(Files.exists(dir.resolve("downloads").resolve(läuft)), "läuft: bleibt, auch wenn alt");
        assertTrue(Files.exists(dir.resolve("downloads").resolve(neu)), "jung: bleibt");

        d.setKeepDays(0, "t");
        assertEquals(0, d.keepDays());
        clock.advance(java.time.Duration.ofDays(30));
        d.cleanUpTick();
        assertTrue(Files.exists(dir.resolve("downloads").resolve(neu)), "0 = nie automatisch löschen");
        assertThrows(Dashboard.UserError.class, () -> d.setKeepDays(366, "t"));
        assertThrows(Dashboard.UserError.class, () -> d.setKeepDays(-1, "t"));

        Downloads blind = new Downloads(dir.resolve("downloads"), clock, (req, body) -> {
            throw new IOException("Helfer weg");
        });
        assertEquals(0, blind.cleanUp(0, "t").get("gelöscht"), "ohne Liste der laufenden wird nichts gelöscht");
        assertTrue(Files.exists(dir.resolve("downloads").resolve(neu)));

        Map<String, Object> r = d.cleanUp(0, "t");
        assertEquals(1, r.get("gelöscht"), "„alle fertigen“ nimmt jeden nicht laufenden");
        assertTrue(Files.exists(dir.resolve("downloads").resolve(läuft)));
        assertTrue(Files.exists(dir.resolve("downloads").resolve("einstellungen.properties")),
                "die Einstellung ist kein Auftrag");
    }

    @Test
    void toolUpdateNeedsConfirmation() {
        assertTrue(WebServer.needsConfirmation("downloads/werkzeug", Map.of()));
    }

    private static String unix(Path p) {
        return p.toAbsolutePath().toString().replace('\\', '/');
    }

    private String helper(String line, Map<String, String> env) throws Exception {
        Path script = Path.of("deploy", "baumeister-dashboard-helfer").toAbsolutePath();
        Path in = dir.resolve("eingabe");
        Files.writeString(in, line + "\n");
        ProcessBuilder pb = new ProcessBuilder("bash", script.toString()).redirectErrorStream(true)
                .redirectInput(in.toFile());
        pb.environment().put("BAUMEISTER_HELFER_PROBELAUF", "1");
        pb.environment().putAll(env);
        Process pr;
        try {
            pr = pb.start();
        } catch (IOException e) {
            Assumptions.abort("bash fehlt");
            throw e;
        }
        String out = new String(pr.getInputStream().readAllBytes(), StandardCharsets.UTF_8).replace("\r", "");
        assertTrue(pr.waitFor(30, TimeUnit.SECONDS));
        return out;
    }
}
