package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Plugin-Verwaltung 2026-12-06: JAR prüfen, alte Fassung finden, über den Helfer einspielen, Rückweg. */
class PluginVerwaltungTest {

    @TempDir
    Path dir;

    static Path jar(Path p, String pluginYml) throws IOException {
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(p))) {
            z.putNextEntry(new ZipEntry("com/x/Main.class"));
            z.write(new byte[] {1, 2, 3});
            z.closeEntry();
            if (pluginYml != null) {
                z.putNextEntry(new ZipEntry("plugin.yml"));
                z.write(pluginYml.getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        return p;
    }

    private Dashboard dash(ActionsTest.RecordingHelper helper) throws Exception {
        Properties p = new Properties();
        p.setProperty("tls", "nein");
        p.setProperty("adresse", "127.0.0.1");
        p.setProperty("minecraft.ordner", dir.resolve("mc").toString());
        return new Dashboard(DashboardConfig.from(p, null), new TestClock(Instant.parse("2026-12-06T12:00:00Z")),
                (argv, t) -> new Commands.Result(0, ""), helper, new Rcon("127.0.0.1", 1, "", Duration.ofSeconds(1)),
                new HostStats(dir, dir, List.of()));
    }

    @Test
    void describesJarsAndParsesThePluginList() throws Exception {
        Path j = jar(dir.resolve("a.jar"), "name: Baumeister\nversion: '0.3.0'\nmain: com.x.Main\ncommands:\n  bm:\n"
                + "    description: x\n");
        Map<String, String> d = PluginVerwaltung.describe(j);
        assertEquals("Baumeister", d.get("name"));
        assertEquals("0.3.0", d.get("version"));
        assertFalse(d.containsKey("description"), "eingerückte Zeilen gehören zu commands, nicht zum Plugin");
        assertThrows(IOException.class, () -> PluginVerwaltung.describe(jar(dir.resolve("b.jar"), null)));
        assertEquals(Set.of("baumeister", "coreprotect", "luckperms"), PluginVerwaltung.parsePlugins(
                "Server Plugins (3):\nBukkit Plugins:\n - Baumeister, CoreProtect\nPaper Plugins:\n - LuckPerms\n"));
    }

    @Test
    void deployReplacesTheOldFileOfTheSamePluginAndPlansRestart() throws Exception {
        Path plugins = Files.createDirectories(dir.resolve("mc/plugins"));
        jar(plugins.resolve("Baumeister-0.2.0.jar"), "name: Baumeister\nversion: 0.2.0\n");
        jar(plugins.resolve("Vault.jar"), "name: Vault\nversion: 1.7\n");
        Path neu = jar(dir.resolve("upload.jar"), "name: Baumeister\nversion: 0.3.0\n");
        ActionsTest.RecordingHelper helper = new ActionsTest.RecordingHelper();
        Dashboard d = dash(helper);
        String r = d.plugins().deploy(neu, "Baumeister-0.3.0.jar", 0, "t");
        assertTrue(r.contains("Baumeister 0.3.0 eingespielt (ersetzt Baumeister-0.2.0.jar)"), r);
        assertEquals("plugin einspielen Baumeister-0.3.0.jar Baumeister-0.2.0.jar " + Files.size(neu),
                helper.calls.get(0));
        assertArrayEquals(Files.readAllBytes(neu), helper.bodies.get(0), "JAR als Nutzlast");
        assertEquals("dienst restart minecraft", helper.calls.get(1), "Vorlauf 0 = sofort über den Planer");
        assertTrue(Commands.REQUEST.matcher(helper.calls.get(0)).matches(), "Zeile passt durch die erste Schranke");

        Path kein = jar(dir.resolve("kein.jar"), null);
        assertEquals(400, assertThrows(Dashboard.UserError.class, () -> d.plugins().deploy(kein, "kein.jar", -1, "t"))
                .status);
        assertThrows(Dashboard.UserError.class, () -> d.plugins().deploy(neu, "../x.jar", -1, "t"));
        assertThrows(Dashboard.UserError.class, () -> d.plugins().deploy(neu, "x.zip", -1, "t"));
        assertEquals(2, helper.calls.size(), "Ungültiges erreicht den Helfer nie");
        // Gleicher Dateiname: kein alter Name, Zeile mit „-“ (live gefunden, 2026-12-06).
        Path gleich = jar(dir.resolve("gleich.jar"), "name: Vault\nversion: 1.8\n");
        d.plugins().deploy(gleich, "Vault.jar", -1, "t");
        assertEquals("plugin einspielen Vault.jar - " + Files.size(gleich), helper.calls.get(2));
        assertTrue(Commands.REQUEST.matcher(helper.calls.get(2)).matches(), "„-“ muss durch die erste Schranke");
        assertFalse(Commands.REQUEST.matcher("plugin einspielen a.jar;reboot - 1").matches());
        assertFalse(Commands.REQUEST.matcher("plugin einspielen ../a.jar - 1").matches());
    }

    // ---------------------------------------------------------------- Helfer-Skript

    private static String helper(Path dir, byte[] input, Map<String, String> env) throws Exception {
        Path script = Path.of("deploy", "baumeister-dashboard-helfer").toAbsolutePath();
        Path in = dir.resolve("eingabe");
        Files.write(in, input);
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

    private static byte[] cat(String line, byte[] body) {
        byte[] l = (line + "\n").getBytes(StandardCharsets.US_ASCII);
        byte[] out = new byte[l.length + body.length];
        System.arraycopy(l, 0, out, 0, l.length);
        System.arraycopy(body, 0, out, l.length, body.length);
        return out;
    }

    @Test
    void helperChecksTheJarItselfBacksUpAndRestores() throws Exception {
        try {
            Process p = new ProcessBuilder("bash", "-c", "command -v unzip").start();
            Assumptions.assumeTrue(p.waitFor() == 0, "unzip fehlt in dieser bash (Git Bash) – Test nur unter Linux");
        } catch (IOException e) {
            Assumptions.abort("bash fehlt");
        }
        Path plugins = Files.createDirectories(dir.resolve("srv/plugins"));
        jar(plugins.resolve("Baumeister-0.2.0.jar"), "name: Baumeister\nversion: 0.2.0\n");
        Map<String, String> env = Map.of("BAUMEISTER_PLUGINS", plugins.toString().replace('\\', '/'));
        byte[] neu = Files.readAllBytes(jar(dir.resolve("neu.jar"), "name: Baumeister\nversion: 0.3.0\n"));
        String ok = helper(dir, cat("plugin einspielen Baumeister-0.3.0.jar Baumeister-0.2.0.jar " + neu.length, neu),
                env);
        assertTrue(ok.endsWith("#ende 0\n"), ok);
        assertTrue(Files.exists(plugins.resolve("Baumeister-0.3.0.jar")));
        assertFalse(Files.exists(plugins.resolve("Baumeister-0.2.0.jar")), "alte Fassung gesichert, nicht doppelt");
        byte[] text = "kein zip".getBytes(StandardCharsets.US_ASCII);
        assertTrue(helper(dir, cat("plugin einspielen X.jar - " + text.length, text), env).endsWith("#ende 2\n"));
        byte[] ohne = Files.readAllBytes(jar(dir.resolve("ohne.jar"), null));
        assertTrue(helper(dir, cat("plugin einspielen X.jar - " + ohne.length, ohne), env).endsWith("#ende 2\n"),
                "ZIP ohne plugin.yml");
        assertFalse(Files.exists(plugins.resolve("X.jar")));
        // Gültiges JAR mit vorangestellten Bytes: unzip liest es trotzdem (es sucht das Verzeichnis am Ende), nur die
        // Kopfprüfung (PK\3\4) weist es ab – genau dafür steht sie da.
        byte[] gut = Files.readAllBytes(jar(dir.resolve("gut.jar"), "name: X\nversion: 1\n"));
        byte[] davor = new byte[gut.length + 4];
        System.arraycopy("MZ!!".getBytes(StandardCharsets.US_ASCII), 0, davor, 0, 4);
        System.arraycopy(gut, 0, davor, 4, gut.length);
        assertTrue(helper(dir, cat("plugin einspielen X.jar - " + davor.length, davor), env).endsWith("#ende 2\n"),
                "Bytes vor dem ZIP");
        assertFalse(Files.exists(plugins.resolve("X.jar")));
        assertTrue(helper(dir, cat("plugin einspielen ../../x.jar - 5", "12345".getBytes(StandardCharsets.US_ASCII)),
                env).endsWith("#ende 2\n"));
        // Rückweg: die gesicherte 0.2.0 kommt unter ihrem Namen zurück.
        String back = helper(dir, cat("plugin zurueck Baumeister-0.2.0.jar", new byte[0]), env); // umlaut-ok
        assertTrue(back.endsWith("#ende 0\n"), back);
        assertTrue(Files.exists(plugins.resolve("Baumeister-0.2.0.jar")));
    }
}
