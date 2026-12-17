package com.blackn0va.baumeister.dashboard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fachlogik des Dashboards ohne HTTP: Zustand sammeln, Befehle prüfen und weiterreichen.
 *
 * Abfragen mit Kosten (systemctl, RCON, Serverliste, apt) werden kurz zwischengespeichert: Zwei offene Tabs sollen
 * nicht doppelt so oft fragen, und RCON bleibt eine Verbindung mit wenigen Befehlen.
 *
 * Erlaubte Aktionen stehen HIER als feste Liste und noch einmal im root-Helfer. Wer eine Aktion ergänzt, ergänzt sie
 * an beiden Stellen – der Helfer lehnt alles ab, was er nicht kennt (fail-closed), und das ist gewollt.
 *
 * Threads: von beliebig vielen HTTP-Threads; Zwischenspeicher synchronized. Fehler: {@link UserError} mit deutschem
 * Text für die Seite, IOException für Störungen nach draußen.
 */
final class Dashboard {

    /** Fehler, den die Seite so anzeigen darf (kein Stack-Trace, keine Pfade mit Geheimnissen). */
    static final class UserError extends Exception {
        private static final long serialVersionUID = 1L;
        final int status;

        UserError(int status, String message) {
            super(message, null, false, false);
            this.status = status;
        }
    }

    static final Pattern PLAYER = Pattern.compile("\\.?[A-Za-z0-9_]{1,16}");
    static final Pattern TPS = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)\\*?");
    /** Dienst → erlaubte Aktionen über /api/dienst. minecraft stop/restart laufen über den Planer (Ansage). */
    static final Map<String, Set<String>> SERVICE_ACTIONS = Map.of(
            "minecraft", Set.of("start"),
            "baumeister-relay", Set.of("restart"));
    static final String PACKAGE_UNIT = "baumeister-dashboard-pakete.service";
    private static final Logger LOG = Logger.getLogger("dashboard");

    private final DashboardConfig cfg;
    private final Clock clock;
    private final Commands.Local local;
    private final Commands.Privileged helper;
    private final Rcon rcon;
    private final HostStats stats;
    private final Planner planner;
    private final PluginAdmin plugin;
    private final KiLink ki;
    private final PluginVerwaltung pluginVerwaltung;
    private final Speicher speicher;
    private final ServerEigenschaften eigenschaften;
    private final Fehlerbild fehlerbild;
    private final BaumeisterLink baumeister;
    private final Wartung wartung;
    private final Welt welt;
    private final Leistung leistung;
    private final PregenQueue pregenQueue;
    private final Schutz schutz;
    private final Aussen aussen;
    private final Downloads downloads;

    private final Cache<List<Map<String, String>>> services;
    private final Cache<Map<String, Object>> minecraft;
    private final Cache<Map<String, Object>> packages;

    Dashboard(DashboardConfig cfg, Clock clock, Commands.Local local, Commands.Privileged helper, Rcon rcon,
            HostStats stats) {
        this.cfg = cfg;
        this.clock = clock;
        this.local = local;
        this.helper = helper;
        this.rcon = rcon;
        this.stats = stats;
        this.planner = new Planner(clock, this::announce, helper);
        this.pluginVerwaltung = new PluginVerwaltung(cfg.minecraftDir(), clock, helper, this);
        this.ki = new KiLink(cfg.claudeUrl(), cfg.claudeToken(), cfg.relayLocal());
        this.plugin = new PluginAdmin(cfg.minecraftDir(), cfg.relayStatus(), helper, this::rconCommand);
        this.speicher = new Speicher(cfg.minecraftDir(), clock, helper, java.time.ZoneId.systemDefault());
        this.eigenschaften = new ServerEigenschaften(cfg.minecraftDir(), helper);
        this.fehlerbild = new Fehlerbild(cfg.minecraftDir(),
                cfg.accessFile().toAbsolutePath().getParent().resolve("fehlerbild-quittiert.txt"));
        this.baumeister = new BaumeisterLink(cfg.minecraftDir(), clock, this::rconCommand);
        this.wartung = new Wartung(baumeister::status, clock, this::rconCommand);
        this.welt = new Welt(this::rconCommand);
        this.leistung = new Leistung(cfg.minecraftDir(), clock, this::rconCommand);
        this.pregenQueue = new PregenQueue(cfg.accessFile().toAbsolutePath().getParent()
                .resolve("vorgenerierung-warteschlange.json"), clock, leistung::pregenRun, this::rconCommand);
        this.schutz = new Schutz(cfg.minecraftDir(), clock, this::rconCommand);
        this.aussen = new Aussen(clock, java.nio.file.Path.of("/proc/net/route"), cfg.minecraftPort(), () -> {
            try {
                return plugin.mods().get("download") instanceof Map<?, ?> d && d.get("adresse") instanceof String a
                        ? a : "";
            } catch (IOException e) {
                return ""; // ohne lesbare Plugin-Konfiguration: Prüfung ohne Namen
            }
        });
        this.downloads = new Downloads(cfg.accessFile().toAbsolutePath().getParent().resolve("downloads"), clock,
                helper);
        this.services = new Cache<>(clock, Duration.ofSeconds(3), this::readServices);
        this.minecraft = new Cache<>(clock, Duration.ofSeconds(5), this::readMinecraft);
        this.packages = new Cache<>(clock, Duration.ofMinutes(10), this::readPackages);
    }

    java.nio.file.Path minecraftDir() {
        return cfg.minecraftDir();
    }

    Commands.Privileged helper() {
        return helper;
    }

    List<Map<String, String>> servicesNow() {
        return services.get();
    }

    Map<String, Object> minecraftNow() {
        return minecraft.get();
    }

    Downloads downloads() {
        return downloads;
    }

    PluginVerwaltung plugins() {
        return pluginVerwaltung;
    }

    KiLink ki() {
        return ki;
    }

    Speicher speicher() {
        return speicher;
    }

    ServerEigenschaften eigenschaften() {
        return eigenschaften;
    }

    Fehlerbild fehlerbild() {
        return fehlerbild;
    }

    BaumeisterLink baumeister() {
        return baumeister;
    }

    Wartung wartung() {
        return wartung;
    }

    Welt welt() {
        return welt;
    }

    Leistung leistung() {
        return leistung;
    }

    PregenQueue pregenQueue() {
        return pregenQueue;
    }

    Schutz schutz() {
        return schutz;
    }

    /**
     * Namen aus ops.json (Grief-Alarm, 2026-12-09: Ops lösen keinen Alarm aus). Fehlt oder ist die Datei kaputt, ist
     * die Menge leer – dann melden auch Ops; lieber ein Alarm zu viel als einer zu wenig.
     */
    java.util.Set<String> opsNames() {
        java.util.Set<String> out = new java.util.HashSet<>();
        try {
            if (Json.parse(java.nio.file.Files.readString(cfg.minecraftDir().resolve("ops.json"),
                    java.nio.charset.StandardCharsets.UTF_8), 4) instanceof Json.Arr arr) {
                for (Json.Value v : arr.items()) {
                    if (v instanceof Json.Obj o && o.get("name") instanceof Json.Str n) {
                        out.add(n.value());
                    }
                }
            }
        } catch (IOException | Json.JsonException e) {
            return out;
        }
        return out;
    }

    Aussen aussen() {
        return aussen;
    }

    /** API-Schlüssel an den Helfer; leer = entfernen. Der Schlüssel steht nie im Log und kommt nie zurück. */
    String setClaudeKey(String key, String by) throws UserError, IOException {
        String k = key == null ? "" : key.strip();
        if (!k.isEmpty() && !k.matches("sk-ant-[A-Za-z0-9_-]{20,300}")) {
            throw new UserError(400, "Das sieht nicht wie ein Anthropic-API-Schlüssel aus (sk-ant-…).");
        }
        LOG.info("dashboard | claude_schlüssel | von=" + by + " aktion=" + (k.isEmpty() ? "entfernen" : "setzen"));
        byte[] body = k.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        Commands.Result r = k.isEmpty() ? helper.call("claude schluessel-entfernen") // umlaut-ok: Helfer-Protokoll ASCII
                : helper.call("claude schluessel " + body.length, body); // umlaut-ok: Helfer-Protokoll
        if (!r.ok()) {
            throw new UserError(502, "Helfer meldet Fehler: " + r.output().strip());
        }
        return k.isEmpty() ? "Schlüssel entfernt." : "Schlüssel hinterlegt, die Anbindung startet neu.";
    }

    /**
     * GitHub-Zeichen für den Ausbau (2026-12-13) an den Helfer; leer = entfernen. Wie der API-Schlüssel: nie im Log,
     * kommt nie zurück. Erwartet wird ein fein granuliertes Zeichen nur für dieses Repo (Contents und Pull requests:
     * Lesen und Schreiben).
     */
    String setGitHubToken(String token, String by) throws UserError, IOException {
        String t = token == null ? "" : token.strip();
        if (!t.isEmpty() && !t.matches("github_pat_[A-Za-z0-9_]{30,280}|ghp_[A-Za-z0-9]{36}")) {
            throw new UserError(400, "Das sieht nicht wie ein GitHub-Zeichen aus (github_pat_… oder ghp_…).");
        }
        LOG.info("dashboard | github_zeichen | von=" + by + " aktion=" + (t.isEmpty() ? "entfernen" : "setzen"));
        byte[] body = t.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        Commands.Result r = t.isEmpty() ? helper.call("github zeichen-entfernen")
                : helper.call("github zeichen " + body.length, body);
        if (!r.ok()) {
            throw new UserError(502, "Helfer meldet Fehler: " + r.output().strip());
        }
        return t.isEmpty() ? "GitHub-Zeichen entfernt." : "GitHub-Zeichen hinterlegt, die Anbindung startet neu.";
    }

    /** SHA-256 des laufenden Dashboard-JARs (einmal beim ersten Abruf), "" wenn es nicht aus einem JAR läuft. */
    private String runningSha;

    synchronized String runningSha() {
        if (runningSha == null) {
            try {
                Path jar = Path.of(Dashboard.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                runningSha = Files.isRegularFile(jar) ? sha256(Files.readAllBytes(jar)) : "";
            } catch (IOException | java.net.URISyntaxException | SecurityException e) {
                runningSha = "";
            }
        }
        return runningSha;
    }

    static String sha256(byte[] b) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(b));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 fehlt", e);
        }
    }

    /**
     * Neueste Fassung von GitHub einspielen (2026-12-13). Kette: Anbindung prüft Herkunft (Lauf auf main), Digest
     * des ZIPs und Prüfsumme des JARs; hier noch einmal Prüfsumme und Manifest (Main-Class des Dashboards); der Helfer
     * prüft ZIP-Kopf und Manifest ein drittes Mal und hebt die Vorfassung auf. Keiner glaubt dem anderen – ein
     * übernommener Dienst allein bekommt so kein fremdes JAR auf den Server (OWASP A08).
     */
    String deployFromGitHub(long artifactId, String by) throws UserError, IOException {
        // Nur die neueste grüne Fassung von main – kein beliebiges älteres Artefakt (Rückschritt nur über „zurück“).
        Map<String, Object> latest = ki.ausbauFassung();
        if (!(latest.get("artefakt") instanceof Number a) || a.longValue() != artifactId
                || !(latest.get("commit") instanceof String commit)) {
            throw new UserError(409, "Das ist nicht die neueste Fassung von main – Seite neu laden.");
        }
        Map<String, Object> got = ki.ausbauHolen(artifactId);
        if (!(got.get("jar_base64") instanceof String b64) || !(got.get("sha256") instanceof String sha)) {
            throw new UserError(502, "Antwort ohne JAR.");
        }
        byte[] jar;
        try {
            jar = java.util.Base64.getDecoder().decode(b64);
        } catch (IllegalArgumentException e) {
            throw new UserError(502, "JAR nicht lesbar.");
        }
        checkDashboardJar(jar, sha);
        if (sha.equals(runningSha())) {
            throw new UserError(409, "Diese Fassung läuft schon.");
        }
        LOG.warning("dashboard | einspielen | von=" + by + " artefakt=" + artifactId + " sha256=" + sha.substring(0, 12)
                + " bytes=" + jar.length);
        // Vorher merken, was gleich läuft – nach dem Neustart vergleicht fassung() die Prüfsumme und kennt so den Commit.
        Path state = cfg.accessFile().toAbsolutePath().getParent().resolve("eingespielt.properties");
        java.util.Properties p = new java.util.Properties();
        p.setProperty("sha256", sha);
        p.setProperty("commit", commit);
        p.setProperty("zeit_ms", Long.toString(clock.millis()));
        p.setProperty("von", by);
        try (java.io.Writer w = Files.newBufferedWriter(state, java.nio.charset.StandardCharsets.UTF_8)) {
            p.store(w, "Zuletzt aus GitHub eingespielt (Dashboard)");
        }
        Commands.Result r = helper.call("dashboard einspielen " + jar.length, jar);
        if (!r.ok()) {
            throw new UserError(502, "Helfer meldet: " + r.output().strip());
        }
        return r.output().strip();
    }

    /** Was läuft und was es Neues gibt: laufende Prüfsumme, ggf. Commit (wenn aus GitHub eingespielt). */
    Map<String, Object> fassung() throws UserError {
        Map<String, Object> m = new java.util.LinkedHashMap<>(ki.ausbauFassung());
        String running = runningSha();
        m.put("laufend", running);
        Path state = cfg.accessFile().toAbsolutePath().getParent().resolve("eingespielt.properties");
        if (Files.isRegularFile(state)) {
            java.util.Properties p = new java.util.Properties();
            try (java.io.Reader r = Files.newBufferedReader(state, java.nio.charset.StandardCharsets.UTF_8)) {
                p.load(r);
                if (running.equals(p.getProperty("sha256"))) {
                    m.put("laufend_commit", p.getProperty("commit", ""));
                    m.put("eingespielt_ms", Long.parseLong(p.getProperty("zeit_ms", "0")));
                }
            } catch (IOException | NumberFormatException e) {
                // Unlesbar: dann eben ohne Commit – nur Anzeige.
                m.put("laufend_commit", "");
            }
        }
        return m;
    }

    /** Prüfsumme und Manifest eines Dashboard-JARs. Rein, testbar. */
    static void checkDashboardJar(byte[] jar, String expectedSha) throws UserError {
        if (jar.length < 10_240 || jar.length > 30 * 1024 * 1024) {
            throw new UserError(502, "JAR-Größe unplausibel.");
        }
        if (!sha256(jar).equals(expectedSha)) {
            throw new UserError(502, "Prüfsumme passt nicht – nicht eingespielt.");
        }
        try (java.util.jar.JarInputStream in = new java.util.jar.JarInputStream(new java.io.ByteArrayInputStream(jar))) {
            java.util.jar.Manifest mf = in.getManifest();
            if (mf == null || !"com.blackn0va.baumeister.dashboard.Main".equals(
                    mf.getMainAttributes().getValue("Main-Class"))) {
                throw new UserError(502, "Kein Dashboard-JAR (Main-Class fehlt).");
            }
        } catch (IOException e) {
            throw new UserError(502, "JAR nicht lesbar.");
        }
    }

    /**
     * Plugin aus GitHub einspielen (2026-12-13). Vorher kam ein Plugin nur über die Ablage oder von Hand auf den
     * Server – nach einem gemergten Ausbau-PR hieß das: JAR selbst bauen und hochladen. Jetzt dieselbe Kette wie beim
     * Dashboard: Anbindung prüft Herkunft (Lauf von plugin.yml auf main), Digest und Prüfsumme; hier Prüfsumme und
     * plugin.yml (name Baumeister); der Helfer prüft beim „plugin einspielen“ selbst noch einmal und hebt die Vorfassung
     * auf (plugins-backup-…, zurück über „plugins/zurück“). Neustart nur, wenn {@code vorlauf} &gt;= 0 – mit Ansage im
     * Spiel; sonst wirkt das Plugin beim nächsten Neustart.
     */
    String deployPluginFromGitHub(long artifactId, int vorlauf, String by) throws UserError, IOException {
        if (vorlauf != -1 && (vorlauf < 10 || vorlauf > 600)) {
            throw new UserError(400, "Vorlauf: -1 (beim nächsten Neustart) oder 10 bis 600 Sekunden.");
        }
        Map<String, Object> latest = ki.ausbauPluginFassung();
        if (!(latest.get("artefakt") instanceof Number a) || a.longValue() != artifactId
                || !(latest.get("commit") instanceof String commit)) {
            throw new UserError(409, "Das ist nicht die neueste Plugin-Fassung von main – Seite neu laden.");
        }
        Map<String, Object> got = ki.ausbauPluginHolen(artifactId);
        if (!(got.get("jar_base64") instanceof String b64) || !(got.get("sha256") instanceof String sha)
                || !(got.get("datei") instanceof String datei) || !PLUGIN_JAR.matcher(datei).matches()) {
            throw new UserError(502, "Antwort ohne gültiges Plugin-JAR.");
        }
        byte[] jar;
        try {
            jar = java.util.Base64.getDecoder().decode(b64);
        } catch (IllegalArgumentException e) {
            throw new UserError(502, "JAR nicht lesbar.");
        }
        if (jar.length < 10_240 || jar.length > 30 * 1024 * 1024) {
            throw new UserError(502, "JAR-Größe unplausibel.");
        }
        if (!sha256(jar).equals(sha)) {
            throw new UserError(502, "Prüfsumme passt nicht – nicht eingespielt.");
        }
        Path dir = cfg.accessFile().toAbsolutePath().getParent();
        Path tmp = Files.createTempFile(dir, "plugin-", ".jar");
        try {
            Files.write(tmp, jar);
            Map<String, String> d;
            try {
                d = PluginVerwaltung.describe(tmp);
            } catch (IOException e) {
                throw new UserError(502, "Kein Plugin: " + e.getMessage());
            }
            if (!"Baumeister".equals(d.get("name"))) {
                throw new UserError(502, "Kein Baumeister-Plugin (plugin.yml nennt „" + d.get("name") + "“).");
            }
            for (Map<String, Object> p : pluginVerwaltung.list()) {
                if (datei.equals(p.get("datei")) && sha.equals(p.get("sha256"))) {
                    throw new UserError(409, "Diese Plugin-Fassung liegt schon auf dem Server.");
                }
            }
            LOG.warning("dashboard | plugin_einspielen | von=" + by + " artefakt=" + artifactId + " sha256="
                    + sha.substring(0, 12) + " vorlauf=" + vorlauf);
            String text = pluginVerwaltung.deploy(tmp, datei, vorlauf, by);
            java.util.Properties p = new java.util.Properties();
            p.setProperty("sha256", sha);
            p.setProperty("commit", commit);
            p.setProperty("zeit_ms", Long.toString(clock.millis()));
            p.setProperty("von", by);
            try (java.io.Writer w = Files.newBufferedWriter(dir.resolve("eingespielt-plugin.properties"),
                    java.nio.charset.StandardCharsets.UTF_8)) {
                p.store(w, "Zuletzt aus GitHub eingespielt (Plugin)");
            }
            return text;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Name eines Plugin-JARs aus plugin.yml (Artefakt „baumeister-plugin-…“), gleiche Regel wie in der Anbindung. */
    static final java.util.regex.Pattern PLUGIN_JAR = java.util.regex.Pattern.compile(
            "Baumeister-[0-9][0-9A-Za-z.+_-]{0,40}\\.jar");

    /** Plugin-Fassung auf main und auf dem Server (Prüfsumme der Datei in plugins/, ggf. Commit). */
    Map<String, Object> pluginFassung() throws UserError, IOException {
        Map<String, Object> m = new java.util.LinkedHashMap<>(ki.ausbauPluginFassung());
        String running = "";
        for (Map<String, Object> p : pluginVerwaltung.list()) {
            if ("Baumeister".equals(p.get("name")) && p.get("sha256") instanceof String s) {
                running = s;
                m.put("laufend_datei", p.get("datei"));
            }
        }
        m.put("laufend", running);
        Path state = cfg.accessFile().toAbsolutePath().getParent().resolve("eingespielt-plugin.properties");
        if (Files.isRegularFile(state)) {
            java.util.Properties p = new java.util.Properties();
            try (java.io.Reader r = Files.newBufferedReader(state, java.nio.charset.StandardCharsets.UTF_8)) {
                p.load(r);
                if (!running.isEmpty() && running.equals(p.getProperty("sha256"))) {
                    m.put("laufend_commit", p.getProperty("commit", ""));
                    m.put("eingespielt_ms", Long.parseLong(p.getProperty("zeit_ms", "0")));
                }
            } catch (IOException | NumberFormatException e) {
                m.put("laufend_commit", ""); // nur Anzeige
            }
        }
        return m;
    }

    String rollbackDashboard(String by) throws UserError, IOException {
        LOG.warning("dashboard | einspielen_zurück | von=" + by);
        Commands.Result r = helper.call("dashboard zurueck"); // umlaut-ok: Helfer-Protokoll ASCII
        if (!r.ok()) {
            throw new UserError(502, "Helfer meldet: " + r.output().strip());
        }
        return r.output().strip();
    }

    PluginAdmin plugin() {
        return plugin;
    }

    Planner planner() {
        return planner;
    }

    HostStats stats() {
        return stats;
    }

    // ---------------------------------------------------------------- Übersicht

    Map<String, Object> overview() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rechner", stats.snapshot());
        List<Map<String, String>> svc = services.get();
        m.put("dienste", svc);
        m.put("minecraft", minecraft.get());
        m.put("relay", relayStatus());
        m.put("plan", planner.describe());
        // Wartungsmodus (2026-12-16) in jeder Übersicht: Die Seite zeigt ihn als Leiste auf allen Seiten, damit ein
        // geschlossener Server nicht vergessen wird.
        m.put("wartung", wartung.status());
        m.put("neustart_nötig", Files.exists(Path.of("/run/reboot-required")));
        m.put("zeit_ms", clock.millis());
        return m;
    }

    private List<Map<String, String>> readServices() {
        List<String> argv = new ArrayList<>(List.of("systemctl", "show", "--no-pager", "--timestamp=unix",
                "-p", "Id,Description,ActiveState,SubState,Result,ActiveEnterTimestamp,MemoryCurrent,NRestarts,"
                        + "NextElapseUSecRealtime,LastTriggerUSec,UnitFileState"));
        argv.addAll(cfg.units());
        try {
            Commands.Result r = local.run(argv, Duration.ofSeconds(10));
            return parseShow(r.output());
        } catch (IOException e) {
            LOG.warning("dashboard | systemctl_fehler | grund=" + e.getMessage());
            return List.of();
        }
    }

    /** Ausgabe von {@code systemctl show a b …}: Blöcke aus Key=Value, getrennt durch Leerzeilen. */
    static List<Map<String, String>> parseShow(String text) {
        List<Map<String, String>> out = new ArrayList<>();
        Map<String, String> cur = new LinkedHashMap<>();
        for (String line : text.split("\n")) {
            if (line.isBlank()) {
                if (!cur.isEmpty()) {
                    out.add(cur);
                    cur = new LinkedHashMap<>();
                }
                continue;
            }
            int eq = line.indexOf('=');
            if (eq > 0) {
                cur.put(line.substring(0, eq), line.substring(eq + 1).strip());
            }
        }
        if (!cur.isEmpty()) {
            out.add(cur);
        }
        return out;
    }

    private Map<String, String> relayStatus() {
        Map<String, String> m = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(cfg.relayStatus(), StandardCharsets.UTF_8)) {
                int eq = line.indexOf('=');
                if (eq > 0 && m.size() < 20) {
                    m.put(line.substring(0, eq).strip(), line.substring(eq + 1).strip());
                }
            }
        } catch (IOException e) {
            m.put("fehler", "Statusdatei des Relays nicht lesbar");
        }
        return m;
    }

    // ---------------------------------------------------------------- Minecraft

    private Map<String, Object> readMinecraft() {
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            ServerPing.Result p = ServerPing.ping("127.0.0.1", cfg.minecraftPort(), Duration.ofSeconds(3));
            m.put("erreichbar", true);
            m.put("fassung", p.version());
            m.put("online", p.online());
            m.put("max", p.max());
            m.put("antwort_ms", p.millis());
            m.put("spieler", p.sample());
        } catch (IOException e) {
            m.put("erreichbar", false);
            m.put("grund", e.getMessage());
        }
        m.put("rcon", rcon.configured());
        if (rcon.configured() && Boolean.TRUE.equals(m.get("erreichbar"))) {
            try {
                // Namen kommen aus der Serverliste (bis zu 12, schreibt nichts ins Log). „list“ über RCON nur, wenn
                // mehr Spieler online sind, als die Liste nennt: Essentials protokolliert jedes RCON-„list“
                // („Rcon issued server command: /list“, gemessen 2026-12-06) – bei offenem Dashboard alle 5 s.
                List<?> sample = (List<?>) m.get("spieler");
                if ((Integer) m.get("online") > sample.size()) {
                    m.put("spieler", parseList(rcon.command("list")));
                }
                m.put("tps", parseTps(rcon.command("tps")));
                m.put("rcon_ok", true);
            } catch (IOException e) {
                m.put("rcon_ok", false);
                m.put("rcon_grund", e.getMessage());
            }
        }
        return m;
    }

    /**
     * „TPS from last 1m, 5m, 15m: 20.0, 19.98, *20.0“ → [20.0, 19.98, 20.0]. Der Server auf dev01 läuft mit deutscher
     * Sprache und schreibt „20,0, 20,0, 20,0“ (gemessen 2026-12-06): Getrennt wird deshalb nur an „Komma +
     * Leerraum“, und ein Komma IN der Zahl ist das Dezimalzeichen.
     */
    static List<Double> parseTps(String text) {
        List<Double> out = new ArrayList<>();
        int colon = text.lastIndexOf(':');
        if (colon < 0) {
            return out;
        }
        for (String part : text.substring(colon + 1).strip().split(",\\s+")) {
            Matcher t = TPS.matcher(part.strip().replace("*", "").replace(',', '.'));
            if (t.lookingAt()) {
                out.add(Double.parseDouble(t.group(1)));
            }
        }
        return out;
    }

    /**
     * Namen aus der Antwort auf „list“, unabhängig von Sprache und Plugin: Vanilla schreibt „There are 2 of a max of
     * 50 players online: Alex, Steve“, Essentials (dev01, deutsch) eine Kopfzeile „Es sind 2 von maximal 50 Spielern
     * online.“ und darunter je Gruppe „gruppe: Alex, Steve“. Genommen wird alles hinter dem ersten Doppelpunkt jeder
     * Zeile; Zusätze wie „[AFK]“ fallen weg, übrig bleiben nur gültige Spielernamen.
     */
    static List<String> parseList(String text) {
        List<String> names = new ArrayList<>();
        for (String line : text.split("\n")) {
            int colon = line.indexOf(':');
            if (colon < 0) {
                continue;
            }
            for (String part : line.substring(colon + 1).split(",")) {
                String n = part.replaceAll("\\[[^\\]]*\\]", "").replace("~", "").strip();
                if (PLAYER.matcher(n).matches() && !names.contains(n)) {
                    names.add(n);
                }
            }
        }
        return names;
    }

    Map<String, Object> log(long from) throws IOException {
        LogTail.Chunk c = LogTail.read(cfg.minecraftDir().resolve("logs/latest.log"), from);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("versatz", c.offset());
        m.put("neu", c.reset());
        m.put("zeilen", c.lines());
        return m;
    }

    String console(String command, String by) throws UserError {
        String c = command == null ? "" : command.strip();
        if (c.startsWith("/")) {
            c = c.substring(1);
        }
        if (c.isEmpty() || c.contains("\n") || c.contains("\r")) {
            throw new UserError(400, "Ein Befehl, eine Zeile.");
        }
        LOG.info("dashboard | konsole | von=" + by + " befehl=" + c);
        String answer = rconCommand(c);
        minecraft.invalidate();
        return answer;
    }

    String playerAction(String action, String name, String by) throws UserError {
        if (name == null || !PLAYER.matcher(name).matches()) {
            throw new UserError(400, "Ungültiger Spielername.");
        }
        String command = switch (action == null ? "" : action) {
            case "kick" -> "kick " + name + " Vom Server-Admin getrennt";
            case "ban" -> "ban " + name;
            case "pardon" -> "pardon " + name;
            case "op" -> "op " + name;
            case "deop" -> "deop " + name;
            case "whitelist-add" -> "whitelist add " + name;
            case "whitelist-remove" -> "whitelist remove " + name;
            default -> throw new UserError(400, "Unbekannte Spieleraktion.");
        };
        LOG.info("dashboard | spieler | von=" + by + " aktion=" + action + " name=" + name);
        String answer = rconCommand(command);
        minecraft.invalidate();
        return answer;
    }

    String broadcast(String text, String by) throws UserError {
        String t = cleanChat(text);
        if (t.isEmpty()) {
            throw new UserError(400, "Die Nachricht ist leer.");
        }
        LOG.info("dashboard | nachricht | von=" + by);
        return rconCommand("say " + t);
    }

    /** Steuerzeichen und Minecraft-Farbzeichen raus, höchstens 200 Zeichen – eine Zeile im Chat. */
    static String cleanChat(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder b = new StringBuilder();
        // Erst Farbcodes samt Kennbuchstaben („§c“), dann Steuerzeichen – sonst bliebe das „c“ im Text stehen.
        Rcon.stripColors(text).codePoints().filter(cp -> cp >= 0x20 && cp != 0x7f)
                .limit(200).forEach(b::appendCodePoint);
        return b.toString().strip();
    }

    String rconCommand(String command) throws UserError {
        if (!rcon.configured()) {
            throw new UserError(409, "RCON ist nicht eingerichtet – die Konsole braucht enable-rcon=true und das "
                    + "Passwort in der Dashboard-Konfiguration.");
        }
        try {
            return rcon.command(command);
        } catch (IOException e) {
            throw new UserError(502, e.getMessage());
        }
    }

    private void announce(String text) {
        if (!rcon.configured()) {
            return;
        }
        try {
            rcon.command("say " + cleanChat(text));
        } catch (IOException e) {
            // Bewusst fail-open: Die Ansage ist Komfort. Ist der Server aus, gibt es niemanden zu warnen.
            LOG.info("dashboard | ansage_nicht_möglich | grund=" + e.getMessage());
        }
    }

    // ---------------------------------------------------------------- Server

    Map<String, Object> plan(String what, String action, int delaySeconds, String by) throws UserError {
        Planner.Kind kind = switch (what + "/" + action) {
            case "minecraft/neustart" -> Planner.Kind.MC_RESTART;
            case "minecraft/stopp" -> Planner.Kind.MC_STOP;
            case "rechner/neustart" -> Planner.Kind.HOST_REBOOT;
            default -> throw new UserError(400, "Unbekannte Aktion.");
        };
        try {
            planner.schedule(kind, delaySeconds, by);
        } catch (IllegalStateException e) {
            throw new UserError(409, e.getMessage());
        } catch (IllegalArgumentException e) {
            throw new UserError(400, e.getMessage());
        }
        services.invalidate();
        minecraft.invalidate();
        return planner.describe();
    }

    String serviceAction(String unit, String action, String by) throws UserError, IOException {
        Set<String> allowed = SERVICE_ACTIONS.get(unit == null ? "" : unit);
        if (allowed == null || !allowed.contains(action)) {
            throw new UserError(400, "Diese Aktion ist für diesen Dienst nicht vorgesehen.");
        }
        LOG.info("dashboard | dienst | von=" + by + " dienst=" + unit + " aktion=" + action);
        Commands.Result r = helper.call("dienst " + action + " " + unit);
        services.invalidate();
        minecraft.invalidate();
        if (!r.ok()) {
            throw new UserError(502, "Helfer meldet Fehler: " + r.output().strip());
        }
        return r.output().strip();
    }

    Map<String, Object> journal(String unit, int lines) throws UserError, IOException {
        if (unit == null || !(cfg.units().contains(unit) || unit.equals(PACKAGE_UNIT))) {
            throw new UserError(400, "Dieser Dienst steht nicht in der Liste.");
        }
        int n = Math.max(10, Math.min(1000, lines));
        Commands.Result r = local.run(List.of("journalctl", "-u", unit, "-n", Integer.toString(n), "--no-pager",
                "-q", "-o", "short-iso"), Duration.ofSeconds(15));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dienst", unit);
        m.put("zeilen", List.of(r.output().split("\n")));
        return m;
    }

    Map<String, Object> backups() throws IOException {
        Commands.Result r = helper.call("sicherungen");
        List<Object> list = new ArrayList<>();
        for (String line : r.output().split("\n")) {
            String[] f = line.split("\\|");
            if (f.length == 3) {
                try {
                    list.add(Map.of("name", f[0], "bytes", Long.parseLong(f[1]), "zeit_s", Long.parseLong(f[2])));
                } catch (NumberFormatException e) {
                    continue; // kaputte Zeile des Helfers: nicht anzeigen
                }
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sicherungen", list);
        m.put("ok", r.ok());
        return m;
    }

    String startBackup(String by) throws UserError, IOException {
        LOG.info("dashboard | sicherung | von=" + by);
        Commands.Result r = helper.call("dienst start minecraft-backup");
        services.invalidate();
        if (!r.ok()) {
            throw new UserError(502, "Helfer meldet Fehler: " + r.output().strip());
        }
        return "Sicherung gestartet.";
    }

    Map<String, Object> packages(boolean fresh) {
        if (fresh) {
            packages.invalidate();
        }
        return packages.get();
    }

    private Map<String, Object> readPackages() {
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            Commands.Result r = local.run(List.of("apt", "list", "--upgradable"), Duration.ofSeconds(60));
            m.put("pakete", parseApt(r.output()));
        } catch (IOException e) {
            m.put("pakete", List.of());
            m.put("fehler", e.getMessage());
        }
        try {
            Commands.Result r = local.run(List.of("systemctl", "show", "--no-pager", "--timestamp=unix", "-p",
                    "ActiveState,Result,ExecMainExitTimestamp", PACKAGE_UNIT), Duration.ofSeconds(10));
            List<Map<String, String>> s = parseShow(r.output());
            m.put("auftrag", s.isEmpty() ? Map.of() : s.get(0));
        } catch (IOException e) {
            m.put("auftrag", Map.of());
        }
        m.put("stand_ms", clock.millis());
        return m;
    }

    /** „name/suite 1.2 amd64 [upgradable from: 1.1]“ → {name, neu, alt}. Warnzeilen von apt fallen weg. */
    static List<Map<String, String>> parseApt(String text) {
        List<Map<String, String>> out = new ArrayList<>();
        for (String line : text.split("\n")) {
            int slash = line.indexOf('/');
            int from = line.indexOf("[upgradable from: ");
            if (slash <= 0 || from < 0 || line.startsWith("WARNING")) {
                continue;
            }
            String[] f = line.substring(slash + 1, from).strip().split("\\s+");
            Map<String, String> p = new LinkedHashMap<>();
            p.put("name", line.substring(0, slash));
            p.put("neu", f.length > 1 ? f[1] : "");
            p.put("alt", line.substring(from + 18, line.length() - (line.endsWith("]") ? 1 : 0)).strip());
            out.add(p);
        }
        return out;
    }

    String packageAction(String action, String by) throws UserError, IOException {
        if (!action.equals("aktualisieren") && !action.equals("einspielen")) {
            throw new UserError(400, "Unbekannte Paketaktion.");
        }
        LOG.info("dashboard | pakete | von=" + by + " aktion=" + action);
        Commands.Result r = helper.call("pakete " + action);
        packages.invalidate();
        if (!r.ok()) {
            throw new UserError(r.exit() == 3 ? 409 : 502, r.output().strip().isEmpty()
                    ? "Helfer meldet Fehler." : r.output().strip());
        }
        return r.output().strip();
    }

    // ---------------------------------------------------------------- Zwischenspeicher

    /** Wert mit Lebensdauer; berechnet beim ersten Zugriff nach Ablauf neu. */
    static final class Cache<T> {
        interface Loader<T> {
            T load();
        }

        private final Clock clock;
        private final Duration ttl;
        private final Loader<T> loader;
        private T value;
        private long until;

        Cache(Clock clock, Duration ttl, Loader<T> loader) {
            this.clock = clock;
            this.ttl = ttl;
            this.loader = loader;
        }

        synchronized T get() {
            long now = clock.millis();
            if (value == null || now >= until) {
                value = loader.load();
                until = now + ttl.toMillis();
            }
            return value;
        }

        synchronized void invalidate() {
            value = null;
        }
    }
}
