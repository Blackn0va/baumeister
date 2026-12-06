package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Verwaltung des Baumeister-Plugins: Einstellungen (config.yml), Rechenknoten und Modpaket.
 *
 * Lesen geht direkt (die Dateien sind 0644). Schreiben läuft über zwei Wege mit Absicht:
 * - config.yml gehört root: Der neue Inhalt geht als Nutzlast an den Helfer („konfig schreiben &lt;bytes&gt;“), der
 *   sichert, ersetzt und – falls das Plugin die Datei ablehnt – auf Zuruf wiederherstellt. Danach lädt „bm neuladen“
 *   über RCON; das Plugin prüft die Datei selbst (ConfigReload, fail-closed) und meldet, was erst ein Neustart
 *   übernimmt. Nicht über eine Datei im Zustandsordner: Den Ordner kann der Dienstbenutzer mit einem Symlink belegen,
 *   und der root-Helfer hätte dann /etc/shadow nach config.yml (0644) kopiert.
 * - Knoten und Mod-Links nur über Plugin-Befehle (RCON), nie durch Schreiben in die Dateien: Das Plugin hält die
 *   Daten im Speicher und würde eine Änderung von außen beim nächsten Speichern überschreiben.
 *
 * Threads: von HTTP-Threads; keine gemeinsamen Daten außer RCON (dort synchronized).
 * Fehler: Dashboard.UserError mit deutschem Text, IOException für Störungen.
 */
final class PluginAdmin {

    static final Pattern NODE_NAME = Pattern.compile("[a-z0-9][a-z0-9-]{0,31}");
    static final int MAX_CONFIG_BYTES = 512 * 1024;
    /** Feste Schnellaktionen → Konsolenbefehl. Nichts aus der Anfrage landet im Befehl. */
    static final Map<String, String> QUICK = Map.of(
            "neuladen", "bm neuladen",
            "status", "bm status",
            "leistung", "bm leistung",
            "knoten", "bm knoten",
            "stadtleben-an", "bm stadtleben an",
            "stadtleben-aus", "bm stadtleben aus",
            "module", "bm module");
    private static final Logger LOG = Logger.getLogger("dashboard");

    interface Console {
        String run(String command) throws Dashboard.UserError;
    }

    private final Path dataFolder;
    private final Path relayStatus;
    private final Commands.Privileged helper;
    private final Console console;

    PluginAdmin(Path minecraftDir, Path relayStatus, Commands.Privileged helper, Console console) {
        this.dataFolder = minecraftDir.resolve("plugins/Baumeister");
        this.relayStatus = relayStatus;
        this.helper = helper;
        this.console = console;
    }

    Path configFile() {
        return dataFolder.resolve("config.yml");
    }

    // ---------------------------------------------------------------- Einstellungen

    Map<String, Object> settings() throws IOException {
        byte[] raw = Files.readAllBytes(configFile());
        List<String> lines = lines(raw);
        List<Object> list = new ArrayList<>();
        for (YamlScalars.Entry e : YamlScalars.parse(lines)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("pfad", e.path());
            m.put("typ", e.type());
            m.put("wert", e.value());
            m.put("hilfe", e.help());
            list.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("stand", sha256(raw));
        out.put("einträge", list);
        return out;
    }

    /**
     * Änderungen übernehmen. {@code base} ist der Stand, den die Seite gelesen hat: Hat jemand die Datei inzwischen
     * geändert (im Spiel /bm-Befehle, die speichern, oder per SSH), wird abgelehnt statt überschrieben.
     */
    Map<String, Object> saveSettings(String base, Map<String, String> changes, String by)
            throws IOException, Dashboard.UserError {
        if (changes.isEmpty()) {
            throw new Dashboard.UserError(400, "Keine Änderung.");
        }
        byte[] raw = Files.readAllBytes(configFile());
        if (base == null || !sha256(raw).equals(base)) {
            throw new Dashboard.UserError(409, "config.yml wurde inzwischen geändert – Seite neu laden.");
        }
        List<String> lines = lines(raw);
        List<YamlScalars.Entry> entries = YamlScalars.parse(lines);
        for (Map.Entry<String, String> c : changes.entrySet()) {
            YamlScalars.Entry e = entries.stream().filter(x -> x.path().equals(c.getKey())).findFirst()
                    .orElseThrow(() -> new Dashboard.UserError(400, "Unbekannte Einstellung: " + c.getKey()));
            try {
                lines = YamlScalars.set(lines, e, c.getValue());
            } catch (IllegalArgumentException ex) {
                throw new Dashboard.UserError(400, ex.getMessage());
            }
        }
        byte[] fresh = (String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8);
        if (fresh.length > MAX_CONFIG_BYTES) {
            throw new Dashboard.UserError(413, "config.yml wäre zu groß.");
        }
        LOG.info("dashboard | konfig_ändern | von=" + by + " schlüssel=" + String.join(",", changes.keySet()));
        Commands.Result w = helper.call("konfig schreiben " + fresh.length, fresh);
        if (!w.ok()) {
            throw new Dashboard.UserError(502, "Helfer konnte config.yml nicht schreiben: " + w.output().strip());
        }
        String answer;
        try {
            answer = console.run("bm neuladen");
        } catch (Dashboard.UserError e) {
            // Ohne RCON kein Neuladen: Die Datei steht, wirkt aber erst nach dem nächsten Neustart. Bewusst nicht
            // zurückgerollt – die Werte sind geprüft, nur das Plugin hat sie noch nicht gelesen.
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("antwort", "Gespeichert. Neu laden ging nicht (" + e.getMessage() + ") – wirkt nach dem nächsten "
                    + "Neustart.");
            m.put("zurückgerollt", false);
            return m;
        }
        // Wortlaute aus ConfigReload.run: „… – nichts geändert.“ (Datei abgelehnt) und „Neu laden fehlgeschlagen: …“.
        boolean rejected = answer.contains("nichts geändert") || answer.contains("Neu laden fehlgeschlagen");
        if (rejected) {
            Commands.Result r = helper.call("konfig wiederherstellen");
            LOG.warning("dashboard | konfig_abgelehnt | von=" + by + " wiederhergestellt=" + r.ok());
            throw new Dashboard.UserError(422, "Das Plugin lehnt die Änderung ab, die alte config.yml ist "
                    + (r.ok() ? "wiederhergestellt" : "NICHT wiederhergestellt (Helfer: " + r.output().strip() + ")")
                    + ": " + answer.strip());
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("antwort", answer.strip());
        m.put("zurückgerollt", false);
        return m;
    }

    String quick(String action, String by) throws Dashboard.UserError {
        String command = QUICK.get(action == null ? "" : action);
        if (command == null) {
            throw new Dashboard.UserError(400, "Unbekannte Plugin-Aktion.");
        }
        LOG.info("dashboard | plugin_aktion | von=" + by + " aktion=" + action);
        return console.run(command);
    }

    // ---------------------------------------------------------------- Knoten

    Map<String, Object> nodes() throws IOException {
        List<YamlScalars.Entry> cfg = YamlScalars.parse(lines(Files.readAllBytes(configFile())));
        String nodeFile = cfg.stream().filter(e -> e.path().endsWith("knoten.datei")).map(YamlScalars.Entry::value)
                .findFirst().orElse("/var/lib/baumeister-knoten/knoten.properties");
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, String>> connected = parseStatus(readOr(relayStatus));
        out.put("verbunden", connected);
        List<String> approved = new ArrayList<>();
        for (String k : props(Path.of(nodeFile)).stringPropertyNames()) {
            if (k.startsWith("knoten.")) {
                approved.add(k.substring(7));
            }
        }
        approved.sort(null);
        out.put("freigegeben", approved);
        List<String> pending = new ArrayList<>(props(dataFolder.resolve("knoten-anmeldungen.properties"))
                .stringPropertyNames());
        pending.sort(null);
        out.put("anmeldungen", pending);
        List<Object> stats = new ArrayList<>();
        Properties ledger = props(dataFolder.resolve("knoten-statistik.properties"));
        for (String name : ledger.stringPropertyNames().stream().sorted().toList()) {
            String[] f = ledger.getProperty(name).split(",");
            if (f.length == 6) {
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("name", name);
                s.put("fertig", f[0].strip());
                s.put("nachgebessert", f[1].strip());
                s.put("verworfen", f[2].strip());
                s.put("token", f[3].strip());
                s.put("millis", f[4].strip());
                s.put("serie", f[5].strip());
                stats.add(s);
            }
        }
        out.put("statistik", stats);
        int nodes = 0;
        int slots = 0;
        int running = 0;
        double power = 0;
        for (Map<String, String> c : connected) {
            slots += intOr(c.get("max"));
            running += intOr(c.get("laufend"));
            power += doubleOr(c.get("leistung_tps"));
            if ("knoten".equals(c.get("klasse"))) {
                nodes++;
            }
        }
        Map<String, Object> sum = new LinkedHashMap<>();
        sum.put("rechner", connected.size());
        sum.put("knoten", nodes);
        sum.put("plätze", slots);
        sum.put("laufend", running);
        sum.put("leistung_tps", Math.round(power * 10) / 10.0);
        out.put("summe", sum);
        return out;
    }

    /** Zeilen „app=x seit=… klasse=… max=…“ aus der Statusdatei des Relays (StatusFile.write). */
    static List<Map<String, String>> parseStatus(String text) {
        List<Map<String, String>> out = new ArrayList<>();
        for (String line : text.split("\n")) {
            if (!line.startsWith("app=") || line.startsWith("app=-")) {
                continue;
            }
            Map<String, String> m = new LinkedHashMap<>();
            for (String part : line.strip().split("\\s+")) {
                int eq = part.indexOf('=');
                if (eq > 0 && m.size() < 16) {
                    m.put(part.substring(0, eq), part.substring(eq + 1).replace('_', ' '));
                }
            }
            out.add(m);
        }
        return out;
    }

    String nodeAction(String action, String name, String by) throws Dashboard.UserError {
        if (!"freigeben".equals(action) && !"entziehen".equals(action)) {
            throw new Dashboard.UserError(400, "Unbekannte Knoten-Aktion.");
        }
        if (name == null || !NODE_NAME.matcher(name).matches()) {
            throw new Dashboard.UserError(400, "Ungültiger Knotenname.");
        }
        LOG.info("dashboard | knoten | von=" + by + " aktion=" + action + " name=" + name);
        return console.run("bm knoten " + action + " " + name);
    }

    // ---------------------------------------------------------------- Mods

    Map<String, Object> mods() throws IOException {
        Path dir = dataFolder.resolve("modpaket");
        Map<String, Object> out = new LinkedHashMap<>();
        List<Object> files = new ArrayList<>();
        Path newestList = null;
        if (Files.isDirectory(dir)) {
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
                for (Path p : ds) {
                    if (!Files.isRegularFile(p)) {
                        continue;
                    }
                    String n = p.getFileName().toString();
                    files.add(Map.of("name", n, "bytes", Files.size(p),
                            "zeit_s", Files.getLastModifiedTime(p).toMillis() / 1000));
                    if (n.endsWith("-mods.txt") && (newestList == null || n.compareTo(
                            newestList.getFileName().toString()) > 0)) {
                        newestList = p;
                    }
                }
            }
        }
        out.put("dateien", files);
        String header = "";
        List<Object> mods = new ArrayList<>();
        if (newestList != null) {
            List<String> l = Files.readAllLines(newestList, StandardCharsets.UTF_8);
            header = l.isEmpty() ? "" : l.get(0);
            for (String line : l.subList(Math.min(1, l.size()), l.size())) {
                String[] p = line.split("\t");
                if (p.length >= 3 && p[0].endsWith(".jar")) {
                    mods.add(Map.of("datei", p[0], "quelle", p[1], "fassung", p[2],
                            "projekt", p.length > 3 ? p[3] : "-"));
                }
            }
        }
        out.put("kopf", header);
        out.put("mods", mods);
        List<YamlScalars.Entry> cfg = YamlScalars.parse(lines(Files.readAllBytes(configFile())));
        Map<String, Object> dl = new LinkedHashMap<>();
        dl.put("an", "true".equals(YamlScalars.value(cfg, "mods.download.an").orElse("false")));
        dl.put("adresse", YamlScalars.value(cfg, "mods.download.adresse").orElse(""));
        dl.put("port", YamlScalars.value(cfg, "mods.download.port").orElse(""));
        dl.put("https", !YamlScalars.value(cfg, "mods.download.zertifikat").orElse("").isBlank());
        out.put("download", dl);
        return out;
    }

    String modLink(String name, String by) throws Dashboard.UserError {
        if (name == null || !Dashboard.PLAYER.matcher(name).matches()) {
            throw new Dashboard.UserError(400, "Ungültiger Spielername.");
        }
        LOG.info("dashboard | mods_link | von=" + by + " für=" + name);
        return console.run("mods link " + name);
    }

    // ---------------------------------------------------------------- Hilfen

    static List<String> lines(byte[] raw) {
        String s = new String(raw, StandardCharsets.UTF_8);
        if (s.endsWith("\n")) {
            s = s.substring(0, s.length() - 1);
        }
        return new ArrayList<>(List.of(s.split("\n", -1)));
    }

    static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 fehlt im JDK", e);
        }
    }

    private static String readOr(Path p) {
        try {
            return Files.readString(p, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return ""; // Relay aus oder Datei fehlt: keine verbundenen Rechner
        }
    }

    private static Properties props(Path p) {
        Properties pr = new Properties();
        try (var r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
            pr.load(r);
        } catch (IOException | IllegalArgumentException e) {
            LOG.fine("dashboard | datei_fehlt | " + p.getFileName());
        }
        return pr;
    }

    private static int intOr(String s) {
        try {
            return s == null ? 0 : Integer.parseInt(s.strip());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static double doubleOr(String s) {
        try {
            return s == null ? 0 : Double.parseDouble(s.strip());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
