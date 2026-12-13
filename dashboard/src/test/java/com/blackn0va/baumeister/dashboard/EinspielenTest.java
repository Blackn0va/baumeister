package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Einspielen nach dem Merge (2026-12-13): Dashboard prüft JAR, Helfer prüft selbst, sichert und holt zurück. */
class EinspielenTest {

    @TempDir
    Path dir;

    /** JAR mit Manifest (Main-Class wahlweise) und einer Füllung, damit es über 10 KB kommt. */
    static byte[] jar(String mainClass, String filler) throws IOException {
        Manifest mf = new Manifest();
        mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (mainClass != null) {
            mf.getMainAttributes().put(Attributes.Name.MAIN_CLASS, mainClass);
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (JarOutputStream j = new JarOutputStream(out, mf)) {
            j.setLevel(0); // ungepackt: Der Test erkennt die Fassung am Klartext im JAR
            j.putNextEntry(new ZipEntry("füllung.txt"));
            j.write(filler.repeat(12_000).getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    @Test
    void dashboardChecksChecksumAndManifest() throws Exception {
        byte[] ok = jar("com.blackn0va.baumeister.dashboard.Main", "a");
        Dashboard.checkDashboardJar(ok, Dashboard.sha256(ok));
        assertTrue(assertThrows(Dashboard.UserError.class, () -> Dashboard.checkDashboardJar(ok, "0".repeat(64)))
                .getMessage().contains("Prüfsumme"));
        byte[] fremd = jar("evil.Main", "a");
        assertTrue(assertThrows(Dashboard.UserError.class, () -> Dashboard.checkDashboardJar(fremd,
                Dashboard.sha256(fremd))).getMessage().contains("Main-Class"));
        byte[] klein = "PK".getBytes(StandardCharsets.US_ASCII);
        assertThrows(Dashboard.UserError.class, () -> Dashboard.checkDashboardJar(klein, Dashboard.sha256(klein)));
    }

    private String helper(String line, byte[] body, Map<String, String> env) throws Exception {
        Path script = Path.of("deploy", "baumeister-dashboard-helfer").toAbsolutePath();
        Path in = dir.resolve("eingabe");
        try (OutputStream o = Files.newOutputStream(in)) {
            o.write((line + "\n").getBytes(StandardCharsets.US_ASCII));
            o.write(body);
        }
        ProcessBuilder pb = new ProcessBuilder("bash", script.toString()).redirectErrorStream(true)
                .redirectInput(in.toFile());
        pb.environment().put("BAUMEISTER_HELFER_PROBELAUF", "1");
        pb.environment().putAll(env);
        Process pr = pb.start();
        String out = new String(pr.getInputStream().readAllBytes(), StandardCharsets.UTF_8).replace("\r", "");
        assertTrue(pr.waitFor(30, TimeUnit.SECONDS));
        return out;
    }

    @Test
    void helperChecksTheJarBacksUpKeepsThreeAndRestores() throws Exception {
        try {
            Process p = new ProcessBuilder("bash", "-c", "command -v unzip").start();
            Assumptions.assumeTrue(p.waitFor() == 0, "unzip fehlt in dieser bash (Git Bash) – Test nur unter Linux/CI");
        } catch (IOException e) {
            Assumptions.abort("bash fehlt");
        }
        Path target = Files.createDirectories(dir.resolve("opt")).resolve("baumeister-dashboard.jar");
        byte[] alt = jar("com.blackn0va.baumeister.dashboard.Main", "alt");
        Files.write(target, alt);
        Map<String, String> env = Map.of("BAUMEISTER_DASHBOARD_JAR", target.toString().replace('\\', '/'));

        byte[] fremd = jar("evil.Main", "x");
        String out = helper("dashboard einspielen " + fremd.length, fremd, env);
        assertTrue(out.contains("kein Dashboard-JAR") && out.endsWith("#ende 2\n"), out);
        assertTrue(java.util.Arrays.equals(alt, Files.readAllBytes(target)), "unverändert");

        for (int i = 1; i <= 4; i++) {
            byte[] neu = jar("com.blackn0va.baumeister.dashboard.Main", "neu" + i);
            out = helper("dashboard einspielen " + neu.length, neu, env);
            assertTrue(out.endsWith("#ende 0\n") && out.contains("Neustart in 4 s"), out);
            assertTrue(java.util.Arrays.equals(neu, Files.readAllBytes(target)));
            Thread.sleep(1100); // Zeitstempel im Namen der Vorfassung sekundengenau
        }
        try (var s = Files.list(target.getParent())) {
            assertEquals(3, s.filter(p -> p.getFileName().toString().contains(".vor-einspielen-")).count(),
                    "die drei neuesten Vorfassungen bleiben");
        }
        out = helper("dashboard zurueck", new byte[0], env); // umlaut-ok: Helfer-Protokoll
        assertTrue(out.contains("zurückgeholt") && out.endsWith("#ende 0\n"), out);
        assertTrue(new String(Files.readAllBytes(target), StandardCharsets.UTF_8).contains("neu3"), "Fassung davor");
        assertFalse(new String(Files.readAllBytes(target), StandardCharsets.UTF_8).contains("neu4"));
    }

    @Test
    void sensitiveRoutesNeedConfirmation() {
        assertTrue(WebServer.needsConfirmation("ausbau/einspielen", Map.of()));
        assertTrue(WebServer.needsConfirmation("ausbau/zurück", Map.of()));
    }
}
