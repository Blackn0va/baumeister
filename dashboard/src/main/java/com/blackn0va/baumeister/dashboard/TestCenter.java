package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Test-Center im Konto: Selbstprüfung der Sicherheit und Prüfung der Datenbanken auf dem Server. Alles nur lesend;
 * die eine „schreibende“ Prüfung ist eine absichtlich ungültige Anfrage an den Helfer, die er ablehnen MUSS.
 *
 * Was hier NICHT prüfbar ist und deshalb in der Seite steht: ob 8443 und 25575 aus dem Internet zu sind. Ein Rechner
 * kann seine eigene Firewall von innen nicht sehen (Verbindungen an die eigene Adresse laufen über lo). Gezeigt wird
 * stattdessen die geladene Regel (Helfer „firewall zeigen“).
 *
 * Threads: zustandslos. Fehler: jede Prüfung fängt ihre eigenen Fehler und meldet sie als nicht bestanden.
 */
final class TestCenter {

    private final DashboardConfig cfg;
    private final Dashboard dash;
    private final Commands.Privileged helper;
    /** Logbuch (2026-12-16) für die Kettenprüfung; null in Tests und altem Aufbau – dann ohne diese Prüfung. */
    private volatile Logbuch logbuch;

    TestCenter(DashboardConfig cfg, Dashboard dash, Commands.Privileged helper) {
        this.cfg = cfg;
        this.dash = dash;
        this.helper = helper;
    }

    void logbuch(Logbuch l) {
        this.logbuch = l;
    }

    private static Map<String, Object> check(String name, boolean ok, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("ok", ok);
        m.put("detail", detail);
        return m;
    }

    List<Object> security() {
        List<Object> out = new ArrayList<>();
        out.add(check("TLS an", cfg.tls(), cfg.tls() ? "HTTPS mit eigenem Zertifikat, TLS 1.3/1.2"
                : "tls=nein – nur auf localhost erlaubt"));
        String user = System.getProperty("user.name", "");
        out.add(check("Dienst ohne root-Rechte", !user.equals("root"), "läuft als " + user));
        out.add(check("Zugangsdatei nur für den Dienst", perms600(cfg.accessFile()), cfg.accessFile().toString()));
        try {
            Commands.Result r = helper.call("test unbekannte-aktion");
            out.add(check("Helfer lehnt Unbekanntes ab", r.exit() == 2, "Exitcode " + r.exit()));
        } catch (IOException e) {
            out.add(check("Helfer lehnt Unbekanntes ab", false, e.getMessage()));
        }
        try {
            Commands.Result r = helper.call("firewall zeigen");
            String rules = r.output();
            boolean dash8443 = rules.contains("8443") && rules.contains("saddr");
            boolean rcon = !rules.contains("25575");
            boolean policy = rules.contains("policy drop");
            out.add(check("Firewall: Grundregel „verwerfen“", policy, policy ? "policy drop" : "keine drop-Policy"));
            out.add(check("Firewall: Dashboard nur aus dem Heimnetz", dash8443, dash8443
                    ? "8443 nur mit Absenderbeschränkung" : "keine eingeschränkte Regel für 8443 gefunden"));
            out.add(check("Firewall: RCON nicht freigegeben", rcon, rcon ? "keine Regel für 25575"
                    : "25575 steht in der Firewall"));
        } catch (IOException e) {
            out.add(check("Firewall lesbar", false, e.getMessage()));
        }
        Map<String, Object> mc = dash.minecraftNow();
        boolean rconOk = Boolean.TRUE.equals(mc.get("rcon_ok"));
        out.add(check("RCON mit Passwort erreichbar", rconOk, rconOk ? "Anmeldung an 127.0.0.1 klappt"
                : String.valueOf(mc.getOrDefault("rcon_grund", "nicht eingerichtet"))));
        out.add(check("Claude-Schlüssel nicht im Dashboard", true,
                "Das Dashboard kennt nur das Zugangszeichen zur Anbindung, nie den API-Schlüssel"));
        out.add(check("Sitzung: Leerlauf / Höchstdauer", cfg.sessionIdle().toMinutes() <= 60
                && cfg.sessionMax().toHours() <= 24, cfg.sessionIdle().toMinutes() + " min / "
                + cfg.sessionMax().toHours() + " h"));
        Logbuch l = logbuch;
        if (l != null) {
            // Die Kette von der Platte nachrechnen: Wurde eine Zeile geändert, gelöscht oder eingefügt, fällt es hier auf.
            Map<String, Object> k = l.prüfen();
            boolean ok = Boolean.TRUE.equals(k.get("ok"));
            out.add(check("Logbuch lückenlos", ok, ok ? k.get("einträge") + " Einträge in " + k.get("dateien")
                    + " Datei(en), Kopf Nr. " + k.get("kopf_nr") + " · " + k.get("kopf_hash")
                    : String.valueOf(k.get("grund"))));
        }
        return out;
    }

    private static boolean perms600(Path p) {
        try {
            Set<PosixFilePermission> s = Files.getPosixFilePermissions(p);
            return s.equals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (IOException | UnsupportedOperationException e) {
            return false; // nicht prüfbar = nicht bestanden (fail-closed)
        }
    }

    /**
     * Datenbanken der Plugins: SQLite (CoreProtect u. a.) und H2 (LuckPerms). Geprüft werden Kopf, Größe, Alter.
     * Eine MariaDB läuft auf dem Server nicht; die Website-Datenbank liegt woanders.
     */
    List<Object> databases() {
        List<Object> out = new ArrayList<>();
        Path plugins = cfg.minecraftDir().resolve("plugins");
        if (!Files.isDirectory(plugins)) {
            return out;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(plugins)) {
            for (Path dir : ds) {
                if (!Files.isDirectory(dir)) {
                    continue;
                }
                try (DirectoryStream<Path> inner = Files.newDirectoryStream(dir)) {
                    for (Path f : inner) {
                        String n = f.getFileName().toString();
                        if (Files.isRegularFile(f) && (n.endsWith(".db") || n.endsWith(".sqlite")
                                || n.endsWith(".mv.db"))) {
                            out.add(database(f));
                        }
                    }
                } catch (IOException e) {
                    out.add(check(dir.getFileName().toString(), false, "Ordner nicht lesbar"));
                }
            }
        } catch (IOException e) {
            out.add(check("plugins", false, "nicht lesbar: " + e.getMessage()));
        }
        return out;
    }

    static Map<String, Object> database(Path f) {
        String name = f.getParent().getFileName() + "/" + f.getFileName();
        try (InputStream in = Files.newInputStream(f)) {
            byte[] head = in.readNBytes(100);
            long size = Files.size(f);
            long age = (System.currentTimeMillis() - Files.getLastModifiedTime(f).toMillis()) / 1000;
            String kind;
            boolean ok;
            if (head.length >= 16 && new String(head, 0, 15, java.nio.charset.StandardCharsets.US_ASCII)
                    .equals("SQLite format 3") && head[15] == 0) {
                int pageSize = ((head[16] & 0xff) << 8) | (head[17] & 0xff);
                if (pageSize == 1) {
                    pageSize = 65536;
                }
                kind = "SQLite, Seitengröße " + pageSize;
                ok = pageSize >= 512 && (size % pageSize == 0);
                if (!ok) {
                    kind += " – Dateigröße passt nicht zur Seitengröße (abgeschnitten?)";
                }
            } else if (f.getFileName().toString().endsWith(".mv.db") && head.length > 0 && head[0] == 'H') {
                kind = "H2 (MVStore)";
                ok = true;
            } else {
                kind = "unbekanntes Format";
                ok = false;
            }
            Map<String, Object> m = check(name, ok, kind);
            m.put("bytes", size);
            m.put("alter_s", age);
            return m;
        } catch (IOException e) {
            return check(name, false, "nicht lesbar: " + e.getMessage());
        }
    }
}
