package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Plugin-Verwaltung des Minecraft-Servers (2026-12-06, Wunsch „darüber deployen“): Übersicht aller Plugins und
 * Einspielen eines neuen JARs aus der Ablage – z. B. ein frisch gebauter Baumeister aus Claude Code
 * (ablage_hochladen → plugin_einspielen).
 *
 * Ablauf Einspielen: JAR aus der Ablage lesen und prüfen (ZIP, plugin.yml/paper-plugin.yml, Name, Version), ein
 * vorhandenes JAR desselben Plugins unter anderem Dateinamen finden (Baumeister-0.2.0.jar → Baumeister-0.3.0.jar),
 * dann über den root-Helfer gestreamt einspielen. Der Helfer prüft ZIP-Kopf und plugin.yml selbst noch einmal und
 * legt die alte Fassung nach plugins-backup-&lt;datum&gt;/vor-dashboard-&lt;zeit&gt;/. Wirksam wird ein Plugin erst
 * nach einem Neustart – den plant der Planer mit Ansage (oder der Admin später).
 *
 * Threads: Liste mit 30-s-Zwischenspeicher, synchronized. Fehler: Dashboard.UserError mit deutschem Text.
 */
final class PluginVerwaltung {

    static final Pattern JAR = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]{0,79}\\.jar");

    private final Path plugins;
    private final Clock clock;
    private final Commands.Privileged helper;
    private final Dashboard dash;
    private final Map<String, String> hashes = new HashMap<>();
    private Set<String> active;
    private long activeUntil;

    PluginVerwaltung(Path minecraftDir, Clock clock, Commands.Privileged helper, Dashboard dash) {
        this.plugins = minecraftDir.resolve("plugins");
        this.clock = clock;
        this.helper = helper;
        this.dash = dash;
    }

    /** name/version/… aus plugin.yml (einfache Zeilen „schlüssel: wert“ auf oberster Ebene). */
    static Map<String, String> describe(Path jar) throws IOException {
        try (ZipFile z = new ZipFile(jar.toFile())) {
            ZipEntry e = z.getEntry("paper-plugin.yml");
            if (e == null) {
                e = z.getEntry("plugin.yml");
            }
            if (e == null) {
                throw new IOException("plugin.yml fehlt – kein Minecraft-Plugin.");
            }
            Map<String, String> m = new LinkedHashMap<>();
            m.put("art", e.getName().startsWith("paper") ? "Paper" : "Bukkit");
            String text;
            try (InputStream in = z.getInputStream(e)) {
                text = new String(in.readNBytes(256 * 1024), StandardCharsets.UTF_8);
            }
            for (String line : text.split("\n")) {
                if (line.startsWith(" ") || line.startsWith("\t") || !line.contains(":")) {
                    continue;
                }
                String k = line.substring(0, line.indexOf(':')).strip();
                String v = line.substring(line.indexOf(':') + 1).strip().replaceAll("^['\"]|['\"]$", "");
                if (List.of("name", "version", "main", "api-version", "description", "website").contains(k)
                        && !v.isEmpty() && !m.containsKey(k)) {
                    m.put(k, v.length() > 200 ? v.substring(0, 200) : v);
                }
            }
            if (!m.containsKey("name")) {
                throw new IOException("plugin.yml ohne name.");
            }
            return m;
        }
    }

    synchronized List<Map<String, Object>> list() throws IOException {
        Set<String> on = activePlugins();
        List<Map<String, Object>> out = new ArrayList<>();
        if (!Files.isDirectory(plugins)) {
            return out;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(plugins, "*.jar")) {
            for (Path p : ds) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("datei", p.getFileName().toString());
                m.put("bytes", Files.size(p));
                m.put("zeit_ms", Files.getLastModifiedTime(p).toMillis());
                m.put("sha256", sha(p));
                try {
                    Map<String, String> d = describe(p);
                    m.putAll(d);
                    if (on != null) {
                        m.put("aktiv", on.contains(d.get("name").toLowerCase(java.util.Locale.ROOT)));
                    }
                } catch (IOException e) {
                    m.put("fehler", e.getMessage());
                }
                out.add(m);
            }
        }
        out.sort((a, b) -> String.valueOf(a.getOrDefault("name", a.get("datei"))).compareToIgnoreCase(
                String.valueOf(b.getOrDefault("name", b.get("datei")))));
        return out;
    }

    private String sha(Path p) throws IOException {
        String key = p + "|" + Files.size(p) + "|" + Files.getLastModifiedTime(p).toMillis();
        String h = hashes.get(key);
        if (h == null) {
            try (InputStream in = Files.newInputStream(p)) {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    md.update(buf, 0, n);
                }
                h = java.util.HexFormat.of().formatHex(md.digest());
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-256 fehlt im JDK", e);
            }
            if (hashes.size() > 200) {
                hashes.clear();
            }
            hashes.put(key, h);
        }
        return h;
    }

    /** Namen der geladenen Plugins aus „plugins“ über RCON (kleingeschrieben); null = unbekannt. */
    private Set<String> activePlugins() {
        long now = clock.millis();
        if (now < activeUntil) {
            return active;
        }
        activeUntil = now + 30_000;
        try {
            active = parsePlugins(dash.rconCommand("plugins"));
        } catch (Dashboard.UserError | RuntimeException e) {
            active = null;
        }
        return active;
    }

    /** „Server Plugins (3):\nBukkit Plugins:\n - Baumeister, CoreProtect\n“ → {baumeister, coreprotect}. */
    static Set<String> parsePlugins(String text) {
        Set<String> out = new HashSet<>();
        for (String line : text.split("\n")) {
            String t = line.strip();
            if (t.startsWith("- ")) {
                for (String n : t.substring(2).split(",")) {
                    String name = n.strip().replaceAll("\\*$", "");
                    if (!name.isEmpty()) {
                        out.add(name.toLowerCase(java.util.Locale.ROOT));
                    }
                }
            }
        }
        return out;
    }

    /**
     * JAR aus der Ablage einspielen. {@code vorlauf} &lt; 0 = ohne Neustart (wirkt beim nächsten), sonst Neustart mit
     * Ansage nach so vielen Sekunden.
     */
    String deploy(Path jar, String fileName, int vorlauf, String by) throws Dashboard.UserError, IOException {
        if (fileName == null || !JAR.matcher(fileName).matches()) {
            throw new Dashboard.UserError(400, "Nur .jar-Dateien mit einfachem Namen (Buchstaben, Ziffern, . _ + -).");
        }
        Map<String, String> neu;
        try {
            neu = describe(jar);
        } catch (IOException e) {
            throw new Dashboard.UserError(400, "Kein gültiges Plugin: " + e.getMessage());
        }
        String alt = "-";
        for (Map<String, Object> p : list()) {
            if (neu.get("name").equalsIgnoreCase(String.valueOf(p.get("name")))
                    && !fileName.equals(p.get("datei"))) {
                alt = (String) p.get("datei");
            }
        }
        long size = Files.size(jar);
        Commands.Result r = helper.callFile("plugin einspielen " + fileName + " " + alt + " " + size, jar);
        if (!r.ok()) {
            throw new Dashboard.UserError(502, "Helfer: " + r.output().strip());
        }
        synchronized (this) {
            activeUntil = 0;
        }
        String text = neu.get("name") + " " + neu.getOrDefault("version", "?") + " eingespielt"
                + (alt.equals("-") ? "" : " (ersetzt " + alt + ")") + ". " + r.output().strip();
        if (vorlauf >= 0) {
            dash.plan("minecraft", "neustart", vorlauf, by);
            text += " Neustart in " + vorlauf + " s mit Ansage geplant.";
        } else {
            text += " Wirkt beim nächsten Neustart.";
        }
        return text;
    }

    String rollback(String fileName, int vorlauf, String by) throws Dashboard.UserError, IOException {
        if (fileName == null || !JAR.matcher(fileName).matches()) {
            throw new Dashboard.UserError(400, "Ungültiger Dateiname.");
        }
        Commands.Result r = helper.call("plugin zurueck " + fileName); // umlaut-ok: Helfer-Protokoll
        if (!r.ok()) {
            throw new Dashboard.UserError(r.exit() == 1 ? 404 : 502, "Helfer: " + r.output().strip());
        }
        String text = fileName + ": " + r.output().strip() + ".";
        if (vorlauf >= 0) {
            dash.plan("minecraft", "neustart", vorlauf, by);
            text += " Neustart in " + vorlauf + " s mit Ansage geplant.";
        }
        return text;
    }
}
